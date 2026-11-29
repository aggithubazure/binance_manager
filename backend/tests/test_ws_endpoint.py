import asyncio
import time

import httpx
import pytest
import respx
from starlette.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from app.db import Base, make_engine
from app.main import create_app
from app.security import create_token
from app.ws.hub import Hub
from tests.conftest import ADMIN_PASSWORD, ADMIN_USERNAME, API_KEY, API_SECRET, make_settings
from tests.test_futures_api import open_order, position
from tests.test_ws_hub import FakeBinanceWS
from tests.test_ws_unit import MARK_FRAME

ACCOUNT_BODY = {"label": "Main", "api_key": API_KEY, "api_secret": API_SECRET, "is_testnet": False}


class Rig:
    def __init__(self, tc: TestClient, fake: FakeBinanceWS, settings):
        self.tc, self.fake, self.settings = tc, fake, settings
        resp = tc.post("/api/auth/login", json={"username": ADMIN_USERNAME, "password": ADMIN_PASSWORD})
        self.token = resp.json()["access_token"]
        self.refresh = resp.json()["refresh_token"]
        self.headers = {"Authorization": f"Bearer {self.token}"}

    def add_account(self) -> str:
        resp = self.tc.post("/api/accounts", json=ACCOUNT_BODY, headers=self.headers)
        assert resp.status_code == 201
        return resp.json()["id"]

    def connect(self, account_id: str, token: str | None = None, **kwargs):
        return self.tc.websocket_connect(f"/ws/futures/{account_id}?token={token or self.token}", **kwargs)


def make_rig(tmp_path, **overrides):
    settings = make_settings(str(tmp_path / "ws.db"), ws_heartbeat_seconds=30, **overrides)

    async def create_tables():
        engine = make_engine(settings.database_url)
        async with engine.begin() as conn:
            await conn.run_sync(Base.metadata.create_all)
        await engine.dispose()

    asyncio.run(create_tables())
    app = create_app(settings)
    fake = FakeBinanceWS()
    app.state.hub = Hub(
        settings,
        lambda acct: __import__("app.deps", fromlist=["x"]).build_binance_client(app.state, acct),
        connector=fake,
        stable_seconds=0.0,
    )
    return app, fake, settings


@pytest.fixture
def rig(tmp_path):
    app, fake, settings = make_rig(tmp_path)
    with respx.mock(assert_all_called=False) as router:
        router.post(url__regex=r".*/fapi/v1/listenKey").mock(return_value=httpx.Response(200, json={"listenKey": "LK1"}))
        router.put(url__regex=r".*/fapi/v1/listenKey").mock(return_value=httpx.Response(200, json={}))
        router.delete(url__regex=r".*/fapi/v1/listenKey").mock(return_value=httpx.Response(200, json={}))
        router.get(url__regex=r".*/fapi/v2/account").mock(
            return_value=httpx.Response(
                200,
                json={"totalWalletBalance": "1000", "totalMarginBalance": "1000", "availableBalance": "900",
                      "totalUnrealizedProfit": "0", "totalMaintMargin": "10", "totalInitialMargin": "50", "canTrade": True},
            )
        )
        router.get(url__regex=r".*/fapi/v2/positionRisk").mock(return_value=httpx.Response(200, json=[position()]))
        router.get(url__regex=r".*/fapi/v1/openOrders").mock(
            return_value=httpx.Response(200, json=[open_order(11, "STOP_MARKET")])
        )
        router.get(url__regex=r".*/fapi/v1/openAlgoOrders").mock(return_value=httpx.Response(200, json=[]))
        with TestClient(app) as tc:
            yield Rig(tc, fake, settings)


def recv_until(ws, kind: str, limit: int = 20) -> dict:
    for _ in range(limit):
        msg = ws.receive_json()
        if msg["type"] == kind:
            return msg
    raise AssertionError(f"no {kind} message received")


def expect_close(rig: Rig, account_id: str, code: int, token: str | None = None, path: str | None = None):
    url = path or f"/ws/futures/{account_id}?token={token or rig.token}"
    with pytest.raises(WebSocketDisconnect) as exc:
        with rig.tc.websocket_connect(url) as ws:
            ws.receive_json()
    assert exc.value.code == code


