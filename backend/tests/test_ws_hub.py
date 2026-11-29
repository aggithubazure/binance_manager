import asyncio
import json
import uuid
from contextlib import asynccontextmanager
from types import SimpleNamespace

import httpx
import pytest
import respx

from app.binance.client import BinanceFuturesClient
from app.ws.client import CLOSE_FORBIDDEN, HubClient
from app.ws.hub import CLOSE_BINANCE_AUTH, Hub
from tests.test_futures_api import algo_open, err, open_order, position
from tests.test_ws_unit import ACCOUNT_UPDATE, MARK_FRAME, ORDER_TRADE_UPDATE
from tests.conftest import make_settings

BASE = "https://fapi.binance.com"
TESTNET = "https://testnet.binancefuture.com"
_CLOSE = object()


class FakeConn:
    """A fake Binance websocket: the test pushes frames, the stream consumes them."""

    def __init__(self, url: str):
        self.url = url
        self.queue: asyncio.Queue = asyncio.Queue()
        self.closed = False

    def send(self, payload) -> None:
        self.queue.put_nowait(json.dumps(payload))

    def drop(self) -> None:
        self.queue.put_nowait(ConnectionError("dropped"))

    async def __aenter__(self):
        return self

    async def __aexit__(self, *exc):
        self.closed = True

    def __aiter__(self):
        return self

    async def __anext__(self):
        item = await self.queue.get()
        if isinstance(item, Exception):
            raise item
        return item


class _RefusedConn:
    async def __aenter__(self):
        raise OSError("connection refused")

    async def __aexit__(self, *exc):
        return False


class FakeBinanceWS:
    def __init__(self):
        self.conns: list[FakeConn] = []
        self.attempts: list[str] = []
        self.refuse = 0

    def __call__(self, url: str):
        self.attempts.append(url)
        if self.refuse > 0:
            self.refuse -= 1
            return _RefusedConn()
        conn = FakeConn(url)
        self.conns.append(conn)
        return conn

    def market(self, testnet=False) -> list[FakeConn]:
        host = "stream.binancefuture.com" if testnet else "fstream.binance.com/market"
        return [c for c in self.conns if c.url == f"wss://{host}/ws/!markPrice@arr@1s"]

    def user(self, key: str | None = None) -> list[FakeConn]:
        return [
            c
            for c in self.conns
            if "/ws/!markPrice" not in c.url and (key is None or c.url.endswith(key) or f"listenKey={key}&" in c.url)
        ]


async def until(predicate, timeout=3.0):
    loop = asyncio.get_running_loop()
    end = loop.time() + timeout
    while loop.time() < end:
        if predicate():
            return
        await asyncio.sleep(0.005)
    raise AssertionError("condition not met in time")


async def drain(client: HubClient) -> list[dict]:
    out = []
    while True:
        try:
            msg = await asyncio.wait_for(client.get(60), 0.02)
        except asyncio.TimeoutError:
            return out
        if msg is None:
            return out
        out.append(msg)


def types(messages):
    return [m["type"] for m in messages]


def account(testnet=False):
    return SimpleNamespace(id=uuid.uuid4(), is_testnet=testnet)


class Env:
    def __init__(self, hub, fake, router, listen_key_route):
        self.hub, self.fake, self.router, self.listen = hub, fake, router, listen_key_route

    def calls(self, method: str) -> int:
        return sum(1 for c in self.router.calls if c.request.method == method and "listenKey" in str(c.request.url))


@asynccontextmanager
async def make_env(tmp_path, *, hub_kwargs=None, **overrides):
    settings = make_settings(
        str(tmp_path / "h.db"), ws_backoff_base=0.01, ws_backoff_max=0.02, **overrides
    )
    fake = FakeBinanceWS()
    async with httpx.AsyncClient() as http:
        with respx.mock(assert_all_called=False) as router:
            keys = iter(f"LK{i}" for i in range(1, 100))
            listen = router.post(url__regex=r".*/fapi/v1/listenKey").mock(
                side_effect=lambda req: httpx.Response(200, json={"listenKey": next(keys)})
            )
            router.put(url__regex=r".*/fapi/v1/listenKey").mock(return_value=httpx.Response(200, json={}))
            router.delete(url__regex=r".*/fapi/v1/listenKey").mock(return_value=httpx.Response(200, json={}))
            router.get(url__regex=r".*/fapi/v2/account").mock(
                return_value=httpx.Response(
                    200,
                    json={
                        "totalWalletBalance": "1000", "totalMarginBalance": "1010", "availableBalance": "900",
                        "totalUnrealizedProfit": "10", "totalMaintMargin": "20", "totalInitialMargin": "100",
                        "canTrade": True,
                    },
                )
            )
            router.get(url__regex=r".*/fapi/v2/positionRisk").mock(
                return_value=httpx.Response(200, json=[position(), position("ETHUSDT", amt="0")])
            )
            router.get(url__regex=r".*/fapi/v1/openOrders").mock(
                return_value=httpx.Response(200, json=[open_order(11, "LIMIT", close=False)])
            )
            router.get(url__regex=r".*/fapi/v1/openAlgoOrders").mock(
                return_value=httpx.Response(
                    200, json=[algo_open(21, "STOP_MARKET"), algo_open(22, "TAKE_PROFIT_MARKET", trigger="80000")]
                )
            )

            def factory(acct):
                base = TESTNET if acct.is_testnet else BASE
                return BinanceFuturesClient(http, base, "KEY", "SECRET")

            hub = Hub(settings, factory, connector=fake, stable_seconds=0.0, **(hub_kwargs or {}))
            try:
                yield Env(hub, fake, router, listen)
            finally:
                await hub.shutdown()


