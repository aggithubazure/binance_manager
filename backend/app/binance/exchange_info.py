import asyncio
import logging
import time
from dataclasses import asdict, dataclass
from decimal import ROUND_FLOOR, Decimal
from typing import Any

import httpx

from app.binance.client import fmt_decimal
from app.binance.errors import BinanceAPIError, BinanceNetworkError

logger = logging.getLogger(__name__)

# Re-fetch at most this often when a symbol is unknown (e.g. newly listed).
UNKNOWN_SYMBOL_REFRESH_COOLDOWN_S = 60


class OrderValidationError(Exception):
    """Local pre-flight validation failure; nothing was sent to Binance. Message is Vietnamese."""

    def __init__(self, message: str, code: str = "VALIDATION_ERROR"):
        self.code = code
        self.message = message
        super().__init__(message)


@dataclass(frozen=True)
class SymbolRules:
    symbol: str
    status: str
    contract_type: str
    base_asset: str
    quote_asset: str
    price_precision: int
    quantity_precision: int
    tick_size: Decimal
    min_price: Decimal
    max_price: Decimal
    step_size: Decimal
    min_qty: Decimal
    max_qty: Decimal
    market_step_size: Decimal
    market_min_qty: Decimal
    market_max_qty: Decimal
    min_notional: Decimal

    @classmethod
    def from_binance(cls, raw: dict[str, Any]) -> "SymbolRules":
        filters = {f["filterType"]: f for f in raw.get("filters", [])}
        price = filters.get("PRICE_FILTER", {})
        lot = filters.get("LOT_SIZE", {})
        market_lot = filters.get("MARKET_LOT_SIZE", lot)
        notional = filters.get("MIN_NOTIONAL", {})
        return cls(
            symbol=raw["symbol"],
            status=raw.get("status", ""),
            contract_type=raw.get("contractType", ""),
            base_asset=raw.get("baseAsset", ""),
            quote_asset=raw.get("quoteAsset", ""),
            price_precision=int(raw.get("pricePrecision", 8)),
            quantity_precision=int(raw.get("quantityPrecision", 8)),
            tick_size=Decimal(price.get("tickSize", "0")),
            min_price=Decimal(price.get("minPrice", "0")),
            max_price=Decimal(price.get("maxPrice", "0")),
            step_size=Decimal(lot.get("stepSize", "0")),
            min_qty=Decimal(lot.get("minQty", "0")),
            max_qty=Decimal(lot.get("maxQty", "0")),
            market_step_size=Decimal(market_lot.get("stepSize", lot.get("stepSize", "0"))),
            market_min_qty=Decimal(market_lot.get("minQty", lot.get("minQty", "0"))),
            market_max_qty=Decimal(market_lot.get("maxQty", lot.get("maxQty", "0"))),
            min_notional=Decimal(notional.get("notional", notional.get("minNotional", "0"))),
        )

    def to_dict(self) -> dict[str, Any]:
        return {k: fmt_decimal(v) if isinstance(v, Decimal) else v for k, v in asdict(self).items()}


def round_down(value: Decimal, step: Decimal) -> Decimal:
    """Floor ``value`` to a multiple of ``step`` (no-op when step is 0)."""
    if step <= 0:
        return value
    return (value / step).to_integral_value(rounding=ROUND_FLOOR) * step


def normalize_price(rules: SymbolRules, price: Decimal, *, field: str = "giá") -> Decimal:
    if price <= 0:
        raise OrderValidationError(f"{field.capitalize()} phải lớn hơn 0.", "INVALID_PRICE")
    rounded = round_down(price, rules.tick_size)
    if rounded <= 0 or (rules.min_price > 0 and rounded < rules.min_price):
        raise OrderValidationError(
            f"{field.capitalize()} {fmt_decimal(price)} thấp hơn mức tối thiểu {fmt_decimal(rules.min_price)} "
            f"của {rules.symbol}.",
            "PRICE_TOO_LOW",
        )
    if rules.max_price > 0 and rounded > rules.max_price:
        raise OrderValidationError(
            f"{field.capitalize()} {fmt_decimal(price)} vượt mức tối đa {fmt_decimal(rules.max_price)} "
            f"của {rules.symbol}.",
            "PRICE_TOO_HIGH",
        )
    return rounded


def normalize_quantity(rules: SymbolRules, quantity: Decimal, *, market: bool = False) -> Decimal:
    step, min_qty, max_qty = (
        (rules.market_step_size, rules.market_min_qty, rules.market_max_qty)
        if market
        else (rules.step_size, rules.min_qty, rules.max_qty)
    )
    if quantity <= 0:
        raise OrderValidationError("Khối lượng phải lớn hơn 0.", "INVALID_QUANTITY")
    rounded = round_down(quantity, step)
    if rounded <= 0 or rounded < min_qty:
        raise OrderValidationError(
            f"Khối lượng {fmt_decimal(quantity)} (sau khi làm tròn: {fmt_decimal(rounded)}) nhỏ hơn mức tối thiểu "
            f"{fmt_decimal(min_qty)} của {rules.symbol}.",
            "QUANTITY_TOO_LOW",
        )
    if max_qty > 0 and rounded > max_qty:
        raise OrderValidationError(
            f"Khối lượng {fmt_decimal(rounded)} vượt mức tối đa {fmt_decimal(max_qty)} của {rules.symbol}.",
            "QUANTITY_TOO_HIGH",
        )
    return rounded


