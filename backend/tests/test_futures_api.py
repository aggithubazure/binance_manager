import itertools
import time
from urllib.parse import parse_qsl, urlsplit

import httpx
import pytest
import respx
from sqlalchemy import select

from app.models import AuditLog
from tests.conftest import API_KEY, API_SECRET
from tests.test_precision import BTC_RAW

BASE = "https://fapi.binance.com"

EXCHANGE_INFO = {
    "symbols": [
        BTC_RAW,
        {**BTC_RAW, "symbol": "OLDUSDT", "status": "SETTLING"},
    ]
}


def q(request: httpx.Request) -> dict[str, str]:
    return dict(parse_qsl(urlsplit(str(request.url)).query))


def err(code: int, msg: str = "Binance says no", status: int = 400) -> httpx.Response:
    return httpx.Response(status, json={"code": code, "msg": msg})


@pytest.fixture
def algo_ids():
    counter = itertools.count(5000)

    def responder(request: httpx.Request) -> httpx.Response:
        p = q(request)
        return httpx.Response(
            200,
            json={
                "algoId": next(counter),
                "clientAlgoId": p.get("clientAlgoId", "cid"),
                "algoType": p.get("algoType"),
                "orderType": p.get("type"),
                "symbol": p.get("symbol"),
                "side": p.get("side"),
                "positionSide": p.get("positionSide", "BOTH"),
                "quantity": p.get("quantity", "0"),
                "algoStatus": "NEW",
                "triggerPrice": p.get("triggerPrice", "0"),
                "price": p.get("price", "0"),
                "workingType": p.get("workingType", "CONTRACT_PRICE"),
                "closePosition": p.get("closePosition") == "true",
                "reduceOnly": p.get("reduceOnly") == "true",
            },
        )

    return responder


@pytest.fixture
def binance(algo_ids):
    with respx.mock(assert_all_called=False) as router:
        router.get(f"{BASE}/fapi/v1/exchangeInfo").mock(return_value=httpx.Response(200, json=EXCHANGE_INFO))
        router.get(f"{BASE}/fapi/v1/premiumIndex").mock(
            return_value=httpx.Response(200, json={"symbol": "BTCUSDT", "markPrice": "65000.50"})
        )
        # Conditional orders live on the Algo Order API; default to "none open" and echo placed orders.
        router.get(f"{BASE}/fapi/v1/openAlgoOrders").mock(return_value=httpx.Response(200, json=[]))
        router.post(f"{BASE}/fapi/v1/algoOrder").mock(side_effect=algo_ids)
        yield router


@pytest.fixture
async def acct(client, auth_headers, account_payload) -> str:
    resp = await client.post("/api/accounts", json=account_payload, headers=auth_headers)
    assert resp.status_code == 201
    return resp.json()["id"]


@pytest.fixture
def order_ids():
    counter = itertools.count(1000)

    def responder(request: httpx.Request) -> httpx.Response:
        p = q(request)
        return httpx.Response(
            200,
            json={
                "orderId": next(counter),
                "symbol": p.get("symbol"),
                "side": p.get("side"),
                "type": p.get("type"),
                "status": "NEW",
                "origQty": p.get("quantity", "0"),
                "price": p.get("price", "0"),
                "stopPrice": p.get("stopPrice", "0"),
            },
        )

    return responder


async def audits(app, action=None):
    async with app.state.sessionmaker() as s:
        rows = (await s.execute(select(AuditLog).order_by(AuditLog.id))).scalars().all()
    return [r for r in rows if action is None or r.action == action]


def assert_no_secrets(rows):
    blob = " ".join(f"{r.payload_json} {r.error_message}" for r in rows)
    assert API_KEY not in blob and API_SECRET not in blob and "signature" not in blob


def position(symbol="BTCUSDT", amt="0.010", side="BOTH", mark="65000", **extra):
    return {
        "symbol": symbol,
        "positionAmt": amt,
        "positionSide": side,
        "entryPrice": "64000",
        "markPrice": mark,
        "liquidationPrice": "50000",
        "leverage": "10",
        "marginType": "cross",
        "unRealizedProfit": "10",
        "notional": "650",
        "isolatedMargin": "0",
        **extra,
    }


def open_order(order_id, order_type, side="SELL", stop="70000", close=True, symbol="BTCUSDT", ps="BOTH"):
    return {
        "orderId": order_id,
        "symbol": symbol,
        "side": side,
        "type": order_type,
        "stopPrice": stop,
        "closePosition": close,
        "positionSide": ps,
        "workingType": "MARK_PRICE",
        "status": "NEW",
    }


def algo_open(algo_id, order_type, side="SELL", trigger="70000", close=True, symbol="BTCUSDT", ps="BOTH", **extra):
    """A row of GET /fapi/v1/openAlgoOrders."""
    return {
        "algoId": algo_id,
        "clientAlgoId": f"c{algo_id}",
        "algoType": "CONDITIONAL",
        "orderType": order_type,
        "symbol": symbol,
        "side": side,
        "positionSide": ps,
        "quantity": "0" if close else "0.01",
        "algoStatus": "NEW",
        "triggerPrice": trigger,
        "price": "0",
        "workingType": "MARK_PRICE",
        "closePosition": close,
        "reduceOnly": False,
        "priceProtect": False,
        "timeInForce": "GTC",
        "createTime": 1700000000000,
        "updateTime": 1700000000000,
        **extra,
    }


def url(acct, path):
    return f"/api/futures/{acct}{path}"


# --- auth / access ---------------------------------------------------------------


@pytest.mark.parametrize(
    "method,path",
    [
        ("GET", "/balance"),
        ("GET", "/pnl-history"),
        ("GET", "/positions"),
        ("GET", "/open-orders"),
        ("GET", "/position-mode"),
        ("GET", "/symbol-config"),
        ("GET", "/history/orders"),
        ("GET", "/history/trades"),
        ("GET", "/history/funding"),
        ("POST", "/margin-type"),
        ("POST", "/position-mode"),
        ("POST", "/position-margin"),
        ("POST", "/orders"),
        ("PUT", "/orders/1"),
        ("DELETE", "/orders/1"),
        ("DELETE", "/orders"),
        ("POST", "/positions/tpsl"),
        ("POST", "/positions/close"),
        ("POST", "/positions/close-all"),
    ],
)
async def test_every_futures_endpoint_requires_auth(client, acct, method, path):
    resp = await client.request(method, url(acct, path), json={})
    assert resp.status_code == 401


async def test_exchange_info_endpoints_require_auth(client):
    assert (await client.get("/api/exchange-info")).status_code == 401
    assert (await client.post("/api/exchange-info/refresh")).status_code == 401


async def test_unknown_account_is_404(client, auth_headers, binance):
    resp = await client.get(
        url("00000000-0000-0000-0000-000000000000", "/balance"), headers=auth_headers
    )
    assert resp.status_code == 404


async def test_inactive_account_can_read_but_not_trade(client, auth_headers, acct, binance):
    await client.put(f"/api/accounts/{acct}", json={"is_active": False}, headers=auth_headers)
    binance.get(f"{BASE}/fapi/v2/account").mock(return_value=httpx.Response(200, json={"canTrade": True}))
    assert (await client.get(url(acct, "/balance"), headers=auth_headers)).status_code == 200
    resp = await client.post(url(acct, "/leverage"), json={"symbol": "BTCUSDT", "leverage": 5}, headers=auth_headers)
    assert resp.status_code == 409


