import uuid
from typing import Any

from fastapi import APIRouter, Depends, HTTPException, Query, Request, status
from sqlalchemy.ext.asyncio import AsyncSession

from app.deps import get_current_user, get_exchange_info, get_session, make_binance_client
from app.binance.exchange_info import ExchangeInfoCache
from app.futures import schemas as s
from app.futures.service import FuturesService
from app.models import BinanceAccount
from app.security import CryptoError

router = APIRouter(
    prefix="/api/futures/{account_id}",
    tags=["futures"],
    dependencies=[Depends(get_current_user)],
)


async def _service(
    account_id: uuid.UUID,
    request: Request,
    session: AsyncSession = Depends(get_session),
    cache: ExchangeInfoCache = Depends(get_exchange_info),
) -> FuturesService:
    account = await session.get(BinanceAccount, account_id)
    if account is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Không tìm thấy tài khoản.")
    try:
        client = make_binance_client(request, account)
    except CryptoError:
        raise HTTPException(status.HTTP_500_INTERNAL_SERVER_ERROR, "Không giải mã được API key của tài khoản.")
    return FuturesService(account=account, client=client, rules=cache, session=session)


async def _writable_service(service: FuturesService = Depends(_service)) -> FuturesService:
    if not service.account.is_active:
        raise HTTPException(status.HTTP_409_CONFLICT, "Tài khoản đang bị tắt (is_active=false), không thể giao dịch.")
    return service


Reader = Depends(_service)
Writer = Depends(_writable_service)


# --- reads ---------------------------------------------------------------------


@router.get("/balance", response_model=s.BalanceOut)
async def get_balance(svc: FuturesService = Reader) -> s.BalanceOut:
    return await svc.balance()


@router.get("/pnl-history", response_model=s.PnlHistoryOut)
async def get_pnl_history(
    days: int = Query(30, ge=1, le=90),
    tz_offset_minutes: int = Query(0, ge=-840, le=840),
    symbol: str | None = Query(None, pattern=s.SYMBOL_PATTERN),
    svc: FuturesService = Reader,
) -> s.PnlHistoryOut:
    return await svc.pnl_history(days, tz_offset_minutes, symbol.upper() if symbol else None)


@router.get("/positions", response_model=list[s.PositionOut])
async def get_positions(
    symbol: str | None = Query(None, pattern=s.SYMBOL_PATTERN), svc: FuturesService = Reader
) -> list[s.PositionOut]:
    return await svc.positions(symbol.upper() if symbol else None)


@router.get("/open-orders")
async def get_open_orders(
    symbol: str | None = Query(None, pattern=s.SYMBOL_PATTERN), svc: FuturesService = Reader
) -> list[dict[str, Any]]:
    return await svc.open_orders(symbol.upper() if symbol else None)


@router.get("/history/orders")
async def get_order_history(
    symbol: str = Query(pattern=s.SYMBOL_PATTERN),
    limit: int = Query(100, ge=1, le=500),
    svc: FuturesService = Reader,
) -> list[dict[str, Any]]:
    return await svc.history_orders(symbol.upper(), limit)


@router.get("/history/trades")
async def get_trade_history(
    symbol: str = Query(pattern=s.SYMBOL_PATTERN),
    days: int = Query(7, ge=1, le=7),
    limit: int = Query(200, ge=1, le=1000),
    svc: FuturesService = Reader,
) -> list[dict[str, Any]]:
    return await svc.history_trades(symbol.upper(), days, limit)


@router.get("/history/funding")
async def get_funding_history(
    days: int = Query(7, ge=1, le=90),
    symbol: str | None = Query(None, pattern=s.SYMBOL_PATTERN),
    svc: FuturesService = Reader,
) -> list[dict[str, Any]]:
    return await svc.history_funding(days, symbol.upper() if symbol else None)


@router.get("/position-mode")
async def get_position_mode(svc: FuturesService = Reader) -> dict[str, bool]:
    return await svc.position_mode()


@router.get("/symbol-config")
async def get_symbol_config(
    symbol: str = Query(pattern=s.SYMBOL_PATTERN), svc: FuturesService = Reader
) -> dict[str, Any]:
    return await svc.symbol_config(symbol.upper())


# --- account settings ----------------------------------------------------------


@router.post("/leverage")
async def set_leverage(body: s.LeverageRequest, svc: FuturesService = Writer) -> dict[str, Any]:
    return await svc.set_leverage(body)


@router.post("/margin-type")
async def set_margin_type(body: s.MarginTypeRequest, svc: FuturesService = Writer) -> dict[str, Any]:
    return await svc.set_margin_type(body)


@router.post("/position-mode")
async def set_position_mode(body: s.PositionModeRequest, svc: FuturesService = Writer) -> dict[str, Any]:
    return await svc.set_position_mode(body)


@router.post("/position-margin")
async def adjust_position_margin(body: s.PositionMarginRequest, svc: FuturesService = Writer) -> dict[str, Any]:
    return await svc.adjust_position_margin(body)


# --- orders --------------------------------------------------------------------


@router.post("/orders", response_model=s.OrderResult, status_code=status.HTTP_201_CREATED)
async def create_order(body: s.OrderCreate, svc: FuturesService = Writer) -> s.OrderResult:
    return await svc.place_order(body)


@router.put("/orders/{order_id}")
async def amend_order(order_id: int, body: s.OrderAmend, svc: FuturesService = Writer) -> dict[str, Any]:
    return await svc.amend_order(order_id, body)


@router.delete("/orders/{order_id}")
async def cancel_order(
    order_id: int,
    symbol: str = Query(pattern=s.SYMBOL_PATTERN),
    is_algo: bool = Query(False, description="True for conditional (algo) orders: order_id is the algoId"),
    svc: FuturesService = Writer,
) -> dict[str, Any]:
    return await svc.cancel_order(symbol.upper(), order_id, is_algo)


@router.delete("/orders")
async def cancel_all_orders(symbol: str = Query(pattern=s.SYMBOL_PATTERN), svc: FuturesService = Writer) -> dict[str, Any]:
    return await svc.cancel_all_orders(symbol.upper())


# --- positions -----------------------------------------------------------------


@router.post("/positions/tpsl")
async def set_position_tpsl(body: s.TpSlRequest, svc: FuturesService = Writer) -> dict[str, Any]:
    return await svc.set_position_tpsl(body)


@router.post("/positions/close")
async def close_position(body: s.ClosePositionRequest, svc: FuturesService = Writer) -> dict[str, Any]:
    return await svc.close_position(body)


@router.post("/positions/close-all")
async def close_all_positions(svc: FuturesService = Writer) -> dict[str, Any]:
    return await svc.close_all_positions()