async def test_fanout_shares_one_market_and_one_user_stream(tmp_path):
    async with make_env(tmp_path) as env:
        acct = account()
        a, b = HubClient(str(acct.id), False), HubClient(str(acct.id), False)
        await env.hub.attach(a, acct)
        await env.hub.attach(b, acct)
        await until(lambda: env.fake.market() and env.fake.user())

        assert len(env.fake.market()) == 1 and len(env.fake.user()) == 1
        assert env.calls("POST") == 1
        assert env.fake.user()[0].url == (
            "wss://fstream.binance.com/private/ws?listenKey=LK1"
            "&events=ORDER_TRADE_UPDATE/ACCOUNT_UPDATE/ACCOUNT_CONFIG_UPDATE/MARGIN_CALL/ALGO_UPDATE"
        )
        assert env.hub.market_stream_count == 1 and env.hub.user_stream_count == 1

        env.fake.market()[0].send(MARK_FRAME)
        env.fake.user()[0].send(ACCOUNT_UPDATE)
        env.fake.user()[0].send(ORDER_TRADE_UPDATE)
        env.fake.user()[0].send({"e": "TRADE_LITE", "s": "BTCUSDT"})  # not forwarded
        await asyncio.sleep(0.1)
        for client in (a, b):
            msgs = await drain(client)
            assert types(msgs)[0] == "snapshot"
            assert "mark_price" in types(msgs)
            assert types(msgs).count("account_update") == 1 and types(msgs).count("order_update") == 1
            assert {"stream": "market", "state": "connected"}.items() <= next(
                m for m in msgs if m["type"] == "status" and m["stream"] == "market"
            ).items()


async def test_snapshot_contains_balance_positions_and_orders(tmp_path):
    async with make_env(tmp_path) as env:
        acct = account()
        c = HubClient(str(acct.id), False)
        await env.hub.attach(c, acct)
        snap = (await drain(c))[0]
        assert snap["type"] == "snapshot" and snap["reason"] == "connect" and snap["account_id"] == str(acct.id)
        assert snap["balance"]["wallet_balance"] == 1000 and snap["balance"]["can_trade"] is True
        assert [p["symbol"] for p in snap["positions"]] == ["BTCUSDT"]
        assert snap["positions"][0]["stop_loss"]["order_id"] == 21
        assert snap["positions"][0]["take_profit"]["order_id"] == 22
        assert [o["order_id"] for o in snap["open_orders"]] == [11, 21, 22]
        assert [o.get("is_algo") for o in snap["open_orders"]] == [None, True, True]
        assert snap["open_orders"][1]["algo_id"] == 21 and snap["open_orders"][1]["stop_price"] == 70000
        assert "SECRET" not in json.dumps(snap) and "KEY" not in json.dumps(snap).replace("KEY_", "")


async def test_snapshot_failure_is_reported_as_error_message(tmp_path):
    async with make_env(tmp_path) as env:
        env.router.get(url__regex=r".*/fapi/v2/account").mock(return_value=err(-2015, "Invalid API-key", 401))
        acct = account()
        c = HubClient(str(acct.id), False)
        await env.hub.attach(c, acct)
        msgs = await drain(c)
        error = next(m for m in msgs if m["type"] == "error")
        assert error["code"] == -2015 and error["message"]
        assert "snapshot" not in types(msgs)


