import hashlib
import hmac
from urllib.parse import parse_qsl, urlsplit

import httpx
import pytest
import respx
from sqlalchemy import select

from app.models import AuditLog, BinanceAccount
from tests.conftest import API_KEY, API_SECRET

MAINNET = "https://fapi.binance.com"
TESTNET = "https://testnet.binancefuture.com"


async def create(client, headers, payload):
    resp = await client.post("/api/accounts", json=payload, headers=headers)
    assert resp.status_code == 201, resp.text
    return resp.json()


async def all_audits(app):
    async with app.state.sessionmaker() as s:
        return (await s.execute(select(AuditLog).order_by(AuditLog.id))).scalars().all()


async def test_create_masks_key_and_never_returns_secret(client, auth_headers, account_payload):
    resp = await client.post("/api/accounts", json=account_payload, headers=auth_headers)
    assert resp.status_code == 201
    body = resp.json()
    assert body["api_key"] == "vmPU...Eh8A"
    assert body["label"] == "Main" and body["is_active"] is True and body["is_testnet"] is False
    assert body["last_verified_at"] is None
    assert "api_secret" not in body
    assert API_SECRET not in resp.text and API_KEY not in resp.text


async def test_secrets_encrypted_at_rest(app, client, auth_headers, account_payload):
    await create(client, auth_headers, account_payload)
    async with app.state.sessionmaker() as s:
        row = (await s.execute(select(BinanceAccount))).scalar_one()
    assert API_KEY not in row.api_key_encrypted and API_SECRET not in row.api_secret_encrypted
    box = app.state.secret_box
    assert box.decrypt(row.api_key_encrypted) == API_KEY
    assert box.decrypt(row.api_secret_encrypted) == API_SECRET


async def test_list_never_leaks_secret(client, auth_headers, account_payload):
    await create(client, auth_headers, account_payload)
    await create(client, auth_headers, {**account_payload, "label": "Testnet", "is_testnet": True})
    resp = await client.get("/api/accounts", headers=auth_headers)
    assert resp.status_code == 200
    items = resp.json()
    assert [i["label"] for i in items] == ["Main", "Testnet"]
    assert API_SECRET not in resp.text and API_KEY not in resp.text
    assert all("api_secret" not in i and "secret" not in "".join(i.keys()) for i in items)


async def test_create_validation(client, auth_headers, account_payload):
    for bad in [{**account_payload, "label": ""}, {**account_payload, "api_secret": "x"}, {"label": "a"}]:
        assert (await client.post("/api/accounts", json=bad, headers=auth_headers)).status_code == 422


async def test_update_label_and_active(app, client, auth_headers, account_payload):
    acc = await create(client, auth_headers, account_payload)
    resp = await client.put(
        f"/api/accounts/{acc['id']}", json={"label": "Renamed", "is_active": False}, headers=auth_headers
    )
    assert resp.status_code == 200
    assert resp.json()["label"] == "Renamed" and resp.json()["is_active"] is False
    assert resp.json()["api_key"] == "vmPU...Eh8A"
    audits = await all_audits(app)
    assert [a.action for a in audits] == ["ACCOUNT_CREATE", "ACCOUNT_UPDATE"]


async def test_update_keys_rotates_and_resets_verification(app, client, auth_headers, account_payload):
    acc = await create(client, auth_headers, account_payload)
    new_key, new_secret = "NEWKEY" + "a" * 30 + "ZZZZ", "NEWSECRET" + "b" * 30
    resp = await client.put(
        f"/api/accounts/{acc['id']}",
        json={"api_key": new_key, "api_secret": new_secret, "is_testnet": True},
        headers=auth_headers,
    )
    assert resp.status_code == 200
    body = resp.json()
    assert body["api_key"] == "NEWK...ZZZZ" and body["is_testnet"] is True and body["last_verified_at"] is None
    assert new_secret not in resp.text and new_key not in resp.text

    async with app.state.sessionmaker() as s:
        row = (await s.execute(select(BinanceAccount))).scalar_one()
    assert app.state.secret_box.decrypt(row.api_secret_encrypted) == new_secret

    audit_dump = repr([(a.payload_json, a.error_message) for a in await all_audits(app)])
    for secret in (API_SECRET, new_secret, API_KEY, new_key):
        assert secret not in audit_dump


async def test_update_requires_key_and_secret_together(client, auth_headers, account_payload):
    acc = await create(client, auth_headers, account_payload)
    for bad in [{"api_key": "x" * 20}, {"api_secret": "x" * 20}, {"is_testnet": True}]:
        resp = await client.put(f"/api/accounts/{acc['id']}", json=bad, headers=auth_headers)
        assert resp.status_code == 422