def test_connect_sends_snapshot_first_then_serves_ops(rig):
    account_id = rig.add_account()
    with rig.connect(account_id) as ws:
        snap = ws.receive_json()
        assert snap["type"] == "snapshot" and snap["reason"] == "connect" and snap["account_id"] == account_id
        assert snap["balance"]["available_balance"] == 900
        assert snap["positions"][0]["symbol"] == "BTCUSDT" and snap["open_orders"][0]["order_id"] == 11

        ws.send_json({"op": "ping"})
        assert recv_until(ws, "pong")["ts"] > 0
        ws.send_json({"op": "set_symbols", "symbols": ["btcusdt"]})
        assert recv_until(ws, "symbols")["symbols"] == ["BTCUSDT"]
        ws.send_json({"op": "set_symbols", "symbols": "BTCUSDT"})
        assert recv_until(ws, "error")["message"]
        ws.send_json({"op": "nonsense"})
        assert recv_until(ws, "error")["message"]
        ws.send_text("not json")
        assert recv_until(ws, "error")["message"]
        ws.send_json({"op": "resync"})
        assert recv_until(ws, "snapshot")["reason"] == "resync"


def test_pushes_mark_prices_filtered_by_symbols_and_account_events(rig):
    account_id = rig.add_account()
    with rig.connect(account_id) as ws:
        recv_until(ws, "snapshot")
        ws.send_json({"op": "set_symbols", "symbols": ["ETHUSDT"]})
        recv_until(ws, "symbols")
        deadline = time.time() + 3
        while not (rig.fake.market() and rig.fake.user()) and time.time() < deadline:
            time.sleep(0.01)
        # frames are queued from the test thread; asyncio.Queue.put_nowait is not thread-safe, so go via the loop
        loop_call = rig.tc.portal.call
        market, user = rig.fake.market()[0], rig.fake.user()[0]

        async def push():
            market.send(MARK_FRAME)
            user.send({"e": "ACCOUNT_UPDATE", "E": 1, "a": {"m": "DEPOSIT", "B": [], "P": []}})

        loop_call(push)
        assert recv_until(ws, "account_update")["reason"] == "DEPOSIT"
        marks = recv_until(ws, "mark_price")
        assert [m["symbol"] for m in marks["data"]] == ["ETHUSDT"]


def test_subprotocol_authentication(rig):
    account_id = rig.add_account()
    with rig.tc.websocket_connect(f"/ws/futures/{account_id}", subprotocols=["bearer", rig.token]) as ws:
        assert ws.accepted_subprotocol == "bearer"
        assert ws.receive_json()["type"] == "snapshot"


def test_heartbeat_ping_when_idle(tmp_path):
    app, fake, settings = make_rig(tmp_path)
    app.state.settings.ws_heartbeat_seconds = 0.05
    with respx.mock(assert_all_called=False) as router:
        router.post(url__regex=r".*/fapi/v1/listenKey").mock(return_value=httpx.Response(200, json={"listenKey": "LK1"}))
        router.delete(url__regex=r".*/fapi/v1/listenKey").mock(return_value=httpx.Response(200, json={}))
        router.get(url__regex=r".*/fapi/v2/account").mock(return_value=httpx.Response(200, json={}))
        router.get(url__regex=r".*/fapi/v2/positionRisk").mock(return_value=httpx.Response(200, json=[]))
        router.get(url__regex=r".*/fapi/v1/openOrders").mock(return_value=httpx.Response(200, json=[]))
        router.get(url__regex=r".*/fapi/v1/openAlgoOrders").mock(return_value=httpx.Response(200, json=[]))
        with TestClient(app) as tc:
            rig = Rig(tc, fake, settings)
            with rig.connect(rig.add_account()) as ws:
                assert recv_until(ws, "ping")["ts"] > 0


def test_rejects_missing_invalid_and_wrong_type_tokens(rig):
    account_id = rig.add_account()
    expect_close(rig, account_id, 4401, path=f"/ws/futures/{account_id}")
    expect_close(rig, account_id, 4401, token="garbage")
    expect_close(rig, account_id, 4401, token=rig.refresh)  # refresh token must not open a stream