# --- exchange info ---------------------------------------------------------------


async def test_exchange_info_list_get_and_refresh(client, auth_headers, binance):
    listing = (await client.get("/api/exchange-info", headers=auth_headers)).json()
    assert listing["count"] == 1 and listing["symbols"][0]["symbol"] == "BTCUSDT"
    assert listing["symbols"][0]["tick_size"] == "0.1"

    all_symbols = (await client.get("/api/exchange-info?trading_only=false", headers=auth_headers)).json()
    assert all_symbols["count"] == 2

    one = (await client.get("/api/exchange-info/btcusdt", headers=auth_headers)).json()
    assert one["step_size"] == "0.001" and one["min_notional"] == "100"

    unknown = await client.get("/api/exchange-info/NOPEUSDT", headers=auth_headers)
    assert unknown.status_code == 422 and unknown.json()["code"] == "UNKNOWN_SYMBOL"

    refreshed = (await client.post("/api/exchange-info/refresh", headers=auth_headers)).json()
    assert refreshed["count"] == 2


async def test_exchange_info_loaded_at_startup_and_failure_is_not_fatal(tmp_path):
    from app.db import Base
    from app.main import create_app
    from tests.conftest import make_settings

    with respx.mock(assert_all_called=False) as router:
        route = router.get(f"{BASE}/fapi/v1/exchangeInfo").mock(return_value=httpx.Response(200, json=EXCHANGE_INFO))
        app = create_app(make_settings(str(tmp_path / "a.db"), exchange_info_load_on_startup=True))
        async with app.state.engine.begin() as conn:
            await conn.run_sync(Base.metadata.create_all)
        async with app.router.lifespan_context(app):
            assert route.call_count == 1
            assert app.state.exchange_info.loaded_at(False) is not None

        route.mock(return_value=httpx.Response(503, text="down"))
        app2 = create_app(make_settings(str(tmp_path / "b.db"), exchange_info_load_on_startup=True))
        async with app2.state.engine.begin() as conn:
            await conn.run_sync(Base.metadata.create_all)
        async with app2.router.lifespan_context(app2):
            assert app2.state.exchange_info.loaded_at(False) is None


async def test_unknown_symbol_is_loaded_lazily_and_non_trading_rejected(client, auth_headers, acct, binance):
    resp = await client.post(
        url(acct, "/orders"),
        json={"symbol": "OLDUSDT", "side": "BUY", "type": "MARKET", "quantity": "1"},
        headers=auth_headers,
    )
    assert resp.status_code == 422 and resp.json()["code"] == "SYMBOL_NOT_TRADING"


# --- balance / positions / open orders ---------------------------------------------


async def test_balance(client, auth_headers, acct, binance):
    route = binance.get(f"{BASE}/fapi/v2/account").mock(
        return_value=httpx.Response(
            200,
            json={
                "canTrade": True,
                "totalWalletBalance": "1000.5",
                "totalMarginBalance": "1010.5",
                "availableBalance": "900.25",
                "totalUnrealizedProfit": "10",
                "totalMaintMargin": "50.525",
                "totalInitialMargin": "110",
                "assets": [
                    {"asset": "USDT", "walletBalance": "1000.5", "availableBalance": "900.25", "unrealizedProfit": "10", "marginBalance": "1010.5"},
                    {"asset": "BNB", "walletBalance": "0", "availableBalance": "0", "unrealizedProfit": "0", "marginBalance": "0"},
                ],
            },
        )
    )
    resp = await client.get(url(acct, "/balance"), headers=auth_headers)
    assert resp.status_code == 200
    body = resp.json()
    assert body["assets"] == [
        {"asset": "USDT", "wallet_balance": 1000.5, "available_balance": 900.25, "unrealized_pnl": 10.0, "margin_balance": 1010.5}
    ]
    assert body["wallet_balance"] == 1000.5 and body["margin_balance"] == 1010.5
    assert body["available_balance"] == 900.25 and body["unrealized_pnl"] == 10
    assert body["margin_ratio"] == 5.0 and body["can_trade"] is True
    request = route.calls.last.request
    assert request.headers["X-MBX-APIKEY"] == API_KEY
    assert API_SECRET not in resp.text and API_SECRET not in str(request.url)


async def test_positions_filter_zero_and_attach_tpsl(client, auth_headers, acct, binance):
    binance.get(f"{BASE}/fapi/v2/positionRisk").mock(
        return_value=httpx.Response(
            200,
            json=[
                position(),
                position("ETHUSDT", amt="0"),
                position("SOLUSDT", amt="-3", mark="100", notional="-300", unRealizedProfit="-6"),
            ],
        )
    )
    binance.get(f"{BASE}/fapi/v1/openOrders").mock(
        return_value=httpx.Response(200, json=[open_order(3, "STOP_MARKET", stop="1", close=False)])
    )
    binance.get(f"{BASE}/fapi/v1/openAlgoOrders").mock(
        return_value=httpx.Response(
            200,
            json=[
                algo_open(1, "TAKE_PROFIT_MARKET", trigger="70000"),
                algo_open(2, "STOP_MARKET", trigger="60000"),
                algo_open(4, "STOP_MARKET", trigger="120", side="BUY", symbol="SOLUSDT"),
            ],
        )
    )
    resp = await client.get(url(acct, "/positions"), headers=auth_headers)
    assert resp.status_code == 200
    body = {p["symbol"]: p for p in resp.json()}
    assert set(body) == {"BTCUSDT", "SOLUSDT"}
    btc, sol = body["BTCUSDT"], body["SOLUSDT"]
    assert btc["side"] == "LONG" and btc["size"] == 0.01 and btc["leverage"] == 10
    assert btc["take_profit"]["stop_price"] == 70000 and btc["take_profit"]["order_id"] == 1
    assert btc["take_profit"]["is_algo"] is True
    assert btc["stop_loss"]["stop_price"] == 60000 and btc["stop_loss"]["order_id"] == 2
    assert btc["roe_percent"] == pytest.approx(10 / 65 * 100, rel=1e-3)
    assert sol["side"] == "SHORT" and sol["size"] == 3
    assert sol["take_profit"] is None and sol["stop_loss"]["order_id"] == 4


async def test_open_orders_merge_regular_and_algo_orders(client, auth_headers, acct, binance):
    route = binance.get(f"{BASE}/fapi/v1/openOrders").mock(
        return_value=httpx.Response(200, json=[open_order(9, "LIMIT", close=False)])
    )
    algo_route = binance.get(f"{BASE}/fapi/v1/openAlgoOrders").mock(
        return_value=httpx.Response(200, json=[algo_open(77, "STOP_MARKET", trigger="64000")])
    )
    resp = await client.get(url(acct, "/open-orders?symbol=btcusdt"), headers=auth_headers)
    assert resp.status_code == 200
    by_id = {o["orderId"]: o for o in resp.json()}
    assert set(by_id) == {9, 77}
    assert by_id[77]["isAlgo"] is True and by_id[77]["algoId"] == 77 and by_id[77]["type"] == "STOP_MARKET"
    assert by_id[77]["stopPrice"] == "64000" and by_id[77]["status"] == "NEW" and by_id[77]["closePosition"] is True
    assert "isAlgo" not in by_id[9]
    assert q(route.calls.last.request)["symbol"] == "BTCUSDT" and q(algo_route.calls.last.request)["symbol"] == "BTCUSDT"


