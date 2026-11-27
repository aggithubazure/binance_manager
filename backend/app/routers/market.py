from typing import Any

from fastapi import APIRouter, Depends, Query, Request

from app.binance.client import BinanceFuturesClient
from app.config import Settings
from app.deps import get_app_settings, get_current_user
from app.futures.schemas import SYMBOL_PATTERN

router = APIRouter(prefix="/api/market", tags=["market"], dependencies=[Depends(get_current_user)])

INTERVALS = "^(1m|3m|5m|15m|30m|1h|2h|4h|6h|8h|12h|1d|3d|1w|1M)$"


def _public_client(request: Request, settings: Settings, testnet: bool) -> BinanceFuturesClient:
    return BinanceFuturesClient(
        request.app.state.http,
        settings.binance_base_url(testnet),
        timeout=settings.binance_timeout_seconds,
        time_sync=request.app.state.time_sync,
    )


@router.get("/ticker")
async def ticker_24h(
    request: Request,
    symbol: str = Query(pattern=SYMBOL_PATTERN),
    testnet: bool = False,
    settings: Settings = Depends(get_app_settings),
) -> dict[str, Any]:
    """24h statistics (last / open / high / low) for one symbol — public Binance data."""
    data = await _public_client(request, settings, testnet).public_get("/fapi/v1/ticker/24hr", {"symbol": symbol.upper()})
    return {
        "symbol": data["symbol"],
        "last_price": float(data["lastPrice"]),
        "open_price": float(data["openPrice"]),
        "high_price": float(data["highPrice"]),
        "low_price": float(data["lowPrice"]),
        "price_change_percent": float(data["priceChangePercent"]),
        "volume": float(data["volume"]),
        "quote_volume": float(data["quoteVolume"]),
    }


@router.get("/klines")
async def klines(
    request: Request,
    symbol: str = Query(pattern=SYMBOL_PATTERN),
    interval: str = Query("15m", pattern=INTERVALS),
    limit: int = Query(120, ge=1, le=500),
    testnet: bool = False,
    settings: Settings = Depends(get_app_settings),
) -> list[dict[str, float]]:
    rows = await _public_client(request, settings, testnet).public_get(
        "/fapi/v1/klines", {"symbol": symbol.upper(), "interval": interval, "limit": limit}
    )
    return [
        {"t": int(r[0]), "o": float(r[1]), "h": float(r[2]), "l": float(r[3]), "c": float(r[4]), "v": float(r[5])}
        for r in rows
    ]
