from typing import Any

from fastapi import APIRouter, Depends, Query

from app.binance.exchange_info import ExchangeInfoCache
from app.deps import get_current_user, get_exchange_info

router = APIRouter(prefix="/api/exchange-info", tags=["exchange-info"], dependencies=[Depends(get_current_user)])


@router.get("")
async def list_symbols(
    testnet: bool = False,
    trading_only: bool = True,
    cache: ExchangeInfoCache = Depends(get_exchange_info),
) -> dict[str, Any]:
    if cache.loaded_at(testnet) is None:
        await cache.refresh(testnet)
    rules = [r for r in cache.symbols(testnet) if not trading_only or r.status == "TRADING"]
    return {"testnet": testnet, "loaded_at": cache.loaded_at(testnet), "count": len(rules), "symbols": [r.to_dict() for r in rules]}


@router.get("/{symbol}")
async def get_symbol(
    symbol: str, testnet: bool = False, cache: ExchangeInfoCache = Depends(get_exchange_info)
) -> dict[str, Any]:
    return (await cache.get_rules(symbol.upper(), testnet)).to_dict()


@router.post("/refresh")
async def refresh(
    testnet: bool = Query(False), cache: ExchangeInfoCache = Depends(get_exchange_info)
) -> dict[str, Any]:
    count = await cache.refresh(testnet)
    return {"testnet": testnet, "count": count, "loaded_at": cache.loaded_at(testnet)}
