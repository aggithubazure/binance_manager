import asyncio

import pytest

from app.ws.client import CLOSE_TOO_SLOW, HubClient
from app.ws.normalize import (
    normalize_account_config_update,
    normalize_margin_call,
    normalize_mark_prices,
    normalize_rest_order,
    normalize_user_event,
)
from app.ws.streams import Backoff

MARK_FRAME = [
    {"e": "markPriceUpdate", "E": 1562305380000, "s": "BTCUSDT", "p": "11794.15000000", "i": "11784.62659091",
     "P": "11784.25641265", "r": "0.00038167", "T": 1562306400000},
    {"e": "markPriceUpdate", "E": 1562305380000, "s": "ETHUSDT", "p": "1800.5", "i": "1800.1", "r": "-0.0001", "T": 1562306400000},
    {"e": "somethingElse", "s": "XRPUSDT"},
]

ACCOUNT_UPDATE = {
    "e": "ACCOUNT_UPDATE", "E": 1564745798939, "T": 1564745798938,
    "a": {
        "m": "ORDER",
        "B": [{"a": "USDT", "wb": "122624.12345678", "cw": "100.12345678", "bc": "50.12345678"}],
        "P": [{"s": "BTCUSDT", "pa": "-0.089", "ep": "19700.03933", "bep": "19700.1", "cr": "-1.0", "up": "0.00",
               "mt": "isolated", "iw": "23.12345", "ps": "BOTH"}],
    },
}

ORDER_TRADE_UPDATE = {
    "e": "ORDER_TRADE_UPDATE", "E": 1568879465651, "T": 1568879465650,
    "o": {
        "s": "BTCUSDT", "c": "TEST", "S": "SELL", "o": "TRAILING_STOP_MARKET", "f": "GTC", "q": "0.001", "p": "0",
        "ap": "0", "sp": "7103.04", "x": "NEW", "X": "NEW", "i": 8886774, "l": "0", "z": "0", "L": "0",
        "N": "USDT", "n": "0", "T": 1568879465650, "t": 0, "rp": "0", "R": False, "cp": False, "wt": "CONTRACT_PRICE",
        "ot": "TRAILING_STOP_MARKET", "ps": "LONG", "AP": "7476.89", "cr": "5.0",
    },
}


def test_mark_price_normalization_skips_foreign_frames():
    out = normalize_mark_prices(MARK_FRAME)
    assert [m["symbol"] for m in out] == ["BTCUSDT", "ETHUSDT"]
    assert out[0] == {
        "symbol": "BTCUSDT", "mark_price": 11794.15, "index_price": 11784.62659091, "funding_rate": 0.00038167,
        "next_funding_time": 1562306400000, "event_time": 1562305380000,
    }
    assert out[1]["funding_rate"] == -0.0001
    assert normalize_mark_prices({"nope": 1}) == []


def test_account_update_normalization():
    msg = normalize_user_event(ACCOUNT_UPDATE)
    assert msg["type"] == "account_update" and msg["reason"] == "ORDER" and msg["event_time"] == 1564745798939
    assert msg["balances"] == [
        {"asset": "USDT", "wallet_balance": 122624.12345678, "cross_wallet_balance": 100.12345678, "balance_change": 50.12345678}
    ]
    pos = msg["positions"][0]
    assert pos["symbol"] == "BTCUSDT" and pos["position_amt"] == -0.089 and pos["margin_type"] == "ISOLATED"
    assert pos["isolated_wallet"] == 23.12345 and pos["position_side"] == "BOTH" and pos["break_even_price"] == 19700.1


def test_order_trade_update_normalization():
    msg = normalize_user_event(ORDER_TRADE_UPDATE)
    assert msg["type"] == "order_update" and msg["execution_type"] == "NEW"
    o = msg["order"]
    assert o["order_id"] == 8886774 and o["client_order_id"] == "TEST" and o["status"] == "NEW"
    assert o["order_type"] == "TRAILING_STOP_MARKET" and o["position_side"] == "LONG"
    assert o["stop_price"] == 7103.04 and o["activation_price"] == 7476.89 and o["callback_rate"] == 5.0
    assert o["reduce_only"] is False and o["close_position"] is False and o["working_type"] == "CONTRACT_PRICE"


