import httpx

from tests.test_futures_api import BASE, acct, algo_ids, binance, q, url  # noqa: F401  (fixtures)

TESTNET = "https://testnet.binancefuture.com"


async def test_market_endpoints_require_auth(client):
    assert (await client.get("/api/market/ticker?symbol=BTCUSDT")).status_code == 401
    assert (await client.get("/api/market/klines?symbol=BTCUSDT")).status_code == 401


async def test_ticker_is_normalized_and_uses_requested_environment(client, auth_headers, binance):
    binance.get(f"{BASE}/fapi/v1/ticker/24hr").mock(
        return_value=httpx.Response(
            200,
            json={
                "symbol": "BTCUSDT", "lastPrice": "65000.5", "openPrice": "64000", "highPrice": "66000",
                "lowPrice": "63000", "priceChangePercent": "1.56", "volume": "10", "quoteVolume": "650000",
            },
        )
    )
    testnet = binance.get(f"{TESTNET}/fapi/v1/ticker/24hr").mock(
        return_value=httpx.Response(
            200,
            json={
                "symbol": "BTCUSDT", "lastPrice": "1", "openPrice": "1", "highPrice": "1", "lowPrice": "1",
                "priceChangePercent": "0", "volume": "0", "quoteVolume": "0",
            },
        )
    )
    resp = await client.get("/api/market/ticker?symbol=btcusdt", headers=auth_headers)
    assert resp.status_code == 200
    assert resp.json()["last_price"] == 65000.5 and resp.json()["high_price"] == 66000
    assert not testnet.called
    assert (await client.get("/api/market/ticker?symbol=BTCUSDT&testnet=true", headers=auth_headers)).json()["last_price"] == 1


async def test_klines_are_mapped_to_candles(client, auth_headers, binance):
    route = binance.get(f"{BASE}/fapi/v1/klines").mock(
        return_value=httpx.Response(200, json=[[1700000000000, "1", "3", "0.5", "2", "10", 0, "0", 0, "0", "0", "0"]])
    )
    resp = await client.get("/api/market/klines?symbol=BTCUSDT&interval=5m&limit=1", headers=auth_headers)
    assert resp.json() == [{"t": 1700000000000, "o": 1.0, "h": 3.0, "l": 0.5, "c": 2.0, "v": 10.0}]
    assert q(route.calls.last.request) == {"symbol": "BTCUSDT", "interval": "5m", "limit": "1"}
    assert "X-MBX-APIKEY" not in route.calls.last.request.headers
    assert (await client.get("/api/market/klines?symbol=BTCUSDT&interval=7m", headers=auth_headers)).status_code == 422


async def test_history_orders_and_trades_sorted_newest_first(client, auth_headers, acct, binance):
    binance.get(f"{BASE}/fapi/v1/allOrders").mock(
        return_value=httpx.Response(200, json=[{"orderId": 1, "time": 100}, {"orderId": 2, "time": 200}])
    )
    trades = binance.get(f"{BASE}/fapi/v1/userTrades").mock(
        return_value=httpx.Response(200, json=[{"id": 1, "time": 5}, {"id": 2, "time": 9}])
    )
    orders = (await client.get(url(acct, "/history/orders?symbol=BTCUSDT"), headers=auth_headers)).json()
    assert [o["orderId"] for o in orders] == [2, 1]
    resp = await client.get(url(acct, "/history/trades?symbol=BTCUSDT&days=3"), headers=auth_headers)
    assert [t["id"] for t in resp.json()] == [2, 1]
    assert "startTime" in q(trades.calls.last.request)
    # symbol is mandatory for Binance allOrders / userTrades
    assert (await client.get(url(acct, "/history/orders"), headers=auth_headers)).status_code == 422
    assert (await client.get(url(acct, "/history/trades?symbol=BTCUSDT&days=30"), headers=auth_headers)).status_code == 422


async def test_symbol_config_returns_leverage_and_margin_type(client, auth_headers, acct, binance):
    binance.get(f"{BASE}/fapi/v2/positionRisk").mock(
        return_value=httpx.Response(200, json=[{"symbol": "BTCUSDT", "leverage": "15", "marginType": "isolated", "positionAmt": "0"}])
    )
    resp = await client.get(url(acct, "/symbol-config?symbol=btcusdt"), headers=auth_headers)
    assert resp.json() == {"symbol": "BTCUSDT", "leverage": 15, "margin_type": "ISOLATED"}


async def test_history_funding_uses_income_endpoint(client, auth_headers, acct, binance):
    route = binance.get(f"{BASE}/fapi/v1/income").mock(
        return_value=httpx.Response(
            200,
            json=[
                {"symbol": "BTCUSDT", "incomeType": "FUNDING_FEE", "income": "-0.5", "time": 1000},
                {"symbol": "ETHUSDT", "incomeType": "FUNDING_FEE", "income": "0.2", "time": 2000},
            ],
        )
    )
    resp = await client.get(url(acct, "/history/funding?days=7"), headers=auth_headers)
    assert [r["symbol"] for r in resp.json()] == ["ETHUSDT", "BTCUSDT"]
    assert q(route.calls.last.request)["incomeType"] == "FUNDING_FEE"