async def test_open_orders_survive_algo_endpoint_failure(client, auth_headers, acct, binance):
    binance.get(f"{BASE}/fapi/v1/openOrders").mock(
        return_value=httpx.Response(200, json=[open_order(9, "LIMIT", close=False)])
    )
    binance.get(f"{BASE}/fapi/v1/openAlgoOrders").mock(return_value=err(-1000, "boom", 500))
    resp = await client.get(url(acct, "/open-orders"), headers=auth_headers)
    assert resp.status_code == 200 and [o["orderId"] for o in resp.json()] == [9]


async def test_open_orders_passthrough_with_symbol_filter(client, auth_headers, acct, binance):
    route = binance.get(f"{BASE}/fapi/v1/openOrders").mock(
        return_value=httpx.Response(200, json=[open_order(9, "LIMIT", close=False)])
    )
    resp = await client.get(url(acct, "/open-orders?symbol=btcusdt"), headers=auth_headers)
    assert resp.status_code == 200 and resp.json()[0]["orderId"] == 9
    assert q(route.calls.last.request)["symbol"] == "BTCUSDT"


# --- income / PnL ------------------------------------------------------------------


async def test_pnl_history_aggregates_by_day(client, auth_headers, acct, binance):
    now = int(time.time() * 1000)
    day = 86_400_000
    income = {
        "REALIZED_PNL": [
            {"time": now - 1000, "income": "12.5", "incomeType": "REALIZED_PNL"},
            {"time": now - 2000, "income": "-2.5", "incomeType": "REALIZED_PNL"},
            {"time": now - day, "income": "-4", "incomeType": "REALIZED_PNL"},
        ],
        "FUNDING_FEE": [{"time": now - 1000, "income": "-0.5"}],
        "COMMISSION": [{"time": now - 1000, "income": "-1"}, {"time": now - day, "income": "-0.25"}],
    }
    seen = []

    def handler(request):
        p = q(request)
        seen.append(p)
        return httpx.Response(200, json=income[p["incomeType"]])

    binance.get(f"{BASE}/fapi/v1/income").mock(side_effect=handler)
    resp = await client.get(url(acct, "/pnl-history?days=3"), headers=auth_headers)
    assert resp.status_code == 200
    body = resp.json()

    assert {p["incomeType"] for p in seen} == {"REALIZED_PNL", "FUNDING_FEE", "COMMISSION"}
    assert len(body["days"]) == 3
    today, yesterday, oldest = body["days"][-1], body["days"][-2], body["days"][0]
    assert today["realized_pnl"] == 10 and today["funding_fee"] == -0.5 and today["commission"] == -1
    assert today["net"] == 8.5 and today["trades"] == 2
    assert yesterday["net"] == -4.25
    assert oldest["net"] == 0 and oldest["trades"] == 0  # zero-filled day
    assert today["cumulative_net"] == pytest.approx(4.25)
    totals = body["totals"]
    assert totals["realized_pnl"] == 6.0 and totals["net"] == 4.25 and totals["trades"] == 3
    assert totals["profitable_days"] == 1 and totals["losing_days"] == 1


async def test_pnl_history_pages_and_respects_timezone(client, auth_headers, acct, binance):
    now = int(time.time() * 1000)
    calls = {"REALIZED_PNL": 0}

    def handler(request):
        p = q(request)
        if p["incomeType"] != "REALIZED_PNL":
            return httpx.Response(200, json=[])
        calls["REALIZED_PNL"] += 1
        if calls["REALIZED_PNL"] == 1:
            return httpx.Response(200, json=[{"time": now - 5000 + i, "income": "0.01"} for i in range(1000)])
        assert int(p["startTime"]) == now - 5000 + 999 + 1
        return httpx.Response(200, json=[{"time": now - 10, "income": "1"}])

    route = binance.get(f"{BASE}/fapi/v1/income").mock(side_effect=handler)
    resp = await client.get(url(acct, "/pnl-history?days=2&tz_offset_minutes=420"), headers=auth_headers)
    body = resp.json()
    assert calls["REALIZED_PNL"] == 2
    assert body["totals"]["realized_pnl"] == pytest.approx(11.0)
    assert body["totals"]["trades"] == 1001 and body["tz_offset_minutes"] == 420
    # window starts at local midnight (UTC+7) => 17:00 UTC of the previous day
    first = int(q(route.calls[0].request)["startTime"])
    assert first % 86_400_000 == (-420 * 60_000) % 86_400_000


async def test_pnl_history_validates_days(client, auth_headers, acct, binance):
    assert (await client.get(url(acct, "/pnl-history?days=0"), headers=auth_headers)).status_code == 422
    assert (await client.get(url(acct, "/pnl-history?days=91"), headers=auth_headers)).status_code == 422


# --- account settings ----------------------------------------------------------------


async def test_leverage_margin_type_position_mode_margin(client, auth_headers, acct, binance, app):
    lev = binance.post(f"{BASE}/fapi/v1/leverage").mock(
        return_value=httpx.Response(200, json={"symbol": "BTCUSDT", "leverage": 20, "maxNotionalValue": "1000000"})
    )
    resp = await client.post(url(acct, "/leverage"), json={"symbol": "btcusdt", "leverage": 20}, headers=auth_headers)
    assert resp.status_code == 200 and resp.json()["leverage"] == 20
    assert q(lev.calls.last.request)["symbol"] == "BTCUSDT"

    mt = binance.post(f"{BASE}/fapi/v1/marginType").mock(return_value=httpx.Response(200, json={"code": 200}))
    resp = await client.post(
        url(acct, "/margin-type"), json={"symbol": "BTCUSDT", "margin_type": "ISOLATED"}, headers=auth_headers
    )
    assert resp.json()["changed"] is True and q(mt.calls.last.request)["marginType"] == "ISOLATED"
    mt.mock(return_value=err(-4046, "No need to change margin type."))
    resp = await client.post(
        url(acct, "/margin-type"), json={"symbol": "BTCUSDT", "margin_type": "ISOLATED"}, headers=auth_headers
    )
    assert resp.status_code == 200 and resp.json()["changed"] is False

    pm = binance.post(f"{BASE}/fapi/v1/positionSide/dual").mock(return_value=httpx.Response(200, json={"code": 200}))
    resp = await client.post(url(acct, "/position-mode"), json={"dual_side_position": True}, headers=auth_headers)
    assert resp.json()["changed"] is True and q(pm.calls.last.request)["dualSidePosition"] == "true"
    pm.mock(return_value=err(-4059))
    resp = await client.post(url(acct, "/position-mode"), json={"dual_side_position": True}, headers=auth_headers)
    assert resp.status_code == 200 and resp.json()["changed"] is False
    pm.mock(return_value=err(-4068))
    resp = await client.post(url(acct, "/position-mode"), json={"dual_side_position": False}, headers=auth_headers)
    assert resp.status_code == 400 and "vị thế" in resp.json()["detail"]

    margin = binance.post(f"{BASE}/fapi/v1/positionMargin").mock(
        return_value=httpx.Response(200, json={"amount": 10.5, "code": 200, "type": 1})
    )
    resp = await client.post(
        url(acct, "/position-margin"),
        json={"symbol": "BTCUSDT", "amount": "10.50", "action": "reduce", "position_side": "LONG"},
        headers=auth_headers,
    )
    assert resp.status_code == 200
    params = q(margin.calls.last.request)
    assert params["amount"] == "10.5" and params["type"] == "2" and params["positionSide"] == "LONG"

    actions = [r.action for r in await audits(app)]
    assert actions.count("LEVERAGE_CHANGE") == 1 and actions.count("MARGIN_TYPE_CHANGE") == 2
    assert actions.count("POSITION_MODE_CHANGE") == 3 and actions.count("POSITION_MARGIN_CHANGE") == 1


