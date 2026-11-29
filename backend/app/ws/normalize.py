"""Turn raw Binance stream/REST payloads into the compact JSON the frontend consumes."""

from typing import Any


def _f(value: Any) -> float:
    try:
        return float(value)
    except (TypeError, ValueError):
        return 0.0


def _opt_f(value: Any) -> float | None:
    if value in (None, ""):
        return None
    return _f(value)


def normalize_mark_prices(payload: Any) -> list[dict[str, Any]]:
    """`!markPrice@arr@1s` frame (a list of markPriceUpdate objects) -> compact list."""
    items = payload if isinstance(payload, list) else [payload]
    out: list[dict[str, Any]] = []
    for item in items:
        if not isinstance(item, dict) or item.get("e") != "markPriceUpdate" or "s" not in item:
            continue
        out.append(
            {
                "symbol": item["s"],
                "mark_price": _f(item.get("p")),
                "index_price": _f(item.get("i")),
                "funding_rate": _f(item.get("r")),
                "next_funding_time": int(item.get("T") or 0),
                "event_time": int(item.get("E") or 0),
            }
        )
    return out


def normalize_account_update(event: dict[str, Any]) -> dict[str, Any]:
    data = event.get("a") or {}
    return {
        "type": "account_update",
        "event_time": int(event.get("E") or 0),
        "reason": data.get("m"),
        "balances": [
            {
                "asset": b.get("a"),
                "wallet_balance": _f(b.get("wb")),
                "cross_wallet_balance": _f(b.get("cw")),
                "balance_change": _f(b.get("bc")),
            }
            for b in data.get("B", [])
        ],
        "positions": [
            {
                "symbol": p.get("s"),
                "position_side": p.get("ps", "BOTH"),
                "position_amt": _f(p.get("pa")),
                "entry_price": _f(p.get("ep")),
                "break_even_price": _f(p.get("bep")),
                "accumulated_realized": _f(p.get("cr")),
                "unrealized_pnl": _f(p.get("up")),
                "margin_type": str(p.get("mt", "")).upper(),
                "isolated_wallet": _f(p.get("iw")),
            }
            for p in data.get("P", [])
        ],
    }


def normalize_order_trade_update(event: dict[str, Any]) -> dict[str, Any]:
    o = event.get("o") or {}
    return {
        "type": "order_update",
        "event_time": int(event.get("E") or 0),
        "execution_type": o.get("x"),
        "order": {
            **_order_common(
                order_id=o.get("i"),
                client_order_id=o.get("c"),
                symbol=o.get("s"),
                side=o.get("S"),
                order_type=o.get("o"),
                original_type=o.get("ot"),
                time_in_force=o.get("f"),
                status=o.get("X"),
                quantity=o.get("q"),
                filled_qty=o.get("z"),
                price=o.get("p"),
                avg_price=o.get("ap"),
                stop_price=o.get("sp"),
                reduce_only=o.get("R"),
                close_position=o.get("cp"),
                position_side=o.get("ps"),
                working_type=o.get("wt"),
                activation_price=o.get("AP"),
                callback_rate=o.get("cr"),
                update_time=o.get("T"),
            ),
            "last_filled_qty": _f(o.get("l")),
            "last_filled_price": _f(o.get("L")),
            "commission": _f(o.get("n")),
            "commission_asset": o.get("N"),
            "trade_id": o.get("t"),
            "realized_pnl": _f(o.get("rp")),
        },
    }


ALGO_FINAL_STATUSES = frozenset({"TRIGGERED", "FINISHED", "CANCELED", "REJECTED", "EXPIRED"})


def normalize_algo_update(event: dict[str, Any]) -> dict[str, Any]:
    """ALGO_UPDATE (conditional order lifecycle) -> `algo_update`.

    The order is shaped like `order_update.order` plus `is_algo`/`algo_id`; `order_id` is the algoId.
    A TRIGGERED order spawns a regular order whose fills arrive as ORDER_TRADE_UPDATE (`triggered_order_id`).
    """
    o = event.get("o") or {}
    status = o.get("X")
    return {
        "type": "algo_update",
        "event_time": int(event.get("E") or 0),
        "execution_type": status,
        "final": status in ALGO_FINAL_STATUSES,
        "triggered_order_id": o.get("ai") or None,
        "reason": o.get("rm") or None,
        "order": {
            **_order_common(
                order_id=o.get("aid"),
                client_order_id=o.get("caid"),
                symbol=o.get("s"),
                side=o.get("S"),
                order_type=o.get("o"),
                original_type=o.get("o"),
                time_in_force=o.get("f"),
                status=status,
                quantity=o.get("q"),
                filled_qty=0,
                price=o.get("p"),
                avg_price=0,
                stop_price=o.get("tp"),
                reduce_only=o.get("R"),
                close_position=o.get("cp"),
                position_side=o.get("ps"),
                working_type=o.get("wt"),
                activation_price=o.get("ap"),
                callback_rate=o.get("cr"),
                update_time=event.get("E") or event.get("T"),
            ),
            "is_algo": True,
            "algo_id": o.get("aid"),
        },
    }


