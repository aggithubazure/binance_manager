from functools import lru_cache
from urllib.parse import urlsplit

from cryptography.fernet import Fernet
from pydantic import field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

USER_STREAM_EVENTS = "ORDER_TRADE_UPDATE/ACCOUNT_UPDATE/ACCOUNT_CONFIG_UPDATE/MARGIN_CALL/ALGO_UPDATE"


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", env_file_encoding="utf-8", extra="ignore")

    secret_key: str
    encryption_master_key: str
    database_url: str
    admin_username: str
    admin_password: str
    cors_origins: str = "http://localhost:3000"

    access_token_expire_minutes: int = 15
    refresh_token_expire_days: int = 7

    binance_mainnet_url: str = "https://fapi.binance.com"
    binance_testnet_url: str = "https://testnet.binancefuture.com"
    binance_recv_window_ms: int = 5000
    binance_timeout_seconds: float = 10.0
    binance_max_connections: int = 50
    exchange_info_load_on_startup: bool = True
    exchange_info_refresh_seconds: int = 3600

    # Binance retired the legacy wss://fstream.binance.com/ws and /stream URLs on 2026-04-23:
    # market data lives under /market, user data under /private (?listenKey=...&events=...).
    ws_market_url_mainnet: str = "wss://fstream.binance.com/market"
    ws_private_url_mainnet: str = "wss://fstream.binance.com/private"
    # Testnet keeps its legacy host unless these are overridden (an empty private URL = legacy /ws/<listenKey>).
    ws_market_url_testnet: str = "wss://stream.binancefuture.com"
    ws_private_url_testnet: str = ""
    ws_client_queue_size: int = 256
    ws_heartbeat_seconds: float = 20.0
    listen_key_keepalive_seconds: float = 1800.0
    ws_backoff_base: float = 1.0
    ws_backoff_max: float = 60.0

    @field_validator("secret_key")
    @classmethod
    def _secret_key_strength(cls, v: str) -> str:
        if len(v) < 32:
            raise ValueError("SECRET_KEY must be at least 32 characters")
        return v

    @field_validator("encryption_master_key")
    @classmethod
    def _valid_fernet_key(cls, v: str) -> str:
        try:
            Fernet(v.encode())
        except Exception as exc:
            raise ValueError(
                "ENCRYPTION_MASTER_KEY must be a valid Fernet key "
                "(generate with: python -c \"from cryptography.fernet import Fernet; "
                "print(Fernet.generate_key().decode())\")"
            ) from exc
        return v

    @field_validator("admin_password")
    @classmethod
    def _admin_password_strength(cls, v: str) -> str:
        if len(v) < 8:
            raise ValueError("ADMIN_PASSWORD must be at least 8 characters")
        if len(v.encode()) > 72:
            raise ValueError("ADMIN_PASSWORD must be at most 72 bytes")
        return v

    @property
    def cors_origin_list(self) -> list[str]:
        return [o.strip().rstrip("/") for o in self.cors_origins.split(",") if o.strip()]

    @staticmethod
    def _routed(url: str, route: str) -> str:
        """An old `.env` may still hold the bare mainnet host: add the required /market or /private route."""
        url = url.strip().rstrip("/")
        parts = urlsplit(url)
        if parts.hostname == "fstream.binance.com" and parts.path in ("", "/ws", "/stream"):
            return f"{parts.scheme}://{parts.netloc}/{route}"
        return url

    def ws_market_base_url(self, is_testnet: bool) -> str:
        """Base for `<base>/ws/<stream>` market streams (markPrice, kline, ...)."""
        if is_testnet:
            return self.ws_market_url_testnet.strip().rstrip("/")
        return self._routed(self.ws_market_url_mainnet, "market")

    def ws_user_stream_url(self, is_testnet: bool, listen_key: str) -> str:
        private = (self.ws_private_url_testnet if is_testnet else self.ws_private_url_mainnet).strip().rstrip("/")
        if not is_testnet:
            private = self._routed(private or "wss://fstream.binance.com", "private")
        if private:
            return f"{private}/ws?listenKey={listen_key}&events={USER_STREAM_EVENTS}"
        return f"{self.ws_market_base_url(is_testnet)}/ws/{listen_key}"

    def binance_base_url(self, is_testnet: bool) -> str:
        return (self.binance_testnet_url if is_testnet else self.binance_mainnet_url).rstrip("/")


@lru_cache
def get_settings() -> Settings:
    return Settings()  # type: ignore[call-arg]