# --- order flow ------------------------------------------------------------------------


async def test_market_order_from_usdt_amount(client, auth_headers, acct, binance, app, order_ids):
    route = binance.post(f"{BASE}/fapi/v1/order").mock(side_effect=order_ids)
    resp = await client.post(
        url(acct, "/orders"),
        json={"symbol": "btcusdt", "side": "BUY", "type": "MARKET", "quote_amount": "1000"},
        headers=auth_headers,
    )
    assert resp.status_code == 201, resp.text
    p = q(route.calls.last.request)
    assert p["symbol"] == "BTCUSDT" and p["type"] == "MARKET" and p["side"] == "BUY"
    assert p["quantity"] == "0.015"  # 1000 / 65000.5 floored to step
    assert "reduceOnly" not in p and "price" not in p and p["newOrderRespType"] == "RESULT"
    assert resp.json()["order"]["orderId"] == 1000 and resp.json()["normalized"]["quantity"] == "0.015"

    rows = await audits(app, "ORDER_CREATE")
    assert len(rows) == 1 and rows[0].status == "success" and rows[0].symbol == "BTCUSDT"
    assert_no_secrets(rows)


async def test_limit_order_rounds_price_and_quantity(client, auth_headers, acct, binance, order_ids):
    route = binance.post(f"{BASE}/fapi/v1/order").mock(side_effect=order_ids)
    resp = await client.post(
        url(acct, "/orders"),
        json={"symbol": "BTCUSDT", "side": "BUY", "type": "LIMIT", "price": "65000.57", "quantity": "0.0029"},
        headers=auth_headers,
    )
    assert resp.status_code == 201
    p = q(route.calls.last.request)
    assert p["price"] == "65000.5" and p["quantity"] == "0.002" and p["timeInForce"] == "GTC"


@pytest.mark.parametrize(
    "extra,expected",
    [
        ({"type": "STOP_MARKET", "stop_price": "64000.07", "working_type": "CONTRACT_PRICE"},
         {"type": "STOP_MARKET", "triggerPrice": "64000", "workingType": "CONTRACT_PRICE"}),
        ({"type": "TAKE_PROFIT_MARKET", "stop_price": "70000"}, {"type": "TAKE_PROFIT_MARKET", "triggerPrice": "70000"}),
        ({"type": "STOP", "stop_price": "66000", "price": "66010"},
         {"type": "STOP", "triggerPrice": "66000", "price": "66010", "timeInForce": "GTC"}),
        ({"type": "TAKE_PROFIT", "stop_price": "70000", "price": "69990"}, {"type": "TAKE_PROFIT"}),
        ({"type": "TRAILING_STOP_MARKET", "callback_rate": "1.5", "activation_price": "66000.09"},
         {"type": "TRAILING_STOP_MARKET", "callbackRate": "1.5", "activatePrice": "66000"}),
    ],
)
async def test_conditional_order_types(client, auth_headers, acct, binance, algo_ids, extra, expected):
    algo = binance.post(f"{BASE}/fapi/v1/algoOrder").mock(side_effect=algo_ids)
    regular = binance.post(f"{BASE}/fapi/v1/order").mock(return_value=err(-4120, "use algo"))
    resp = await client.post(
        url(acct, "/orders"),
        json={"symbol": "BTCUSDT", "side": "SELL", "quantity": "0.01", "position_side": "BOTH", **extra},
        headers=auth_headers,
    )
    assert resp.status_code == 201, resp.text
    assert regular.call_count == 0  # POST /fapi/v1/order rejects conditional types with -4120
    p = q(algo.calls.last.request)
    assert p["algoType"] == "CONDITIONAL" and "stopPrice" not in p and "newOrderRespType" not in p
    for key, value in expected.items():
        assert p[key] == value
    body = resp.json()["order"]
    assert body["isAlgo"] is True and body["algoId"] == body["orderId"] and body["type"] == extra["type"]


async def test_close_position_order_sends_no_quantity(client, auth_headers, acct, binance, algo_ids):
    route = binance.post(f"{BASE}/fapi/v1/algoOrder").mock(side_effect=algo_ids)
    resp = await client.post(
        url(acct, "/orders"),
        json={"symbol": "BTCUSDT", "side": "SELL", "type": "STOP_MARKET", "stop_price": "60000", "close_position": True},
        headers=auth_headers,
    )
    assert resp.status_code == 201, resp.text
    p = q(route.calls.last.request)
    assert p["closePosition"] == "true" and "quantity" not in p and "reduceOnly" not in p
    assert p["triggerPrice"] == "60000"


async def test_reduce_only_order_skips_notional_check(client, auth_headers, acct, binance, order_ids):
    route = binance.post(f"{BASE}/fapi/v1/order").mock(side_effect=order_ids)
    resp = await client.post(
        url(acct, "/orders"),
        json={"symbol": "BTCUSDT", "side": "SELL", "type": "MARKET", "quantity": "0.001", "reduce_only": True},
        headers=auth_headers,
    )
    assert resp.status_code == 201, resp.text
    assert q(route.calls.last.request)["reduceOnly"] == "true"


async def test_order_with_attached_tp_and_sl(client, auth_headers, acct, binance, app, order_ids, algo_ids):
    route = binance.post(f"{BASE}/fapi/v1/order").mock(side_effect=order_ids)
    algo = binance.post(f"{BASE}/fapi/v1/algoOrder").mock(side_effect=algo_ids)
    resp = await client.post(
        url(acct, "/orders"),
        json={
            "symbol": "BTCUSDT",
            "side": "BUY",
            "type": "LIMIT",
            "price": "65000",
            "quantity": "0.002",
            "position_side": "LONG",
            "take_profit": {"stop_price": "70000.55"},
            "stop_loss": {"stop_price": "60000", "working_type": "CONTRACT_PRICE"},
        },
        headers=auth_headers,
    )
    assert resp.status_code == 201, resp.text
    body = resp.json()
    assert route.call_count == 1 and algo.call_count == 2
    main = q(route.calls.last.request)
    tp, sl = (q(c.request) for c in algo.calls)
    assert main["type"] == "LIMIT"
    assert tp["type"] == "TAKE_PROFIT_MARKET" and tp["side"] == "SELL" and tp["triggerPrice"] == "70000.5"
    assert tp["algoType"] == "CONDITIONAL" and "stopPrice" not in tp
    assert tp["closePosition"] == "true" and tp["positionSide"] == "LONG" and tp["workingType"] == "MARK_PRICE"
    assert "quantity" not in tp
    assert sl["type"] == "STOP_MARKET" and sl["triggerPrice"] == "60000" and sl["workingType"] == "CONTRACT_PRICE"
    assert body["take_profit"]["orderId"] == 5000 and body["stop_loss"]["orderId"] == 5001
    assert body["take_profit"]["isAlgo"] is True
    assert body["take_profit_error"] is None and body["stop_loss_error"] is None
    rows = await audits(app, "ORDER_CREATE")
    assert len(rows) == 3 and all(r.status == "success" for r in rows)
    assert_no_secrets(rows)


