import hashlib
import hmac
from decimal import Decimal
from urllib.parse import parse_qsl, urlsplit

import httpx
import pytest
import respx

from app.binance.client import BinanceFuturesClient, TimeSync
from app.binance.errors import BinanceAPIError, BinanceNetworkError, translate_error

BASE = "https://fapi.binance.com"
KEY = "test-key"
SECRET = "test-secret"


@pytest.fixture
async def http():
    async with httpx.AsyncClient() as c:
        yield c


def make(http, **kw) -> BinanceFuturesClient:
    return BinanceFuturesClient(http, BASE, KEY, SECRET, **kw)


def query_of(request: httpx.Request) -> dict[str, str]:
    return dict(parse_qsl(urlsplit(str(request.url)).query))


@respx.mock
async def test_signed_request_is_signed_and_sends_api_key(http):
    route = respx.post(f"{BASE}/fapi/v1/order").mock(return_value=httpx.Response(200, json={"orderId": 1}))
    await make(http).new_order(
        {"symbol": "BTCUSDT", "quantity": Decimal("0.0010"), "reduceOnly": True, "price": None, "closePosition": False}
    )
    request = route.calls.last.request
    raw = urlsplit(str(request.url)).query
    unsigned, _, signature = raw.rpartition("&signature=")
    assert signature == hmac.new(SECRET.encode(), unsigned.encode(), hashlib.sha256).hexdigest()
    assert request.headers["X-MBX-APIKEY"] == KEY
    q = query_of(request)
    assert q["quantity"] == "0.001" and q["reduceOnly"] == "true" and q["closePosition"] == "false"
    assert "price" not in q and q["recvWindow"] == "5000" and q["timestamp"].isdigit()
    assert SECRET not in str(request.url)


@respx.mock
@pytest.mark.parametrize(
    "method,call",
    [
        ("GET", lambda c: c.signed_get("/fapi/v1/x")),
        ("POST", lambda c: c.signed_post("/fapi/v1/x")),
        ("PUT", lambda c: c.signed_put("/fapi/v1/x")),
        ("DELETE", lambda c: c.signed_delete("/fapi/v1/x")),
    ],
)
async def test_http_verbs(http, method, call):
    route = respx.route(method=method, url__startswith=f"{BASE}/fapi/v1/x").mock(
        return_value=httpx.Response(200, json={"ok": True})
    )
    assert await call(make(http)) == {"ok": True}
    assert route.called


@respx.mock
async def test_timestamp_error_resyncs_clock_and_retries_once(http):
    server_time = 1_900_000_000_000
    respx.get(f"{BASE}/fapi/v1/time").mock(return_value=httpx.Response(200, json={"serverTime": server_time}))
    route = respx.get(f"{BASE}/fapi/v2/account").mock(
        side_effect=[
            httpx.Response(400, json={"code": -1021, "msg": "Timestamp for this request is outside of the recvWindow."}),
            httpx.Response(200, json={"canTrade": True}),
        ]
    )
    sync = TimeSync()
    assert await make(http, time_sync=sync).get_account() == {"canTrade": True}
    assert route.call_count == 2
    assert abs(int(query_of(route.calls.last.request)["timestamp"]) - server_time) < 5000
    assert sync.offset_ms(BASE) > 0


@respx.mock
async def test_timestamp_error_is_raised_if_retry_also_fails(http):
    respx.get(f"{BASE}/fapi/v1/time").mock(return_value=httpx.Response(200, json={"serverTime": 1}))
    respx.get(f"{BASE}/fapi/v2/account").mock(return_value=httpx.Response(400, json={"code": -1021, "msg": "x"}))
    with pytest.raises(BinanceAPIError) as exc:
        await make(http).get_account()
    assert exc.value.code == -1021


@respx.mock
async def test_algo_order_endpoints(http):
    post = respx.post(f"{BASE}/fapi/v1/algoOrder").mock(return_value=httpx.Response(200, json={"algoId": 1}))
    delete = respx.delete(f"{BASE}/fapi/v1/algoOrder").mock(return_value=httpx.Response(200, json={"algoId": 1}))
    delete_all = respx.delete(f"{BASE}/fapi/v1/algoOpenOrders").mock(return_value=httpx.Response(200, json={"code": 200}))
    opened = respx.get(f"{BASE}/fapi/v1/openAlgoOrders").mock(return_value=httpx.Response(200, json=[]))
    c = make(http)
    await c.new_algo_order({"symbol": "BTCUSDT", "side": "SELL", "type": "STOP_MARKET", "triggerPrice": "1"})
    await c.cancel_algo_order(1)
    await c.cancel_all_algo_orders("BTCUSDT")
    await c.get_open_algo_orders("BTCUSDT")
    sent = query_of(post.calls.last.request)
    assert sent["algoType"] == "CONDITIONAL" and sent["triggerPrice"] == "1" and "signature" in sent
    assert query_of(delete.calls.last.request)["algoId"] == "1"
    assert query_of(delete_all.calls.last.request)["symbol"] == "BTCUSDT"
    assert query_of(opened.calls.last.request)["symbol"] == "BTCUSDT"


@respx.mock
@pytest.mark.parametrize(
    "code,fragment",
    [
        (-1111, "thập phân"),
        (-2019, "Ký quỹ"),
        (-4164, "notional"),
        (-2015, "whitelist"),
        (-4046, "không cần thay đổi"),
        (-4120, "Algo Order API"),
    ],
)
async def test_binance_error_parsed_and_translated(http, code, fragment):
    respx.post(f"{BASE}/fapi/v1/order").mock(
        return_value=httpx.Response(400, json={"code": code, "msg": "Original English message"})
    )
    with pytest.raises(BinanceAPIError) as exc:
        await make(http).new_order({"symbol": "BTCUSDT"})
    err = exc.value
    assert err.code == code and err.status_code == 400 and err.msg == "Original English message"
    assert fragment in err.user_message
    assert "Original English message" not in err.user_message
    assert err.http_status == 400


def test_unknown_code_falls_back_to_raw_message():
    assert translate_error(-99999, 400, "Weird thing") == "Binance từ chối yêu cầu: Weird thing"


@respx.mock
@pytest.mark.parametrize("status_code,expected", [(429, 429), (418, 429), (503, 502), (400, 400)])
async def test_http_status_mapping_without_json_body(http, status_code, expected):
    respx.get(f"{BASE}/fapi/v2/account").mock(return_value=httpx.Response(status_code, text="<html>nope</html>"))
    with pytest.raises(BinanceAPIError) as exc:
        await make(http).get_account()
    assert exc.value.code is None and exc.value.http_status == expected
    assert exc.value.user_message


@respx.mock
async def test_network_errors(http):
    respx.get(f"{BASE}/fapi/v2/account").mock(side_effect=httpx.ConnectTimeout("slow"))
    with pytest.raises(BinanceNetworkError) as exc:
        await make(http).get_account()
    assert exc.value.timeout is True

    respx.get(f"{BASE}/fapi/v2/account").mock(side_effect=httpx.ConnectError("down"))
    with pytest.raises(BinanceNetworkError) as exc:
        await make(http).get_account()
    assert exc.value.timeout is False and SECRET not in str(exc.value)


async def test_signed_request_requires_credentials(http):
    with pytest.raises(Exception):
        await BinanceFuturesClient(http, BASE).get_account()