async def test_delete_account_and_audit_kept(app, client, auth_headers, account_payload):
    acc = await create(client, auth_headers, account_payload)
    assert (await client.delete(f"/api/accounts/{acc['id']}", headers=auth_headers)).status_code == 204
    assert (await client.get("/api/accounts", headers=auth_headers)).json() == []
    assert (await client.delete(f"/api/accounts/{acc['id']}", headers=auth_headers)).status_code == 404
    audits = await all_audits(app)
    assert [a.action for a in audits] == ["ACCOUNT_CREATE", "ACCOUNT_DELETE"]
    assert all(str(a.account_id) == acc["id"] for a in audits)
    assert audits[0].payload_json["api_key"] == "vmPU...Eh8A"


async def test_missing_account_returns_404(client, auth_headers):
    missing = "00000000-0000-0000-0000-000000000000"
    assert (await client.put(f"/api/accounts/{missing}", json={"label": "x"}, headers=auth_headers)).status_code == 404
    assert (await client.post(f"/api/accounts/{missing}/test", headers=auth_headers)).status_code == 404
    assert (await client.get("/api/accounts/not-a-uuid", headers=auth_headers)).status_code in (404, 405)


@respx.mock
async def test_connection_success_signs_request_and_updates_verified(client, auth_headers, account_payload):
    acc = await create(client, auth_headers, account_payload)
    route = respx.get(f"{MAINNET}/fapi/v2/account").mock(
        return_value=httpx.Response(200, json={"canTrade": True, "totalWalletBalance": "100"})
    )
    resp = await client.post(f"/api/accounts/{acc['id']}/test", headers=auth_headers)
    assert resp.status_code == 200
    body = resp.json()
    assert body["ok"] is True and body["can_trade"] is True and body["last_verified_at"]

    request = route.calls.last.request
    assert request.headers["X-MBX-APIKEY"] == API_KEY
    url = urlsplit(str(request.url))
    params = dict(parse_qsl(url.query))
    signature = params.pop("signature")
    unsigned = url.query.rsplit("&signature=", 1)[0]
    assert signature == hmac.new(API_SECRET.encode(), unsigned.encode(), hashlib.sha256).hexdigest()
    assert "timestamp" in params and "recvWindow" in params
    assert API_SECRET not in str(request.url)

    listed = (await client.get("/api/accounts", headers=auth_headers)).json()[0]
    assert listed["last_verified_at"] is not None


@respx.mock
async def test_connection_uses_testnet_url(client, auth_headers, account_payload):
    acc = await create(client, auth_headers, {**account_payload, "is_testnet": True})
    route = respx.get(f"{TESTNET}/fapi/v2/account").mock(return_value=httpx.Response(200, json={"canTrade": True}))
    resp = await client.post(f"/api/accounts/{acc['id']}/test", headers=auth_headers)
    assert resp.json()["ok"] is True and route.called


@respx.mock
async def test_connection_can_trade_false(client, auth_headers, account_payload):
    acc = await create(client, auth_headers, account_payload)
    respx.get(f"{MAINNET}/fapi/v2/account").mock(return_value=httpx.Response(200, json={"canTrade": False}))
    body = (await client.post(f"/api/accounts/{acc['id']}/test", headers=auth_headers)).json()
    assert body["ok"] is False and body["can_trade"] is False and "canTrade" in body["message"]


@respx.mock
async def test_connection_binance_error_is_reported_and_not_verified(app, client, auth_headers, account_payload):
    acc = await create(client, auth_headers, account_payload)
    respx.get(f"{MAINNET}/fapi/v2/account").mock(
        return_value=httpx.Response(401, json={"code": -2015, "msg": "Invalid API-key, IP, or permissions for action."})
    )
    resp = await client.post(f"/api/accounts/{acc['id']}/test", headers=auth_headers)
    assert resp.status_code == 200
    body = resp.json()
    assert body["ok"] is False and body["binance_code"] == -2015 and "whitelisted" in body["message"]
    assert (await client.get("/api/accounts", headers=auth_headers)).json()[0]["last_verified_at"] is None
    audits = await all_audits(app)
    assert audits[-1].action == "ACCOUNT_TEST" and audits[-1].status == "failed"


@respx.mock
@pytest.mark.parametrize("exc", [httpx.ConnectTimeout("t"), httpx.ConnectError("c")])
async def test_connection_network_errors(client, auth_headers, account_payload, exc):
    acc = await create(client, auth_headers, account_payload)
    respx.get(f"{MAINNET}/fapi/v2/account").mock(side_effect=exc)
    body = (await client.post(f"/api/accounts/{acc['id']}/test", headers=auth_headers)).json()
    assert body["ok"] is False and body["message"]
    assert API_SECRET not in str(body)