def test_rejects_unknown_malformed_and_inactive_accounts(rig):
    account_id = rig.add_account()
    expect_close(rig, "00000000-0000-0000-0000-000000000000", 4404)
    expect_close(rig, "k1", 4404)
    resp = rig.tc.put(f"/api/accounts/{account_id}", json={"is_active": False}, headers=rig.headers)
    assert resp.status_code == 200
    expect_close(rig, account_id, 4403)
    assert rig.fake.attempts == []  # nothing was opened towards Binance


def test_deactivating_or_deleting_account_drops_live_sockets(rig):
    account_id = rig.add_account()
    with rig.connect(account_id) as ws:
        recv_until(ws, "snapshot")
        rig.tc.put(f"/api/accounts/{account_id}", json={"is_active": False}, headers=rig.headers)
        with pytest.raises(WebSocketDisconnect) as exc:
            while True:
                ws.receive_json()
        assert exc.value.code == 4403
    other = rig.add_account()
    with rig.connect(other) as ws:
        recv_until(ws, "snapshot")
        assert rig.tc.delete(f"/api/accounts/{other}", headers=rig.headers).status_code == 204
        with pytest.raises(WebSocketDisconnect) as exc:
            while True:
                ws.receive_json()
        assert exc.value.code == 4404
    assert rig.tc.app.state.hub.user_stream_count == 0


def test_disconnect_deletes_listen_key_and_stops_streams(rig):
    account_id = rig.add_account()
    hub = rig.tc.app.state.hub
    with rig.connect(account_id) as ws:
        recv_until(ws, "snapshot")
        assert hub.client_count(account_id) == 1
    deadline = time.time() + 3
    while hub.user_stream_count and time.time() < deadline:
        time.sleep(0.01)
    assert hub.user_stream_count == 0 and hub.market_stream_count == 0


def test_expired_token_closes_socket_unless_refreshed(tmp_path):
    app, fake, settings = make_rig(tmp_path)
    short = settings.model_copy(update={"access_token_expire_minutes": 0.04})  # ~2.4 s
    with respx.mock(assert_all_called=False) as router:
        router.post(url__regex=r".*/fapi/v1/listenKey").mock(return_value=httpx.Response(200, json={"listenKey": "LK1"}))
        router.delete(url__regex=r".*/fapi/v1/listenKey").mock(return_value=httpx.Response(200, json={}))
        router.get(url__regex=r".*/fapi/v2/account").mock(return_value=httpx.Response(200, json={}))
        router.get(url__regex=r".*/fapi/v2/positionRisk").mock(return_value=httpx.Response(200, json=[]))
        router.get(url__regex=r".*/fapi/v1/openOrders").mock(return_value=httpx.Response(200, json=[]))
        router.get(url__regex=r".*/fapi/v1/openAlgoOrders").mock(return_value=httpx.Response(200, json=[]))
        with TestClient(app) as tc:
            rig = Rig(tc, fake, settings)
            account_id = rig.add_account()
            user_id = int(__import__("jwt").decode(rig.token, options={"verify_signature": False})["sub"])
            short_token = create_token(short, user_id, "access")[0]  # fresh: the first one expires below

            with rig.connect(account_id, short_token) as ws:  # expires -> closed with 4401
                recv_until(ws, "snapshot")
                with pytest.raises(WebSocketDisconnect) as exc:
                    while True:
                        ws.receive_json()
                assert exc.value.code == 4401

            short_token = create_token(short, user_id, "access")[0]
            with rig.connect(account_id, short_token) as ws:  # refreshed in time -> stays open
                recv_until(ws, "snapshot")
                ws.send_json({"op": "auth", "token": "garbage"})
                assert recv_until(ws, "error")["code"] == 4401
                ws.send_json({"op": "auth", "token": rig.token})
                assert recv_until(ws, "auth_ok")["expires_at"] > time.time() + 60
                time.sleep(3)
                ws.send_json({"op": "ping"})
                assert recv_until(ws, "pong")


def test_app_shutdown_closes_hub(tmp_path):
    app, fake, settings = make_rig(tmp_path)
    with TestClient(app):
        pass
    assert app.state.hub._closed