async def test_attached_leg_failure_does_not_fail_main_order(client, auth_headers, acct, binance, app, order_ids, algo_ids):
    def handler(request):
        if q(request)["type"] == "STOP_MARKET":
            return err(-2021, "Order would immediately trigger.")
        return algo_ids(request)

    binance.post(f"{BASE}/fapi/v1/order").mock(side_effect=order_ids)
    binance.post(f"{BASE}/fapi/v1/algoOrder").mock(side_effect=handler)
    resp = await client.post(
        url(acct, "/orders"),
        json={
            "symbol": "BTCUSDT", "side": "BUY", "type": "MARKET", "quantity": "0.002",
            "take_profit": {"stop_price": "70000"}, "stop_loss": {"stop_price": "60000"},
        },
        headers=auth_headers,
    )
    assert resp.status_code == 201
    body = resp.json()
    assert body["order"]["orderId"] and body["take_profit"]["orderId"]
    assert body["stop_loss"] is None and body["stop_loss_error"]["code"] == -2021
    assert "kích hoạt" in body["stop_loss_error"]["message"]
    assert body["stop_loss_error"]["detail"] == body["stop_loss_error"]["message"]  # frontend toast reads `detail`
    failed = [r for r in await audits(app, "ORDER_CREATE") if r.status == "failed"]
    assert len(failed) == 1


async def test_invalid_tpsl_direction_blocks_main_order(client, auth_headers, acct, binance):
    route = binance.post(f"{BASE}/fapi/v1/order")
    resp = await client.post(
        url(acct, "/orders"),
        json={
            "symbol": "BTCUSDT", "side": "BUY", "type": "LIMIT", "price": "65000", "quantity": "0.002",
            "take_profit": {"stop_price": "64000"},
        },
        headers=auth_headers,
    )
    assert resp.status_code == 422 and resp.json()["code"] == "INVALID_TPSL_PRICE"
    assert "Take Profit" in resp.json()["detail"]
    assert not route.called


@pytest.mark.parametrize(
    "body,code",
    [
        ({"type": "LIMIT", "price": "65000", "quantity": "0.001"}, "NOTIONAL_TOO_LOW"),
        ({"type": "LIMIT", "price": "65000", "quantity": "0.0004"}, "QUANTITY_TOO_LOW"),
        ({"type": "MARKET", "quantity": "200"}, "QUANTITY_TOO_HIGH"),
        ({"type": "LIMIT", "price": "10", "quantity": "1"}, "PRICE_TOO_LOW"),
        ({"type": "MARKET", "quote_amount": "10"}, "QUANTITY_TOO_LOW"),
    ],
)
async def test_local_validation_never_calls_binance(client, auth_headers, acct, binance, body, code):
    route = binance.post(f"{BASE}/fapi/v1/order")
    resp = await client.post(
        url(acct, "/orders"), json={"symbol": "BTCUSDT", "side": "BUY", **body}, headers=auth_headers
    )
    assert resp.status_code == 422, resp.text
    assert resp.json()["code"] == code and resp.json()["detail"]
    assert not route.called


@pytest.mark.parametrize(
    "body",
    [
        {"type": "MARKET"},  # no quantity
        {"type": "MARKET", "quantity": "1", "quote_amount": "100"},
        {"type": "LIMIT", "quantity": "1"},  # no price
        {"type": "STOP_MARKET", "quantity": "1"},  # no stop price
        {"type": "TRAILING_STOP_MARKET", "quantity": "1"},  # no callback
        {"type": "LIMIT", "price": "1", "quantity": "1", "close_position": True},
        {"type": "MARKET", "quantity": "1", "reduce_only": True, "take_profit": {"stop_price": "1"}},
    ],
)
async def test_invalid_order_shapes_are_422(client, auth_headers, acct, binance, body):
    resp = await client.post(
        url(acct, "/orders"), json={"symbol": "BTCUSDT", "side": "BUY", **body}, headers=auth_headers
    )
    assert resp.status_code == 422


@pytest.mark.parametrize(
    "code,status,fragment,http_status",
    [
        (-2019, 400, "Ký quỹ", 400),
        (-1111, 400, "thập phân", 400),
        (-4164, 400, "notional", 400),
        (-1003, 429, "quá nhiều", 429),
    ],
)
async def test_binance_errors_are_translated_and_audited(
    client, auth_headers, acct, binance, app, code, status, fragment, http_status
):
    binance.post(f"{BASE}/fapi/v1/order").mock(return_value=err(code, "raw english message", status))
    resp = await client.post(
        url(acct, "/orders"),
        json={"symbol": "BTCUSDT", "side": "BUY", "type": "LIMIT", "price": "65000", "quantity": "0.002"},
        headers=auth_headers,
    )
    assert resp.status_code == http_status
    body = resp.json()
    assert body["code"] == code and fragment in body["detail"] and body["binance_msg"] == "raw english message"
    rows = await audits(app, "ORDER_CREATE")
    assert len(rows) == 1 and rows[0].status == "failed" and fragment in rows[0].error_message
    assert_no_secrets(rows)


async def test_network_failure_is_gateway_error(client, auth_headers, acct, binance, app):
    binance.post(f"{BASE}/fapi/v1/order").mock(side_effect=httpx.ReadTimeout("slow"))
    resp = await client.post(
        url(acct, "/orders"),
        json={"symbol": "BTCUSDT", "side": "BUY", "type": "MARKET", "quantity": "0.002"},
        headers=auth_headers,
    )
    assert resp.status_code == 504 and "thời gian" in resp.json()["detail"]
    assert (await audits(app, "ORDER_CREATE"))[0].status == "failed"


async def test_clock_skew_is_retried_transparently(client, auth_headers, acct, binance):
    binance.get(f"{BASE}/fapi/v1/time").mock(return_value=httpx.Response(200, json={"serverTime": int(time.time() * 1000)}))
    route = binance.get(f"{BASE}/fapi/v2/account").mock(
        side_effect=[err(-1021, "outside recvWindow"), httpx.Response(200, json={"canTrade": True})]
    )
    resp = await client.get(url(acct, "/balance"), headers=auth_headers)
    assert resp.status_code == 200 and route.call_count == 2