async def test_streams_refcounted_listen_key_deleted_after_last_client(tmp_path):
    async with make_env(tmp_path) as env:
        acct = account()
        a, b = HubClient(str(acct.id), False), HubClient(str(acct.id), False)
        await env.hub.attach(a, acct)
        await env.hub.attach(b, acct)
        await until(lambda: env.fake.user() and env.fake.market())

        await env.hub.detach(a)
        assert env.calls("DELETE") == 0 and not env.fake.user()[0].closed
        await env.hub.detach(b)
        assert env.calls("DELETE") == 1
        assert env.hub.user_stream_count == 0 and env.hub.market_stream_count == 0
        assert env.fake.user()[0].closed and env.fake.market()[0].closed


async def test_market_stream_shared_across_accounts_but_not_environments(tmp_path):
    async with make_env(tmp_path) as env:
        a1, a2, t1 = account(), account(), account(testnet=True)
        clients = [HubClient(str(x.id), x.is_testnet) for x in (a1, a2, t1)]
        for c, acct in zip(clients, (a1, a2, t1)):
            await env.hub.attach(c, acct)
        await until(lambda: len(env.fake.user()) == 3 and env.fake.market() and env.fake.market(True))
        assert len(env.fake.market()) == 1 and len(env.fake.market(True)) == 1
        assert env.hub.market_stream_count == 2 and env.hub.user_stream_count == 3
        assert any(c.url.startswith("wss://stream.binancefuture.com/ws/LK") for c in env.fake.user())

        env.fake.market()[0].send(MARK_FRAME)
        await asyncio.sleep(0.05)
        assert "mark_price" in types(await drain(clients[0])) and "mark_price" in types(await drain(clients[1]))
        assert "mark_price" not in types(await drain(clients[2]))  # testnet client is on its own stream

        await env.hub.detach(clients[2])
        assert env.hub.market_stream_count == 1 and env.hub.user_stream_count == 2


async def test_keepalive_puts_listen_key_periodically(tmp_path):
    async with make_env(tmp_path, listen_key_keepalive_seconds=0.03) as env:
        acct = account()
        await env.hub.attach(HubClient(str(acct.id), False), acct)
        await until(lambda: env.calls("PUT") >= 3)
        assert env.calls("POST") == 1  # same key kept alive, not recreated


async def test_keepalive_failure_listen_key_gone_forces_new_key(tmp_path):
    async with make_env(tmp_path, listen_key_keepalive_seconds=0.03) as env:
        env.router.put(url__regex=r".*/fapi/v1/listenKey").mock(return_value=err(-1125, "This listenKey does not exist."))
        acct = account()
        c = HubClient(str(acct.id), False)
        await env.hub.attach(c, acct)
        await until(lambda: env.calls("POST") >= 2)
        await until(lambda: any(m.get("reason") == "resync" for m in _peek(c)))


def _peek(client: HubClient) -> list[dict]:
    msgs = list(client._events)
    if client._snapshot:
        msgs.append(client._snapshot)
    return msgs


async def test_listen_key_expired_event_recreates_key_and_resyncs(tmp_path):
    async with make_env(tmp_path) as env:
        acct = account()
        c = HubClient(str(acct.id), False)
        await env.hub.attach(c, acct)
        await until(lambda: env.fake.user())
        await drain(c)
        env.fake.user()[0].send({"e": "listenKeyExpired", "E": 1})
        await until(lambda: len(env.fake.user()) == 2)
        assert env.calls("POST") == 2 and env.fake.user()[1].url.startswith("wss://fstream.binance.com/private/ws?listenKey=LK2&")
        await until(lambda: any(m["type"] == "snapshot" and m["reason"] == "resync" for m in _peek(c)))
        assert env.fake.user()[0].closed


async def test_user_stream_reconnects_with_backoff_then_resyncs(tmp_path):
    async with make_env(tmp_path) as env:
        acct = account()
        c = HubClient(str(acct.id), False)
        await env.hub.attach(c, acct)
        await until(lambda: env.fake.user())
        await drain(c)

        env.fake.refuse = 2  # the next two reconnect attempts fail
        env.fake.user()[0].drop()
        await until(lambda: len(env.fake.user()) == 2)
        msgs = await drain(c)
        states = [m["state"] for m in msgs if m["type"] == "status" and m["stream"] == "user"]
        assert states[0] == "reconnecting" and states[-1] == "connected"
        assert [m["reason"] for m in msgs if m["type"] == "snapshot"] == ["resync"]
        assert len(env.fake.attempts) >= 1 + 1 + 2 + 1  # market, user, 2 refused, user ok


