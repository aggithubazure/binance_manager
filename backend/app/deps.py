import uuid
from collections.abc import AsyncIterator
from typing import Any

import httpx
from fastapi import Depends, HTTPException, Request, status
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from sqlalchemy.ext.asyncio import AsyncSession

from app.binance.client import BinanceFuturesClient, TimeSync
from app.binance.exchange_info import ExchangeInfoCache
from app.config import Settings
from app.models import BinanceAccount, User
from app.security import SecretBox, TokenError, decode_token

bearer_scheme = HTTPBearer(auto_error=False)


def get_app_settings(request: Request) -> Settings:
    return request.app.state.settings


def get_secret_box(request: Request) -> SecretBox:
    return request.app.state.secret_box


def get_http(request: Request) -> httpx.AsyncClient:
    return request.app.state.http


def get_exchange_info(request: Request) -> ExchangeInfoCache:
    return request.app.state.exchange_info


def make_binance_client(request: Request, account: BinanceAccount) -> BinanceFuturesClient:
    return build_binance_client(request.app.state, account)


def build_binance_client(state: Any, account: BinanceAccount) -> BinanceFuturesClient:
    """Build a client for one account; decrypted credentials only live on the returned object."""
    settings: Settings = state.settings
    return BinanceFuturesClient(
        state.http,
        settings.binance_base_url(account.is_testnet),
        state.secret_box.decrypt(account.api_key_encrypted),
        state.secret_box.decrypt(account.api_secret_encrypted),
        recv_window_ms=settings.binance_recv_window_ms,
        timeout=settings.binance_timeout_seconds,
        time_sync=state.time_sync,
    )


async def get_session(request: Request) -> AsyncIterator[AsyncSession]:
    async with request.app.state.sessionmaker() as session:
        yield session


def _unauthorized(detail: str = "Not authenticated") -> HTTPException:
    return HTTPException(status.HTTP_401_UNAUTHORIZED, detail, headers={"WWW-Authenticate": "Bearer"})


async def get_current_user(
    credentials: HTTPAuthorizationCredentials | None = Depends(bearer_scheme),
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> User:
    if credentials is None:
        raise _unauthorized()
    try:
        payload = decode_token(settings, credentials.credentials, "access")
        user_id = int(payload["sub"])
    except (TokenError, ValueError):
        raise _unauthorized("Invalid or expired token")
    user = await session.get(User, user_id)
    if user is None:
        raise _unauthorized("User no longer exists")
    return user