def check_min_notional(rules: SymbolRules, price: Decimal, quantity: Decimal) -> None:
    notional = price * quantity
    if rules.min_notional > 0 and notional < rules.min_notional:
        raise OrderValidationError(
            f"Giá trị lệnh {fmt_decimal(notional.quantize(Decimal('0.0001')))} USDT nhỏ hơn mức tối thiểu "
            f"{fmt_decimal(rules.min_notional)} USDT của {rules.symbol}.",
            "NOTIONAL_TOO_LOW",
        )


def quote_to_quantity(rules: SymbolRules, quote_amount: Decimal, ref_price: Decimal, *, market: bool = False) -> Decimal:
    """Convert a USDT notional into a coin quantity, floored to the symbol's step size."""
    if quote_amount <= 0 or ref_price <= 0:
        raise OrderValidationError("Khối lượng USDT và giá phải lớn hơn 0.", "INVALID_QUANTITY")
    return normalize_quantity(rules, quote_amount / ref_price, market=market)


class ExchangeInfoCache:
    """In-memory /fapi/v1/exchangeInfo cache, kept separately for mainnet and testnet."""

    def __init__(self, http: httpx.AsyncClient, mainnet_url: str, testnet_url: str, timeout: float = 15.0):
        self._http = http
        self._urls = {False: mainnet_url.rstrip("/"), True: testnet_url.rstrip("/")}
        self._timeout = timeout
        self._rules: dict[bool, dict[str, SymbolRules]] = {}
        self._loaded_at: dict[bool, float] = {}
        self._locks = {False: asyncio.Lock(), True: asyncio.Lock()}

    def loaded_at(self, is_testnet: bool) -> float | None:
        return self._loaded_at.get(is_testnet)

    def symbols(self, is_testnet: bool) -> list[SymbolRules]:
        return list(self._rules.get(is_testnet, {}).values())

    async def refresh(self, is_testnet: bool) -> int:
        async with self._locks[is_testnet]:
            try:
                resp = await self._http.get(f"{self._urls[is_testnet]}/fapi/v1/exchangeInfo", timeout=self._timeout)
                body = resp.json()
            except httpx.TimeoutException:
                raise BinanceNetworkError("Hết thời gian chờ khi tải exchangeInfo từ Binance", timeout=True) from None
            except (httpx.HTTPError, ValueError):
                raise BinanceNetworkError("Không tải được exchangeInfo từ Binance") from None
            if resp.status_code >= 400 or not isinstance(body, dict):
                code = body.get("code") if isinstance(body, dict) else None
                msg = body.get("msg", "") if isinstance(body, dict) else resp.text[:200]
                raise BinanceAPIError(resp.status_code, code, str(msg))
            self._rules[is_testnet] = {
                raw["symbol"]: SymbolRules.from_binance(raw) for raw in body.get("symbols", [])
            }
            self._loaded_at[is_testnet] = time.time()
            return len(self._rules[is_testnet])

    async def get_rules(self, symbol: str, is_testnet: bool) -> SymbolRules:
        loaded = self._loaded_at.get(is_testnet)
        if loaded is None:
            await self.refresh(is_testnet)
        rules = self._rules.get(is_testnet, {}).get(symbol)
        if rules is None and time.time() - (self._loaded_at.get(is_testnet) or 0) > UNKNOWN_SYMBOL_REFRESH_COOLDOWN_S:
            await self.refresh(is_testnet)
            rules = self._rules.get(is_testnet, {}).get(symbol)
        if rules is None:
            raise OrderValidationError(f"Cặp giao dịch {symbol} không tồn tại trên Binance Futures.", "UNKNOWN_SYMBOL")
        return rules

    async def get_tradable_rules(self, symbol: str, is_testnet: bool) -> SymbolRules:
        rules = await self.get_rules(symbol, is_testnet)
        if rules.status != "TRADING":
            raise OrderValidationError(
                f"Cặp giao dịch {symbol} hiện không được giao dịch (trạng thái: {rules.status}).", "SYMBOL_NOT_TRADING"
            )
        return rules

    async def refresh_loop(self, interval_seconds: float) -> None:
        """Periodically refresh every environment that has been loaded."""
        while True:
            await asyncio.sleep(interval_seconds)
            for is_testnet in list(self._loaded_at):
                try:
                    await self.refresh(is_testnet)
                except Exception as exc:  # keep serving the previous snapshot
                    logger.warning("exchangeInfo refresh failed (testnet=%s): %s", is_testnet, exc)
