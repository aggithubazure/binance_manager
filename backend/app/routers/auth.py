from datetime import datetime, timezone

from fastapi import APIRouter, Depends, HTTPException, Response, status
from sqlalchemy import delete, select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import Settings
from app.db import utcnow
from app.deps import get_app_settings, get_current_user, get_session
from app.models import RevokedToken, User
from app.schemas import LoginRequest, RefreshRequest, TokenPair, UserOut
from app.security import (
    DUMMY_PASSWORD_HASH,
    TokenError,
    create_token,
    decode_token,
    verify_password,
)

router = APIRouter(prefix="/api/auth", tags=["auth"])


def _invalid_refresh() -> HTTPException:
    return HTTPException(status.HTTP_401_UNAUTHORIZED, "Invalid or expired refresh token")


def _issue_pair(settings: Settings, user: User) -> TokenPair:
    access, _, _ = create_token(settings, user.id, "access")
    refresh, _, _ = create_token(settings, user.id, "refresh")
    return TokenPair(
        access_token=access,
        refresh_token=refresh,
        expires_in=settings.access_token_expire_minutes * 60,
    )


async def _revoke(session: AsyncSession, payload: dict) -> bool:
    """Blacklist a refresh token's jti. Returns False if it was already revoked."""
    jti = payload["jti"]
    if await session.get(RevokedToken, jti) is not None:
        return False
    session.add(RevokedToken(jti=jti, expires_at=datetime.fromtimestamp(payload["exp"], tz=timezone.utc)))
    await session.execute(delete(RevokedToken).where(RevokedToken.expires_at < utcnow()))
    return True


@router.post("/login", response_model=TokenPair)
async def login(
    body: LoginRequest,
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> TokenPair:
    user = (await session.execute(select(User).where(User.username == body.username))).scalar_one_or_none()
    # Always run bcrypt so response time doesn't reveal whether the username exists.
    valid = verify_password(body.password, user.password_hash if user else DUMMY_PASSWORD_HASH)
    if user is None or not valid:
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "Invalid username or password")
    return _issue_pair(settings, user)


@router.post("/refresh", response_model=TokenPair)
async def refresh(
    body: RefreshRequest,
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> TokenPair:
    try:
        payload = decode_token(settings, body.refresh_token, "refresh")
        user_id = int(payload["sub"])
    except (TokenError, ValueError):
        raise _invalid_refresh()
    user = await session.get(User, user_id)
    if user is None or not await _revoke(session, payload):
        raise _invalid_refresh()
    pair = _issue_pair(settings, user)
    try:
        await session.commit()
    except IntegrityError:  # concurrent reuse of the same refresh token
        await session.rollback()
        raise _invalid_refresh()
    return pair


@router.post("/logout", status_code=status.HTTP_204_NO_CONTENT)
async def logout(
    body: RefreshRequest,
    settings: Settings = Depends(get_app_settings),
    session: AsyncSession = Depends(get_session),
) -> Response:
    try:
        payload = decode_token(settings, body.refresh_token, "refresh")
    except TokenError:
        return Response(status_code=status.HTTP_204_NO_CONTENT)  # already unusable
    await _revoke(session, payload)
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.get("/me", response_model=UserOut)
async def me(user: User = Depends(get_current_user)) -> User:
    return user
