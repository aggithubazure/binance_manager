import jwt

from app.config import Settings
from app.security import create_token
from tests.conftest import ADMIN_PASSWORD, ADMIN_USERNAME


async def login(client, username=ADMIN_USERNAME, password=ADMIN_PASSWORD):
    return await client.post("/api/auth/login", json={"username": username, "password": password})


async def test_login_success_and_me(client):
    resp = await login(client)
    assert resp.status_code == 200
    body = resp.json()
    assert body["token_type"] == "bearer" and body["access_token"] and body["refresh_token"]

    me = await client.get("/api/auth/me", headers={"Authorization": f"Bearer {body['access_token']}"})
    assert me.status_code == 200
    assert me.json()["username"] == ADMIN_USERNAME and me.json()["role"] == "admin"
    assert "password" not in me.text


async def test_login_rejects_bad_credentials(client):
    assert (await login(client, password="wrong-password")).status_code == 401
    assert (await login(client, username="nobody")).status_code == 401


async def test_admin_seed_is_idempotent_and_keeps_password(app, client):
    from app.main import seed_admin

    await seed_admin(app)
    assert (await login(client)).status_code == 200


async def test_protected_endpoints_require_token(client):
    for method, path in [
        ("GET", "/api/auth/me"),
        ("GET", "/api/accounts"),
        ("POST", "/api/accounts"),
        ("PUT", "/api/accounts/00000000-0000-0000-0000-000000000000"),
        ("DELETE", "/api/accounts/00000000-0000-0000-0000-000000000000"),
        ("POST", "/api/accounts/00000000-0000-0000-0000-000000000000/test"),
    ]:
        resp = await client.request(method, path, json={})
        assert resp.status_code == 401, (method, path)
    assert (await client.get("/api/health")).status_code == 200


async def test_invalid_and_wrong_type_tokens_rejected(client, settings: Settings):
    bad = await client.get("/api/accounts", headers={"Authorization": "Bearer garbage"})
    assert bad.status_code == 401

    refresh, _, _ = create_token(settings, 1, "refresh")
    as_access = await client.get("/api/accounts", headers={"Authorization": f"Bearer {refresh}"})
    assert as_access.status_code == 401

    forged = jwt.encode({"sub": "1", "type": "access", "jti": "x", "exp": 9999999999}, "other" * 10, algorithm="HS256")
    assert (await client.get("/api/accounts", headers={"Authorization": f"Bearer {forged}"})).status_code == 401


async def test_expired_access_token_rejected(client, settings: Settings):
    expired = settings.model_copy(update={"access_token_expire_minutes": -1})
    token, _, _ = create_token(expired, 1, "access")
    resp = await client.get("/api/accounts", headers={"Authorization": f"Bearer {token}"})
    assert resp.status_code == 401


async def test_refresh_rotates_and_old_token_is_revoked(client):
    pair = (await login(client)).json()
    refreshed = await client.post("/api/auth/refresh", json={"refresh_token": pair["refresh_token"]})
    assert refreshed.status_code == 200
    new_pair = refreshed.json()
    assert new_pair["refresh_token"] != pair["refresh_token"]

    reuse = await client.post("/api/auth/refresh", json={"refresh_token": pair["refresh_token"]})
    assert reuse.status_code == 401

    ok = await client.get("/api/auth/me", headers={"Authorization": f"Bearer {new_pair['access_token']}"})
    assert ok.status_code == 200


async def test_refresh_rejects_access_token(client):
    pair = (await login(client)).json()
    resp = await client.post("/api/auth/refresh", json={"refresh_token": pair["access_token"]})
    assert resp.status_code == 401


async def test_logout_revokes_refresh_token(client):
    pair = (await login(client)).json()
    assert (await client.post("/api/auth/logout", json={"refresh_token": pair["refresh_token"]})).status_code == 204
    assert (await client.post("/api/auth/refresh", json={"refresh_token": pair["refresh_token"]})).status_code == 401
    # idempotent
    assert (await client.post("/api/auth/logout", json={"refresh_token": pair["refresh_token"]})).status_code == 204


async def test_cors_allows_configured_origin_only(client):
    ok = await client.options(
        "/api/accounts",
        headers={"Origin": "http://localhost:3000", "Access-Control-Request-Method": "GET"},
    )
    assert ok.headers.get("access-control-allow-origin") == "http://localhost:3000"
    bad = await client.options(
        "/api/accounts",
        headers={"Origin": "http://evil.example", "Access-Control-Request-Method": "GET"},
    )
    assert "access-control-allow-origin" not in bad.headers