def normalize_account_config_update(event: dict[str, Any]) -> dict[str, Any] | None:
    config = event.get("ac")
    if isinstance(config, dict) and "l" in config:
        return {
            "type": "leverage_update",
            "event_time": int(event.get("E") or 0),
            "symbol": config.get("s"),
            "leverage": int(config["l"]),
        }
    return None


def normalize_margin_call(event: dict[str, Any]) -> dict[str, Any]:
    return {
        "type": "margin_call",
        "event_time": int(event.get("E") or 0),
        "cross_wallet_balance": _f(event.get("cw")),
        "positions": [
            {
                "symbol": p.get("s"),
                "position_side": p.get("ps", "BOTH"),
                "position_amt": _f(p.get("pa")),
                "margin_type": str(p.get("mt", "")).upper(),
                "mark_price": _f(p.get("mp")),
                "unrealized_pnl": _f(p.get("up")),
                "maint_margin_required": _f(p.get("mm")),
            }
            for p in event.get("p", [])
        ],
    }


def normalize_rest_order(order: dict[str, Any]) -> dict[str, Any]:
    """Open-order from REST in the same shape as `order_update.order` (without trade fields)."""
    is_algo = bool(order.get("isAlgo"))
    common = _order_common(
        order_id=order.get("orderId"),
        client_order_id=order.get("clientOrderId"),
        symbol=order.get("symbol"),
        side=order.get("side"),
        order_type=order.get("type"),
        original_type=order.get("origType"),
        time_in_force=order.get("timeInForce"),
        status=order.get("status"),
        quantity=order.get("origQty"),
        filled_qty=order.get("executedQty"),
        price=order.get("price"),
        avg_price=order.get("avgPrice"),
        stop_price=order.get("stopPrice"),
        reduce_only=order.get("reduceOnly"),
        close_position=order.get("closePosition"),
        position_side=order.get("positionSide"),
        working_type=order.get("workingType"),
        activation_price=order.get("activatePrice"),
        callback_rate=order.get("priceRate"),
        update_time=order.get("updateTime"),
    )
    if is_algo:
        common["is_algo"] = True
        common["algo_id"] = order.get("algoId")
    return common


def _order_common(**f: Any) -> dict[str, Any]:
    return {
        "order_id": f["order_id"],
        "client_order_id": f["client_order_id"],
        "symbol": f["symbol"],
        "side": f["side"],
        "order_type": f["order_type"],
        "original_type": f["original_type"],
        "time_in_force": f["time_in_force"],
        "status": f["status"],
        "quantity": _f(f["quantity"]),
        "filled_qty": _f(f["filled_qty"]),
        "price": _f(f["price"]),
        "avg_price": _f(f["avg_price"]),
        "stop_price": _f(f["stop_price"]),
        "reduce_only": bool(f["reduce_only"]),
        "close_position": bool(f["close_position"]),
        "position_side": f["position_side"] or "BOTH",
        "working_type": f["working_type"],
        "activation_price": _opt_f(f["activation_price"]),
        "callback_rate": _opt_f(f["callback_rate"]),
        "update_time": int(f["update_time"] or 0),
    }


def normalize_user_event(event: Any) -> dict[str, Any] | None:
    """Map a user-data-stream event to a frontend message; None for events we do not forward."""
    if not isinstance(event, dict):
        return None
    kind = event.get("e")
    if kind == "ACCOUNT_UPDATE":
        return normalize_account_update(event)
    if kind == "ORDER_TRADE_UPDATE":
        return normalize_order_trade_update(event)
    if kind == "ALGO_UPDATE":
        return normalize_algo_update(event)
    if kind == "ACCOUNT_CONFIG_UPDATE":
        return normalize_account_config_update(event)
    if kind == "MARGIN_CALL":
        return normalize_margin_call(event)
    return None
