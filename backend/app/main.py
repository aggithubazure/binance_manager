from contextlib import asynccontextmanager

from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware
from sqlalchemy import select

from app.config import Settings, get_settings
from app.db import make_engine, make_sessionmaker
from app.models import User
from app.routers import accounts, auth
from app.security import SecretBox, hash_password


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
        yield
        await app.state.engine.dispose()

    app = FastAPI(title="Binance Manager API", version="0.1.0", lifespan=lifespan)
    app.state.settings = settings
    app.state.secret_box = SecretBox(settings.encryption_master_key)
    app.state.engine = make_engine(settings.database_url)
    app.state.sessionmaker = make_sessionmaker(app.state.engine)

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
    return app
