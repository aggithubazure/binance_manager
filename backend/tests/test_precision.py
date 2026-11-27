from decimal import Decimal

import pytest

from app.binance.client import fmt_decimal
from app.binance.exchange_info import (
    OrderValidationError,
    SymbolRules,
    check_min_notional,
    normalize_price,
    normalize_quantity,
    quote_to_quantity,
    round_down,
)

BTC_RAW = {
    "symbol": "BTCUSDT",
    "status": "TRADING",
    "contractType": "PERPETUAL",
    "baseAsset": "BTC",
    "quoteAsset": "USDT",
    "pricePrecision": 2,
    "quantityPrecision": 3,
    "filters": [
        {"filterType": "PRICE_FILTER", "tickSize": "0.10", "minPrice": "261.10", "maxPrice": "809484"},
        {"filterType": "LOT_SIZE", "stepSize": "0.001", "minQty": "0.001", "maxQty": "1000"},
        {"filterType": "MARKET_LOT_SIZE", "stepSize": "0.001", "minQty": "0.001", "maxQty": "120"},
        {"filterType": "MIN_NOTIONAL", "notional": "100"},
    ],
}


@pytest.fixture
def btc() -> SymbolRules:
    return SymbolRules.from_binance(BTC_RAW)


def D(v: str) -> Decimal:
    return Decimal(v)


def test_from_binance_parses_filters(btc):
    assert btc.tick_size == D("0.10") and btc.step_size == D("0.001")
    assert btc.min_notional == D("100") and btc.market_max_qty == D("120")


def test_round_down_uses_decimal_not_float():
    assert round_down(D("0.3"), D("0.1")) == D("0.3")  # float math would give 0.2
    assert round_down(D("65432.19"), D("0.10")) == D("65432.1")
    assert round_down(D("5"), D("0")) == D("5")


def test_price_rounds_down_to_tick(btc):
    assert normalize_price(btc, D("65000.57")) == D("65000.5")
    assert fmt_decimal(normalize_price(btc, D("65000.50"))) == "65000.5"


def test_price_limits(btc):
    with pytest.raises(OrderValidationError) as low:
        normalize_price(btc, D("100"))
    assert low.value.code == "PRICE_TOO_LOW"
    with pytest.raises(OrderValidationError) as high:
        normalize_price(btc, D("900000"))
    assert high.value.code == "PRICE_TOO_HIGH"


def test_quantity_rounds_down_to_step(btc):
    assert normalize_quantity(btc, D("0.0029")) == D("0.002")
    assert normalize_quantity(btc, D("0.003")) == D("0.003")


def test_quantity_below_min_after_rounding(btc):
    with pytest.raises(OrderValidationError) as exc:
        normalize_quantity(btc, D("0.0009"))
    assert exc.value.code == "QUANTITY_TOO_LOW"
    assert "0.001" in exc.value.message


def test_market_orders_use_market_lot_max(btc):
    assert normalize_quantity(btc, D("500")) == D("500")
    with pytest.raises(OrderValidationError) as exc:
        normalize_quantity(btc, D("500"), market=True)
    assert exc.value.code == "QUANTITY_TOO_HIGH"


def test_min_notional(btc):
    check_min_notional(btc, D("65000"), D("0.002"))
    with pytest.raises(OrderValidationError) as exc:
        check_min_notional(btc, D("65000"), D("0.001"))
    assert exc.value.code == "NOTIONAL_TOO_LOW"


def test_quote_to_quantity_floors(btc):
    assert quote_to_quantity(btc, D("1000"), D("65000.5")) == D("0.015")
    with pytest.raises(OrderValidationError):
        quote_to_quantity(btc, D("10"), D("65000"))  # 0.00015 -> below minQty
    with pytest.raises(OrderValidationError):
        quote_to_quantity(btc, D("0"), D("65000"))


def test_fmt_decimal_never_scientific():
    assert fmt_decimal(D("1E-8")) == "0.00000001"
    assert fmt_decimal(D("1E+3")) == "1000"
    assert fmt_decimal(D("0.1500")) == "0.15"
    assert fmt_decimal(D("0")) == "0"