async def test_market_stream_reconnects_without_new_listen_key(tmp_path):
    async with make_env(tmp_path) as env:
        acct = account()
        c = HubClient(str(acct.id), False)
        await env.hub.attach(c, acct)
        await until(lambda: env.fake.market())
        env.fake.market()[0].drop()
        await until(lambda: len(env.fake.market()) == 2)
        env.fake.market()[1].send(MARK_FRAME)
        await until(lambda: any(m["type"] == "mark_price" for m in _peek_marks(c)))
        assert env.calls("POST") == 1


def _peek_marks(client: HubClient) -> list[dict]:
    return [{"type": "mark_price"}] if client._marks else []


async def test_fatal_auth_error_reports_and_closes_clients(tmp_path):
    async with make_env(tmp_path) as env:
        env.listen.side_effect = None
        env.listen.mock(return_value=err(-2015, "Invalid API-key, IP, or permissions for action", 401))
        acct = account()
        c = HubClient(str(acct.id), False)
        await env.hub.attach(c, acct)
        await until(lambda: c.closed)
        assert c.close_code == CLOSE_BINANCE_AUTH
        msgs = await drain(c)
        assert any(m["type"] == "error" and m["code"] == -2015 for m in msgs)
        assert env.calls("POST") == 1  # gave up instead of hammering Binance


async def test_slow_client_does_not_block_fast_client(tmp_path):
    async with make_env(tmp_path) as env:
        acct = account()
        slow = HubClient(str(acct.id), False, queue_size=2)
        fast = HubClient(str(acct.id), False, queue_size=1000)
        await env.hub.attach(slow, acct)
        await env.hub.attach(fast, acct)
        await until(lambda: env.fake.user())
        for _ in range(20):
            env.fake.user()[0].send(ORDER_TRADE_UPDATE)
        await until(lambda: slow.closed)
        assert slow.close_code == 1013
        await until(lambda: types(_peek(fast)).count("order_update") == 20)
        assert not fast.closed


async def test_disconnect_account_closes_clients_and_stops_stream(tmp_path):
    async with make_env(tmp_path) as env:
        acct = account()
        c = HubClient(str(acct.id), False)
        await env.hub.attach(c, acct)
        await until(lambda: env.fake.user())
        await env.hub.disconnect_account(str(acct.id), CLOSE_FORBIDDEN, "account_inactive")
        assert c.closed and c.close_code == CLOSE_FORBIDDEN
        assert env.hub.user_stream_count == 0 and env.hub.market_stream_count == 0
        assert env.calls("DELETE") == 1
        await env.hub.detach(c)  # idempotent after disconnect


async def test_shutdown_cleans_everything_up(tmp_path):
    async with make_env(tmp_path) as env:
        acct = account()
        c = HubClient(str(acct.id), False)
        await env.hub.attach(c, acct)
        await until(lambda: env.fake.user() and env.fake.market())
        await env.hub.shutdown()
        assert c.closed and c.close_code == 1001
        assert all(conn.closed for conn in env.fake.conns)
        assert env.calls("DELETE") == 1
        late = HubClient(str(acct.id), False)
        await env.hub.attach(late, acct)
        assert late.closed
        leftovers = [t for t in asyncio.all_tasks() if t.get_name().startswith("ws-stream")]
        assert leftovers == []


async def test_resync_is_throttled_per_client(tmp_path):
    async with make_env(tmp_path) as env:
        acct = account()
        c = HubClient(str(acct.id), False)
        await env.hub.attach(c, acct)
        await drain(c)
        await env.hub.resync_client(c)
        await env.hub.resync_client(c)
        msgs = await drain(c)
        assert types(msgs).count("snapshot") == 1 and types(msgs).count("error") == 1


async def test_real_websocket_client_against_local_fake_binance_server():
    """Exercises the default (websockets library) connector, incl. reconnect after the server drops us."""
    import websockets
    from app.ws.streams import Backoff, MarketStream

    connections: list = []

    async def handler(ws):
        connections.append(ws)
        await ws.send(json.dumps(MARK_FRAME))
        if len(connections) == 1:
            await ws.close()  # force a reconnect
        else:
            await ws.wait_closed()

    received: list = []
    states: list = []
    async with websockets.serve(handler, "127.0.0.1", 0) as server:
        port = server.sockets[0].getsockname()[1]
        stream = MarketStream(
            f"ws://127.0.0.1:{port}",
            received.append,
            backoff=Backoff(0.01, 0.02),
            on_state=states.append,
            stable_seconds=0.0,
        )
        stream.start()
        try:
            await until(lambda: len(received) >= 2 and len(connections) >= 2)
        finally:
            await stream.stop()
    assert received[0][0]["symbol"] == "BTCUSDT"
    assert states[:3] == ["connected", "reconnecting", "connected"]
    assert stream.state == "disconnected"