async def test_amend_cancel_and_cancel_all(client, auth_headers, acct, binance, app):
    put = binance.put(f"{BASE}/fapi/v1/order").mock(
        return_value=httpx.Response(200, json={"orderId": 55, "symbol": "BTCUSDT", "status": "NEW", "price": "65500.5"})
    )
    resp = await client.put(
        url(acct, "/orders/55"),
        json={"symbol": "BTCUSDT", "side": "BUY", "quantity": "0.0031", "price": "65500.59"},
        headers=auth_headers,
    )
    assert resp.status_code == 200
    p = q(put.calls.last.request)
    assert p["orderId"] == "55" and p["price"] == "65500.5" and p["quantity"] == "0.003" and p["side"] == "BUY"

    delete = binance.delete(f"{BASE}/fapi/v1/order").mock(
        return_value=httpx.Response(200, json={"orderId": 55, "status": "CANCELED"})
    )
    resp = await client.delete(url(acct, "/orders/55?symbol=btcusdt"), headers=auth_headers)
    assert resp.status_code == 200 and resp.json()["status"] == "CANCELED"
    assert q(delete.calls.last.request)["orderId"] == "55"

    all_route = binance.delete(f"{BASE}/fapi/v1/allOpenOrders").mock(
        return_value=httpx.Response(200, json={"code": 200, "msg": "The operation of cancel all open order is done."})
    )
    all_algo = binance.delete(f"{BASE}/fapi/v1/algoOpenOrders").mock(
        return_value=httpx.Response(200, json={"code": 200, "msg": "success"})
    )
    resp = await client.delete(url(acct, "/orders?symbol=BTCUSDT"), headers=auth_headers)
    assert resp.status_code == 200 and q(all_route.calls.last.request)["symbol"] == "BTCUSDT"
    assert q(all_algo.calls.last.request)["symbol"] == "BTCUSDT"  # conditional orders are cancelled too
    assert (await client.delete(url(acct, "/orders"), headers=auth_headers)).status_code == 422

    delete.mock(return_value=err(-2011, "Unknown order sent."))
    resp = await client.delete(url(acct, "/orders/56?symbol=BTCUSDT"), headers=auth_headers)
    assert resp.status_code == 400 and resp.json()["code"] == -2011

    actions = [r.action for r in await audits(app)]
    for name in ("ORDER_AMEND", "ORDER_CANCEL", "ORDER_CANCEL_ALL"):
        assert name in actions
    assert [r.status for r in await audits(app, "ORDER_CANCEL")] == ["success", "failed"]


async def test_cancel_algo_order_uses_algo_endpoint(client, auth_headers, acct, binance, app):
    regular = binance.delete(f"{BASE}/fapi/v1/order").mock(return_value=err(-2011))
    algo = binance.delete(f"{BASE}/fapi/v1/algoOrder").mock(
        return_value=httpx.Response(200, json={"algoId": 77, "clientAlgoId": "c77", "code": "200", "msg": "success"})
    )
    resp = await client.delete(url(acct, "/orders/77?symbol=BTCUSDT&is_algo=true"), headers=auth_headers)
    assert resp.status_code == 200 and resp.json()["algoId"] == 77
    assert q(algo.calls.last.request)["algoId"] == "77" and regular.call_count == 0
    row = (await audits(app, "ORDER_CANCEL"))[0]
    assert row.status == "success" and row.payload_json["is_algo"] is True


@pytest.fixture
def algo_amend_env(binance, algo_ids):
    """Existing STOP_MARKET algo order 77 (long position SL); records cancel/place sequence."""
    log: list[tuple[str, str]] = []
    row = algo_open(77, "STOP_MARKET", trigger="60000", close=False, quantity="0.01", reduceOnly=True)
    binance.get(f"{BASE}/fapi/v1/algoOrder").mock(return_value=httpx.Response(200, json=row))

    def cancel(request):
        log.append(("cancel", q(request)["algoId"]))
        return httpx.Response(200, json={"algoId": 77, "code": "200", "msg": "success"})

    def place(request):
        log.append(("place", q(request)["triggerPrice"]))
        return algo_ids(request)

    binance.delete(f"{BASE}/fapi/v1/algoOrder").mock(side_effect=cancel)
    binance.post(f"{BASE}/fapi/v1/algoOrder").mock(side_effect=place)
    return log


async def test_amend_algo_order_cancels_then_replaces(client, auth_headers, acct, binance, app, algo_amend_env):
    resp = await client.put(
        url(acct, "/orders/77"),
        json={"symbol": "BTCUSDT", "side": "SELL", "is_algo": True, "stop_price": "59000.07", "quantity": "0.0123"},
        headers=auth_headers,
    )
    assert resp.status_code == 200, resp.text
    assert algo_amend_env == [("cancel", "77"), ("place", "59000")]
    placed = q([c for c in binance.calls if c.request.method == "POST"][-1].request)
    assert placed["type"] == "STOP_MARKET" and placed["quantity"] == "0.012" and placed["reduceOnly"] == "true"
    assert placed["algoType"] == "CONDITIONAL" and placed["side"] == "SELL"
    body = resp.json()
    assert body["isAlgo"] is True and body["orderId"] == 5000 and body["stopPrice"] == "59000"
    row = (await audits(app, "ORDER_AMEND"))[0]
    assert row.status == "success"
    assert_no_secrets([row])


async def test_amend_algo_order_restores_old_one_when_replace_fails(client, auth_headers, acct, binance, app, algo_amend_env, algo_ids):
    calls = {"n": 0}

    def place(request):
        calls["n"] += 1
        if calls["n"] == 1:
            return err(-2021, "Order would immediately trigger.")
        algo_amend_env.append(("restore", q(request)["triggerPrice"]))
        return algo_ids(request)

    binance.post(f"{BASE}/fapi/v1/algoOrder").mock(side_effect=place)
    resp = await client.put(
        url(acct, "/orders/77"),
        json={"symbol": "BTCUSDT", "side": "SELL", "is_algo": True, "stop_price": "59000"},
        headers=auth_headers,
    )
    assert resp.status_code == 422, resp.text
    body = resp.json()
    assert body["code"] == "ALGO_REPLACE_FAILED" and "Đã khôi phục lệnh cũ" in body["detail"]
    assert "kích hoạt" in body["detail"]
    assert algo_amend_env == [("cancel", "77"), ("restore", "60000")]
    row = (await audits(app, "ORDER_AMEND"))[0]
    assert row.status == "failed" and row.payload_json["restored"] is True


async def test_amend_algo_order_reports_when_restore_also_fails(client, auth_headers, acct, binance, app, algo_amend_env):
    binance.post(f"{BASE}/fapi/v1/algoOrder").mock(return_value=err(-2021, "would trigger"))
    resp = await client.put(
        url(acct, "/orders/77"),
        json={"symbol": "BTCUSDT", "side": "SELL", "is_algo": True, "stop_price": "59000"},
        headers=auth_headers,
    )
    assert resp.status_code == 422 and "KHÔNG khôi phục" in resp.json()["detail"]
    assert (await audits(app, "ORDER_AMEND"))[0].payload_json["restored"] is False


async def test_amend_limit_order_still_requires_price_and_quantity(client, auth_headers, acct, binance):
    resp = await client.put(
        url(acct, "/orders/55"), json={"symbol": "BTCUSDT", "side": "BUY", "quantity": "0.003"}, headers=auth_headers
    )
    assert resp.status_code == 422


# --- TP/SL replacement ----------------------------------------------------------------


@pytest.fixture
def tpsl_env(binance, algo_ids):
    """Open BTC long with an existing TP (algo 11) and SL (algo 12), plus unrelated orders."""
    log: list[tuple[str, str]] = []
    binance.get(f"{BASE}/fapi/v2/positionRisk").mock(return_value=httpx.Response(200, json=[position()]))
    binance.get(f"{BASE}/fapi/v1/openOrders").mock(
        return_value=httpx.Response(200, json=[open_order(13, "LIMIT", side="SELL", stop="0", close=False)])
    )
    binance.get(f"{BASE}/fapi/v1/openAlgoOrders").mock(
        return_value=httpx.Response(
            200,
            json=[
                algo_open(11, "TAKE_PROFIT_MARKET", trigger="70000"),
                algo_open(12, "STOP_MARKET", trigger="60000"),
                algo_open(14, "TAKE_PROFIT_MARKET", trigger="3000", symbol="ETHUSDT"),
            ],
        )
    )

    def cancel(request):
        log.append(("cancel", q(request)["algoId"]))
        return httpx.Response(200, json={"algoId": int(q(request)["algoId"]), "code": "200", "msg": "success"})

    def place(request):
        log.append(("place", q(request)["type"]))
        return algo_ids(request)

    binance.delete(f"{BASE}/fapi/v1/algoOrder").mock(side_effect=cancel)
    binance.post(f"{BASE}/fapi/v1/algoOrder").mock(side_effect=place)
    return log


