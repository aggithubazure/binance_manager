import os
from collections.abc import AsyncIterator

import httpx
import pytest
from cryptography.fernet import Fernet

from app.config import Settings
from app.db import Base
from app.main import create_app

ADMIN_USERNAME = "admin"
ADMIN_PASSWORD = "correct-horse-battery"
API_KEY = "vmPUZE6mv9SD5VNHk4HlWFsOr6aKE2zvsw0MuIgwCIPy6utIco14y7Ju91duEh8A"
API_SECRET = "NhqPtmdSJYdKjVHjA7PZj4Mge3R5YNiP1e3UZjInClVN65XAbvqqM6A7H5fATj0j"


def make_settings(db_path: str, **overrides) -> Settings:
    values = dict(
        secret_key="s" * 48,
        encryption_master_key=Fernet.generate_key().decode(),
        database_url=f"sqlite+aiosqlite:///{db_path}",
        admin_username=ADMIN_USERNAME,
        admin_password=ADMIN_PASSWORD,
        cors_origins="http://localhost:3000",
        exchange_info_load_on_startup=False,
        exchange_info_refresh_seconds=0,
    )
    values.update(overrides)
    return Settings(_env_file=None, **values)


@pytest.fixture
def settings(tmp_path) -> Settings:
    return make_settings(str(tmp_path / "test.db"))


@pytest.fixture
async def app(settings):
    application = create_app(settings)
    async with application.state.engine.begin() as conn:
        await conn.run_sync(Base.metadata.create_all)
    async with application.router.lifespan_context(application):
        yield application


@pytest.fixture
async def client(app) -> AsyncIterator[httpx.AsyncClient]:
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as c:
        yield c


@pytest.fixture
async def auth_headers(client) -> dict[str, str]:
    resp = await client.post("/api/auth/login", json={"username": ADMIN_USERNAME, "password": ADMIN_PASSWORD})
    assert resp.status_code == 200
    return {"Authorization": f"Bearer {resp.json()['access_token']}"}


@pytest.fixture
def account_payload() -> dict:
    return {"label": "Main", "api_key": API_KEY, "api_secret": API_SECRET, "is_testnet": False}


@pytest.fixture(autouse=True)
def _isolate_env(monkeypatch):
    for name in list(os.environ):
        if name in {"SECRET_KEY", "ENCRYPTION_MASTER_KEY", "DATABASE_URL", "ADMIN_USERNAME", "ADMIN_PASSWORD"}:
            monkeypatch.delenv(name, raising=False)