def test_other_user_events():
    lev = normalize_account_config_update({"e": "ACCOUNT_CONFIG_UPDATE", "E": 5, "ac": {"s": "BTCUSDT", "l": 25}})
    assert lev == {"type": "leverage_update", "event_time": 5, "symbol": "BTCUSDT", "leverage": 25}
    assert normalize_account_config_update({"e": "ACCOUNT_CONFIG_UPDATE", "ai": {"j": True}}) is None
    call = normalize_margin_call(
        {"e": "MARGIN_CALL", "E": 9, "cw": "3.5", "p": [{"s": "ETHUSDT", "ps": "LONG", "pa": "1.2", "mt": "CROSSED",
                                                          "mp": "1700", "up": "-5", "mm": "4"}]}
    )
    assert call["type"] == "margin_call" and call["positions"][0]["margin_type"] == "CROSSED"
    assert normalize_user_event({"e": "listenKeyExpired"}) is None
    assert normalize_user_event("garbage") is None


def test_rest_order_matches_stream_order_shape():
    rest = normalize_rest_order(
        {"orderId": 1, "clientOrderId": "x", "symbol": "BTCUSDT", "side": "SELL", "type": "STOP_MARKET",
         "origType": "STOP_MARKET", "timeInForce": "GTC", "status": "NEW", "origQty": "0", "executedQty": "0",
         "price": "0", "avgPrice": "0", "stopPrice": "70000", "reduceOnly": True, "closePosition": True,
         "positionSide": "BOTH", "workingType": "MARK_PRICE", "updateTime": 123}
    )
    streamed = normalize_user_event(ORDER_TRADE_UPDATE)["order"]
    assert set(rest) <= set(streamed)
    assert rest["close_position"] is True and rest["stop_price"] == 70000.0 and rest["activation_price"] is None


def test_algo_update_normalization():
    event = {
        "e": "ALGO_UPDATE", "T": 1750515742297, "E": 1750515742303,
        "o": {
            "caid": "Q5xaq5EGKgXXa0fD7fs0Ip", "aid": 2148719, "at": "CONDITIONAL", "o": "TAKE_PROFIT", "s": "BNBUSDT",
            "S": "SELL", "ps": "BOTH", "f": "GTC", "q": "0.01", "X": "CANCELED", "ai": "", "ap": "0", "aq": "0",
            "act": "0", "tp": "750", "p": "750", "V": "EXPIRE_MAKER", "wt": "CONTRACT_PRICE", "pm": "NONE",
            "cp": False, "pP": False, "R": False, "tt": 0, "gtd": 0, "rm": "Reduce Only reject",
        },
    }
    msg = normalize_user_event(event)
    assert msg["type"] == "algo_update" and msg["execution_type"] == "CANCELED" and msg["final"] is True
    assert msg["reason"] == "Reduce Only reject" and msg["triggered_order_id"] is None
    o = msg["order"]
    assert o["order_id"] == 2148719 and o["algo_id"] == 2148719 and o["is_algo"] is True
    assert o["order_type"] == "TAKE_PROFIT" and o["stop_price"] == 750 and o["price"] == 750
    assert o["client_order_id"] == "Q5xaq5EGKgXXa0fD7fs0Ip" and o["working_type"] == "CONTRACT_PRICE"

    live = normalize_user_event({**event, "o": {**event["o"], "X": "TRIGGERED", "ai": "8886774", "rm": ""}})
    assert live["final"] is True and live["triggered_order_id"] == "8886774" and live["reason"] is None
    assert normalize_user_event({**event, "o": {**event["o"], "X": "NEW"}})["final"] is False


def test_algo_rest_order_is_flagged_in_snapshot_shape():
    from app.binance.algo import algo_to_order

    row = {"algoId": 9, "clientAlgoId": "c", "orderType": "STOP_MARKET", "symbol": "BTCUSDT", "side": "SELL",
           "positionSide": "BOTH", "quantity": "0", "algoStatus": "NEW", "triggerPrice": "60000", "price": "0",
           "workingType": "MARK_PRICE", "closePosition": True, "createTime": 5, "updateTime": 6}
    rest = normalize_rest_order(algo_to_order(row))
    assert rest["is_algo"] is True and rest["algo_id"] == 9 and rest["order_id"] == 9
    assert rest["stop_price"] == 60000 and rest["close_position"] is True and rest["status"] == "NEW"