async def test_tpsl_replaces_only_matching_orders_cancel_first(client, auth_headers, acct, tpsl_env, app):
    resp = await client.post(
        url(acct, "/positions/tpsl"),
        json={"symbol": "BTCUSDT", "take_profit": {"stop_price": "71000.04"}},
        headers=auth_headers,
    )
    assert resp.status_code == 200, resp.text
    assert tpsl_env == [("cancel", "11"), ("place", "TAKE_PROFIT_MARKET")]
    body = resp.json()
    assert body["cancelled_order_ids"] == [11] and body["take_profit"]["orderId"] and body["stop_loss"] is None
    rows = await audits(app, "POSITION_TPSL")
    assert len(rows) == 1 and rows[0].status == "success"
    assert_no_secrets(rows)


async def test_tpsl_replace_both_with_working_type(client, auth_headers, acct, binance, tpsl_env):
    resp = await client.post(
        url(acct, "/positions/tpsl"),
        json={
            "symbol": "BTCUSDT",
            "take_profit": {"stop_price": "72000", "working_type": "CONTRACT_PRICE"},
            "stop_loss": {"stop_price": "59000"},
        },
        headers=auth_headers,
    )
    assert resp.status_code == 200
    assert tpsl_env[:2] == [("cancel", "11"), ("cancel", "12")]
    assert [e[0] for e in tpsl_env[2:]] == ["place", "place"]
    new_orders = [q(c.request) for c in binance.calls if c.request.method == "POST"]
    assert {o["type"]: o["triggerPrice"] for o in new_orders} == {"TAKE_PROFIT_MARKET": "72000", "STOP_MARKET": "59000"}
    assert {o["type"]: o["workingType"] for o in new_orders} == {
        "TAKE_PROFIT_MARKET": "CONTRACT_PRICE",
        "STOP_MARKET": "MARK_PRICE",
    }


async def test_tpsl_can_only_cancel(client, auth_headers, acct, tpsl_env, binance):
    resp = await client.post(
        url(acct, "/positions/tpsl"), json={"symbol": "BTCUSDT", "cancel_stop_loss": True}, headers=auth_headers
    )
    assert resp.status_code == 200
    assert tpsl_env == [("cancel", "12")]
    assert resp.json()["take_profit"] is None and resp.json()["stop_loss"] is None


async def test_tpsl_sends_expected_new_order_params(client, auth_headers, acct, binance, algo_ids):
    binance.get(f"{BASE}/fapi/v2/positionRisk").mock(
        return_value=httpx.Response(200, json=[position(amt="-0.5", side="SHORT", mark="65000")])
    )
    binance.get(f"{BASE}/fapi/v1/openOrders").mock(return_value=httpx.Response(200, json=[]))
    route = binance.post(f"{BASE}/fapi/v1/algoOrder").mock(side_effect=algo_ids)
    resp = await client.post(
        url(acct, "/positions/tpsl"),
        json={
            "symbol": "BTCUSDT",
            "take_profit": {"stop_price": "60000", "working_type": "CONTRACT_PRICE"},
            "stop_loss": {"stop_price": "70000"},
        },
        headers=auth_headers,
    )
    assert resp.status_code == 200, resp.text
    tp, sl = (q(c.request) for c in route.calls)
    assert tp["algoType"] == "CONDITIONAL"
    assert tp["side"] == "BUY" and tp["type"] == "TAKE_PROFIT_MARKET" and tp["closePosition"] == "true"
    assert tp["workingType"] == "CONTRACT_PRICE" and tp["positionSide"] == "SHORT" and "quantity" not in tp
    assert sl["type"] == "STOP_MARKET" and sl["workingType"] == "MARK_PRICE" and sl["triggerPrice"] == "70000"


async def test_tpsl_wrong_direction_changes_nothing(client, auth_headers, acct, tpsl_env):
    resp = await client.post(
        url(acct, "/positions/tpsl"),
        json={"symbol": "BTCUSDT", "stop_loss": {"stop_price": "66000"}},  # SL above mark on a long
        headers=auth_headers,
    )
    assert resp.status_code == 422 and resp.json()["code"] == "INVALID_TPSL_PRICE"
    assert tpsl_env == []


async def test_tpsl_without_position_or_action(client, auth_headers, acct, binance):
    binance.get(f"{BASE}/fapi/v2/positionRisk").mock(return_value=httpx.Response(200, json=[position(amt="0")]))
    resp = await client.post(
        url(acct, "/positions/tpsl"),
        json={"symbol": "BTCUSDT", "take_profit": {"stop_price": "70000"}},
        headers=auth_headers,
    )
    assert resp.status_code == 422 and resp.json()["code"] == "NO_POSITION"
    assert (await client.post(url(acct, "/positions/tpsl"), json={"symbol": "BTCUSDT"}, headers=auth_headers)).status_code == 422


async def test_tpsl_failure_after_cancel_is_audited_with_progress(client, auth_headers, acct, binance, app, tpsl_env):
    binance.post(f"{BASE}/fapi/v1/algoOrder").mock(return_value=err(-2021, "would trigger"))
    resp = await client.post(
        url(acct, "/positions/tpsl"),
        json={"symbol": "BTCUSDT", "take_profit": {"stop_price": "71000"}},
        headers=auth_headers,
    )
    assert resp.status_code == 400 and resp.json()["code"] == -2021
    row = (await audits(app, "POSITION_TPSL"))[0]
    assert row.status == "failed" and row.payload_json["cancelled_order_ids"] == [11]


async def test_tpsl_hedge_mode_requires_side_when_both_open(client, auth_headers, acct, binance):
    binance.get(f"{BASE}/fapi/v2/positionRisk").mock(
        return_value=httpx.Response(
            200, json=[position(amt="0.01", side="LONG"), position(amt="-0.01", side="SHORT")]
        )
    )
    resp = await client.post(
        url(acct, "/positions/tpsl"),
        json={"symbol": "BTCUSDT", "take_profit": {"stop_price": "70000"}},
        headers=auth_headers,
    )
    assert resp.status_code == 422 and resp.json()["code"] == "POSITION_SIDE_REQUIRED"


# --- closing positions ------------------------------------------------------------------


async def test_close_100_percent_market_long(client, auth_headers, acct, binance, app, order_ids):
    binance.get(f"{BASE}/fapi/v2/positionRisk").mock(return_value=httpx.Response(200, json=[position(amt="0.0105")]))
    route = binance.post(f"{BASE}/fapi/v1/order").mock(side_effect=order_ids)
    resp = await client.post(url(acct, "/positions/close"), json={"symbol": "BTCUSDT"}, headers=auth_headers)
    assert resp.status_code == 200, resp.text
    p = q(route.calls.last.request)
    assert p["side"] == "SELL" and p["type"] == "MARKET" and p["quantity"] == "0.0105"
    assert p["reduceOnly"] == "true" and "positionSide" not in p
    assert resp.json()["closed_quantity"] == "0.0105"
    rows = await audits(app, "POSITION_CLOSE")
    assert len(rows) == 1 and rows[0].status == "success"
    assert_no_secrets(rows)


