"""Binance Algo Order API helpers (conditional orders: STOP, STOP_MARKET, TAKE_PROFIT, TAKE_PROFIT_MARKET,
TRAILING_STOP_MARKET). Since the migration of conditional orders, ``POST /fapi/v1/order`` rejects these types with
error -4120, so they must go through ``/fapi/v1/algoOrder``.

Algo orders live in their own id space (``algoId``). They are normalised here to the same shape as a regular
``/fapi/v1/openOrders`` row plus ``isAlgo: true`` / ``algoId`` so the rest of the system can treat them uniformly.
"""

from decimal import Decimal
from typing import Any

CONDITIONAL_TYPES = frozenset({"STOP", "STOP_MARKET", "TAKE_PROFIT", "TAKE_PROFIT_MARKET", "TRAILING_STOP_MARKET"})

# Order-API param name -> Algo-API param name.
_PARAM_RENAMES = {
    "stopPrice": "triggerPrice",
    "activationPrice": "activatePrice",
    "newClientOrderId": "clientAlgoId",
}
_ALGO_PARAMS = {
    "symbol", "side", "type", "positionSide", "timeInForce", "quantity", "price", "triggerPrice", "workingType",
    "priceMatch", "closePosition", "priceProtect", "reduceOnly", "activatePrice", "callbackRate", "clientAlgoId",
    "selfTradePreventionMode", "goodTillDate",
}


def to_algo_params(params: dict[str, Any]) -> dict[str, Any]:
    """Convert /fapi/v1/order style params to /fapi/v1/algoOrder params (drops anything the Algo API lacks)."""
    out: dict[str, Any] = {}
    for key, value in params.items():
        key = _PARAM_RENAMES.get(key, key)
        if key in _ALGO_PARAMS and value is not None:
            out[key] = value
    return out


def _num(value: Any) -> str:
    if value is None or value == "":
        return "0"
    return format(Decimal(str(value)), "f")


def algo_to_order(a: dict[str, Any]) -> dict[str, Any]:
    """Algo order row (REST ``openAlgoOrders`` / ``algoOrder``) -> open-order shaped dict."""
    order_type = a.get("orderType") or a.get("type") or ""
    algo_id = a.get("algoId")
    return {
        "orderId": algo_id,
        "algoId": algo_id,
        "isAlgo": True,
        "clientOrderId": a.get("clientAlgoId"),
        "symbol": a.get("symbol"),
        "side": a.get("side"),
        "type": order_type,
        "origType": order_type,
        "price": _num(a.get("price")),
        "stopPrice": _num(a.get("triggerPrice")),
        "origQty": _num(a.get("quantity")),
        "executedQty": "0",
        "avgPrice": "0",
        "status": a.get("algoStatus") or "NEW",
        "timeInForce": a.get("timeInForce") or "GTC",
        "positionSide": a.get("positionSide") or "BOTH",
        "workingType": a.get("workingType") or "CONTRACT_PRICE",
        "reduceOnly": bool(a.get("reduceOnly")),
        "closePosition": bool(a.get("closePosition")),
        "priceProtect": bool(a.get("priceProtect")),
        "activatePrice": _num(a.get("activatePrice")),
        "priceRate": _num(a.get("callbackRate")),
        "time": a.get("createTime") or 0,
        "updateTime": a.get("updateTime") or a.get("createTime") or 0,
    }
