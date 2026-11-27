import uuid
from datetime import datetime

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator


class LoginRequest(BaseModel):
    username: str = Field(min_length=1, max_length=64)
    password: str = Field(min_length=1, max_length=256)


class RefreshRequest(BaseModel):
    refresh_token: str = Field(min_length=1)


class TokenPair(BaseModel):
    access_token: str
    refresh_token: str
    token_type: str = "bearer"
    expires_in: int


class UserOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: int
    username: str
    role: str
    created_at: datetime


def _strip_credential(v: str | None) -> str | None:
    return v.strip() if isinstance(v, str) else v


class AccountCreate(BaseModel):
    label: str = Field(min_length=1, max_length=100)
    api_key: str = Field(min_length=8, max_length=256)
    api_secret: str = Field(min_length=8, max_length=256)
    is_testnet: bool = False
    is_active: bool = True

    strip_credentials = field_validator("api_key", "api_secret", mode="before")(_strip_credential)


class AccountUpdate(BaseModel):
    label: str | None = Field(default=None, min_length=1, max_length=100)
    is_active: bool | None = None
    api_key: str | None = Field(default=None, min_length=8, max_length=256)
    api_secret: str | None = Field(default=None, min_length=8, max_length=256)
    is_testnet: bool | None = None

    strip_credentials = field_validator("api_key", "api_secret", mode="before")(_strip_credential)

    @model_validator(mode="after")
    def _keys_travel_together(self):
        if (self.api_key is None) != (self.api_secret is None):
            raise ValueError("api_key and api_secret must be provided together")
        if self.is_testnet is not None and self.api_key is None:
            raise ValueError("is_testnet can only be changed together with new api_key/api_secret")
        return self


class AccountOut(BaseModel):
    """Never includes the secret; `api_key` is always masked."""

    id: uuid.UUID
    label: str
    api_key: str
    is_testnet: bool
    is_active: bool
    last_verified_at: datetime | None
    created_at: datetime


class ConnectionTestResult(BaseModel):
    ok: bool
    can_trade: bool | None = None
    message: str
    binance_code: int | None = None
    last_verified_at: datetime | None = None