async def test_close_percent_limit_short(client, auth_headers, acct, binance, order_ids):
    binance.get(f"{BASE}/fapi/v2/positionRisk").mock(return_value=httpx.Response(200, json=[position(amt="-0.0105")]))
    route = binance.post(f"{BASE}/fapi/v1/order").mock(side_effect=order_ids)
    resp = await client.post(
        url(acct, "/positions/close"),
        json={"symbol": "BTCUSDT", "type": "LIMIT", "percent": "40", "price": "64000.07"},
        headers=auth_headers,
    )
    assert resp.status_code == 200, resp.text
    p = q(route.calls.last.request)
    assert p["side"] == "BUY" and p["type"] == "LIMIT" and p["timeInForce"] == "GTC"
    assert p["quantity"] == "0.004" and p["price"] == "64000" and p["reduceOnly"] == "true"


async def test_close_exact_quantity(client, auth_headers, acct, binance, order_ids):
    binance.get(f"{BASE}/fapi/v2/positionRisk").mock(return_value=httpx.Response(200, json=[position(amt="0.0105")]))
    route = binance.post(f"{BASE}/fapi/v1/order").mock(side_effect=order_ids)
    resp = await client.post(url(acct, "/positions/close"), json={"symbol": "BTCUSDT", "quantity": "0.0037"}, headers=auth_headers)
    assert resp.status_code == 200, resp.text
    p = q(route.calls.last.request)
    assert p["type"] == "MARKET" and p["quantity"] == "0.003" and p["reduceOnly"] == "true"
    assert resp.json()["closed_quantity"] == "0.003"
    resp = await client.post(url(acct, "/positions/close"), json={"symbol": "BTCUSDT", "quantity": "0.0105"}, headers=auth_headers)
    assert q(route.calls.last.request)["quantity"] == "0.0105"
    resp = await client.post(url(acct, "/positions/close"), json={"symbol": "BTCUSDT", "quantity": "0.02"}, headers=auth_headers)
    assert resp.status_code == 422 and resp.json()["code"] == "CLOSE_QTY_TOO_HIGH"
    resp = await client.post(url(acct, "/positions/close"), json={"symbol": "BTCUSDT", "quantity": "0.0004"}, headers=auth_headers)
    assert resp.status_code == 422 and resp.json()["code"] == "QUANTITY_TOO_LOW"


async def test_close_hedge_position_omits_reduce_only(client, auth_headers, acct, binance, order_ids):
    binance.get(f"{BASE}/fapi/v2/positionRisk").mock(
        return_value=httpx.Response(200, json=[position(amt="0.01", side="LONG"), position(amt="0", side="SHORT")])
    )
    route = binance.post(f"{BASE}/fapi/v1/order").mock(side_effect=order_ids)
    resp = await client.post(url(acct, "/positions/close"), json={"symbol": "BTCUSDT"}, headers=auth_headers)
    assert resp.status_code == 200, resp.text
    p = q(route.calls.last.request)
    assert p["positionSide"] == "LONG" and p["side"] == "SELL" and "reduceOnly" not in p


async def test_close_validation(client, auth_headers, acct, binance):
    binance.get(f"{BASE}/fapi/v2/positionRisk").mock(return_value=httpx.Response(200, json=[position(amt="0")]))
    resp = await client.post(url(acct, "/positions/close"), json={"symbol": "BTCUSDT"}, headers=auth_headers)
    assert resp.status_code == 422 and resp.json()["code"] == "NO_POSITION"
    for body in (
        {"symbol": "BTCUSDT", "type": "LIMIT"},
        {"symbol": "BTCUSDT", "percent": "0"},
        {"symbol": "BTCUSDT", "percent": "101"},
    ):
        assert (await client.post(url(acct, "/positions/close"), json=body, headers=auth_headers)).status_code == 422


async def test_close_all_reports_partial_failures(client, auth_headers, acct, binance, app, order_ids):
    binance.get(f"{BASE}/fapi/v2/positionRisk").mock(
        return_value=httpx.Response(
            200,
            json=[
                position(amt="0.01"),
                position("ETHUSDT", amt="0"),
                position("SOLUSDT", amt="-3"),
                position("XRPUSDT", amt="100", side="LONG"),
            ],
        )
    )

    def handler(request):
        if q(request)["symbol"] == "SOLUSDT":
            return err(-2022, "ReduceOnly Order is rejected.")
        return order_ids(request)

    route = binance.post(f"{BASE}/fapi/v1/order").mock(side_effect=handler)
    resp = await client.post(url(acct, "/positions/close-all"), headers=auth_headers)
    assert resp.status_code == 200, resp.text
    body = resp.json()
    assert (body["total"], body["closed"], body["failed"]) == (3, 2, 1)
    by_symbol = {r["symbol"]: r for r in body["results"]}
    assert by_symbol["SOLUSDT"]["status"] == "failed" and by_symbol["SOLUSDT"]["error"]["code"] == -2022
    assert by_symbol["BTCUSDT"]["status"] == "success" and by_symbol["BTCUSDT"]["order"]["orderId"]
    sent = {q(c.request)["symbol"]: q(c.request) for c in route.calls}
    assert sent["SOLUSDT"]["side"] == "BUY" and sent["SOLUSDT"]["quantity"] == "3"
    assert sent["BTCUSDT"]["type"] == "MARKET" and sent["BTCUSDT"]["reduceOnly"] == "true"
    assert "reduceOnly" not in sent["XRPUSDT"] and sent["XRPUSDT"]["positionSide"] == "LONG"
    rows = await audits(app, "POSITION_CLOSE_ALL")
    assert len(rows) == 3 and sorted(r.status for r in rows) == ["failed", "success", "success"]
    assert_no_secrets(rows)


async def test_close_all_with_no_positions(client, auth_headers, acct, binance):
    binance.get(f"{BASE}/fapi/v2/positionRisk").mock(return_value=httpx.Response(200, json=[position(amt="0")]))
    resp = await client.post(url(acct, "/positions/close-all"), headers=auth_headers)
    assert resp.json() == {"total": 0, "closed": 0, "failed": 0, "results": []}


async def test_testnet_account_uses_testnet_host_and_rules(client, auth_headers, account_payload):
    payload = {**account_payload, "is_testnet": True}
    acct_id = (await client.post("/api/accounts", json=payload, headers=auth_headers)).json()["id"]
    testnet = "https://testnet.binancefuture.com"
    with respx.mock(assert_all_called=False) as router:
        router.get(f"{testnet}/fapi/v1/exchangeInfo").mock(return_value=httpx.Response(200, json=EXCHANGE_INFO))
        router.get(f"{testnet}/fapi/v1/premiumIndex").mock(
            return_value=httpx.Response(200, json={"markPrice": "65000"})
        )
        order = router.post(f"{testnet}/fapi/v1/order").mock(
            return_value=httpx.Response(200, json={"orderId": 7, "symbol": "BTCUSDT"})
        )
        resp = await client.post(
            url(acct_id, "/orders"),
            json={"symbol": "BTCUSDT", "side": "BUY", "type": "MARKET", "quantity": "0.002"},
            headers=auth_headers,
        )
    assert resp.status_code == 201, resp.text
    assert order.called