def test_backoff_grows_caps_and_resets():
    b = Backoff(base=1.0, cap=8.0, rng=lambda: 1.0)  # rng=1 -> upper bound of the jitter window
    assert [b.next_delay() for _ in range(5)] == [1.0, 2.0, 4.0, 8.0, 8.0]
    b.reset()
    assert b.next_delay() == 1.0
    low = Backoff(base=1.0, cap=8.0, rng=lambda: 0.0)  # lower bound = half
    assert [low.next_delay() for _ in range(3)] == [0.5, 1.0, 2.0]


def test_backoff_jitter_stays_in_window():
    b = Backoff(base=2.0, cap=30.0)
    for n in range(10):
        raw = min(30.0, 2.0 * 2**n)
        delay = b.next_delay()
        assert raw / 2 <= delay <= raw


async def test_client_conflates_marks_and_filters_symbols():
    c = HubClient("a", False, symbols={"BTCUSDT"})
    c.push_marks([{"symbol": "BTCUSDT", "mark_price": 1}, {"symbol": "ETHUSDT", "mark_price": 9}])
    c.push_marks([{"symbol": "BTCUSDT", "mark_price": 2}])
    msg = await c.get(1)
    assert msg["type"] == "mark_price" and msg["data"] == [{"symbol": "BTCUSDT", "mark_price": 2}]
    c.set_symbols(None)
    c.push_marks([{"symbol": "ETHUSDT", "mark_price": 9}])
    assert (await c.get(1))["data"][0]["symbol"] == "ETHUSDT"


async def test_client_delivers_snapshot_before_events_and_pings_when_idle():
    c = HubClient("a", False)
    c.push_event({"type": "order_update", "n": 1})
    c.push_marks([{"symbol": "BTCUSDT", "mark_price": 1}])
    c.push_snapshot({"type": "snapshot", "n": 1})
    c.push_snapshot({"type": "snapshot", "n": 2})  # replaces the unsent one
    order = [(await c.get(1))["type"] for _ in range(3)]
    assert order == ["snapshot", "order_update", "mark_price"]
    assert (await c.get(0.01))["type"] == "ping"


async def test_slow_client_is_closed_instead_of_growing_unbounded():
    c = HubClient("a", False, queue_size=3)
    assert all(c.push_event({"type": "x", "i": i}) for i in range(3))
    assert c.push_event({"type": "x", "i": 3}) is False
    assert c.closed and c.close_code == CLOSE_TOO_SLOW
    assert await c.get(1) is None
    assert c.push_event({"type": "x"}) is False


async def test_close_with_drain_still_delivers_queued_events():
    c = HubClient("a", False)
    c.push_event({"type": "error"})
    c.close(4502, "binance_auth_failed", drain=True)
    assert (await c.get(1))["type"] == "error"
    assert await c.get(1) is None


async def test_get_wakes_up_when_event_arrives():
    c = HubClient("a", False)
    waiter = asyncio.create_task(c.get(5))
    await asyncio.sleep(0.01)
    c.push_event({"type": "status"})
    assert (await asyncio.wait_for(waiter, 1))["type"] == "status"


def test_ws_urls_use_routed_endpoints(settings):
    events = "ORDER_TRADE_UPDATE/ACCOUNT_UPDATE/ACCOUNT_CONFIG_UPDATE/MARGIN_CALL/ALGO_UPDATE"
    assert settings.ws_market_base_url(False) == "wss://fstream.binance.com/market"
    assert settings.ws_user_stream_url(False, "LK") == f"wss://fstream.binance.com/private/ws?listenKey=LK&events={events}"
    # testnet keeps its legacy host
    assert settings.ws_market_base_url(True) == "wss://stream.binancefuture.com"
    assert settings.ws_user_stream_url(True, "LK") == "wss://stream.binancefuture.com/ws/LK"


def test_legacy_env_urls_are_upgraded_and_overridable(tmp_path):
    from tests.conftest import make_settings

    old = make_settings(
        str(tmp_path / "a.db"),
        ws_market_url_mainnet="wss://fstream.binance.com/",
        ws_private_url_mainnet="wss://fstream.binance.com/ws",
    )
    assert old.ws_market_base_url(False) == "wss://fstream.binance.com/market"
    assert old.ws_user_stream_url(False, "K").startswith("wss://fstream.binance.com/private/ws?listenKey=K&")
    custom = make_settings(str(tmp_path / "b.db"), ws_private_url_testnet="wss://example.test/private")
    assert custom.ws_user_stream_url(True, "K").startswith("wss://example.test/private/ws?listenKey=K&events=")
