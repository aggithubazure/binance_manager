import asyncio
import logging
from contextlib import asynccontextmanager

import httpx
from fastapi import FastAPI, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse
from sqlalchemy import select

from app.binance.client import TimeSync
from app.binance.errors import BinanceAPIError, BinanceNetworkError
from app.binance.exchange_info import ExchangeInfoCache, OrderValidationError
from app.config import Settings, get_settings
from app.db import make_engine, make_sessionmaker
from app.deps import build_binance_client
from app.models import User
from app.routers import accounts, auth, exchange_info, futures, market, ws
from app.security import SecretBox, hash_password
from app.ws.hub import Hub

logger = logging.getLogger(__name__)


async def seed_admin(app: FastAPI) -> None:
    """Create the admin from env on first start. An existing user's password is never overwritten."""
    settings: Settings = app.state.settings
    async with app.state.sessionmaker() as session:
        existing = (
            await session.execute(select(User).where(User.username == settings.admin_username))
        ).scalar_one_or_none()
        if existing is None:
            session.add(
                User(
                    username=settings.admin_username,
                    password_hash=hash_password(settings.admin_password),
                    role="admin",
                )
            )
            await session.commit()


def create_app(settings: Settings | None = None) -> FastAPI:
    settings = settings or get_settings()

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        await seed_admin(app)
        refresher: asyncio.Task | None = None
        cache: ExchangeInfoCache = app.state.exchange_info
        if settings.exchange_info_load_on_startup:
            try:
                count = await cache.refresh(False)
                logger.info("exchangeInfo loaded: %d symbols", count)
            except Exception as exc:  # lazy loading on first order still works
                logger.warning("exchangeInfo startup load failed: %s", exc)
        if settings.exchange_info_refresh_seconds > 0:
            refresher = asyncio.create_task(cache.refresh_loop(settings.exchange_info_refresh_seconds))
        try:
            yield
        finally:
            await app.state.hub.shutdown()
            if refresher is not None:
                refresher.cancel()
                await asyncio.gather(refresher, return_exceptions=True)
            await app.state.http.aclose()
            await app.state.engine.dispose()

    app = FastAPI(title="Binance Manager API", version="0.2.0", lifespan=lifespan)
    app.state.settings = settings
    app.state.secret_box = SecretBox(settings.encryption_master_key)
    app.state.engine = make_engine(settings.database_url)
    app.state.sessionmaker = make_sessionmaker(app.state.engine)
    app.state.http = httpx.AsyncClient(
        limits=httpx.Limits(
            max_connections=settings.binance_max_connections,
            max_keepalive_connections=settings.binance_max_connections,
        ),
        timeout=settings.binance_timeout_seconds,
    )
    app.state.time_sync = TimeSync()
    app.state.exchange_info = ExchangeInfoCache(
        app.state.http,
        settings.binance_mainnet_url,
        settings.binance_testnet_url,
        timeout=settings.binance_timeout_seconds,
    )

    app.state.hub = Hub(settings, lambda account: build_binance_client(app.state, account))

    @app.exception_handler(BinanceAPIError)
    async def binance_api_error(_: Request, exc: BinanceAPIError) -> JSONResponse:
        return JSONResponse(
            status_code=exc.http_status,
            content={"detail": exc.user_message, "code": exc.code, "binance_msg": exc.msg},
        )

    @app.exception_handler(BinanceNetworkError)
    async def binance_network_error(_: Request, exc: BinanceNetworkError) -> JSONResponse:
        return JSONResponse(
            status_code=504 if exc.timeout else 502,
            content={"detail": exc.user_message, "code": None, "binance_msg": None},
        )

    @app.exception_handler(OrderValidationError)
    async def order_validation_error(_: Request, exc: OrderValidationError) -> JSONResponse:
        return JSONResponse(status_code=422, content={"detail": exc.message, "code": exc.code})

    app.add_middleware(
        CORSMiddleware,
        allow_origins=settings.cors_origin_list,
        allow_credentials=True,
        allow_methods=["GET", "POST", "PUT", "DELETE", "OPTIONS"],
        allow_headers=["Authorization", "Content-Type"],
    )

    @app.get("/api/health", tags=["meta"])
    async def health() -> dict[str, str]:
        return {"status": "ok"}

    app.include_router(auth.router)
    app.include_router(accounts.router)
    app.include_router(exchange_info.router)
    app.include_router(futures.router)
    app.include_router(market.router)
    app.include_router(ws.router)
    return app
