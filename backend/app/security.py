import base64
import hashlib
import uuid
from datetime import datetime, timedelta
from typing import Literal

import bcrypt
import jwt
from cryptography.fernet import Fernet, InvalidToken

from app.config import Settings
from app.db import utcnow

JWT_ALGORITHM = "HS256"
TokenType = Literal["access", "refresh"]


class TokenError(Exception):
    pass


class CryptoError(Exception):
    pass


def _prehash(password: str) -> bytes:
    # bcrypt truncates/rejects >72 bytes; hashing first keeps long passphrases safe.
    return base64.b64encode(hashlib.sha256(password.encode()).digest())


def hash_password(password: str) -> str:
    return bcrypt.hashpw(_prehash(password), bcrypt.gensalt()).decode()


def verify_password(password: str, password_hash: str) -> bool:
    try:
        return bcrypt.checkpw(_prehash(password), password_hash.encode())
    except ValueError:
        return False


DUMMY_PASSWORD_HASH = hash_password("dummy-password-for-timing")


def create_token(settings: Settings, user_id: int, token_type: TokenType) -> tuple[str, str, datetime]:
    now = utcnow()
    ttl = (
        timedelta(minutes=settings.access_token_expire_minutes)
        if token_type == "access"
        else timedelta(days=settings.refresh_token_expire_days)
    )
    jti = uuid.uuid4().hex
    expires = now + ttl
    token = jwt.encode(
        {"sub": str(user_id), "type": token_type, "jti": jti, "iat": now, "exp": expires},
        settings.secret_key,
        algorithm=JWT_ALGORITHM,
    )
    return token, jti, expires


def decode_token(settings: Settings, token: str, expected_type: TokenType) -> dict:
    try:
        payload = jwt.decode(
            token,
            settings.secret_key,
            algorithms=[JWT_ALGORITHM],
            options={"require": ["exp", "sub", "jti", "type"]},
        )
    except jwt.PyJWTError as exc:
        raise TokenError("Invalid or expired token") from exc
    if payload.get("type") != expected_type:
        raise TokenError("Wrong token type")
    return payload


class SecretBox:
    """Fernet encryption for exchange credentials. Plain text never leaves this boundary."""

    def __init__(self, master_key: str):
        self._fernet = Fernet(master_key.encode())

    def encrypt(self, plain: str) -> str:
        return self._fernet.encrypt(plain.encode()).decode()

    def decrypt(self, token: str) -> str:
        try:
            return self._fernet.decrypt(token.encode()).decode()
        except InvalidToken as exc:
            raise CryptoError("Cannot decrypt credential (wrong ENCRYPTION_MASTER_KEY or corrupted data)") from exc


def mask_api_key(api_key: str) -> str:
    if len(api_key) <= 8:
        return "*" * len(api_key)
    return f"{api_key[:4]}...{api_key[-4:]}"
