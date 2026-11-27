import hashlib
import hmac
import time
from typing import Any
from urllib.parse import urlencode

import httpx


class BinanceError(Exception):
    """Base class for Binance client failures. Messages never contain credentials."""


class BinanceAPIError(BinanceError):
    def __init__(self, status_code: int, code: int | None, msg: str):
        self.status_code = status_code
        self.code = code
        self.msg = msg
        super().__init__(f"Binance API error {code}: {msg}" if code is not None else f"HTTP {status_code}: {msg}")


class BinanceNetworkError(BinanceError):
    pass


def sign(secret: str, query: str) -> str:
    return hmac.new(secret.encode(), query.encode(), hashlib.sha256).hexdigest()


class BinanceFuturesClient:
    """Minimal signed REST client for Binance USDⓈ-M Futures (extended in later phases)."""

    def __init__(
        self,
        base_url: str,
        api_key: str,
        api_secret: str,
        *,
        recv_window_ms: int = 5000,
        timeout: float = 10.0,
    ):
        self._base_url = base_url.rstrip("/")
        self._api_key = api_key
        self._api_secret = api_secret
        self._recv_window_ms = recv_window_ms
        self._timeout = timeout

    def _signed_query(self, params: dict[str, Any] | None) -> str:
        query = urlencode(
            {**(params or {}), "timestamp": int(time.time() * 1000), "recvWindow": self._recv_window_ms}
        )
        return f"{query}&signature={sign(self._api_secret, query)}"

    async def signed_get(self, path: str, params: dict[str, Any] | None = None) -> Any:
        url = f"{self._base_url}{path}?{self._signed_query(params)}"
        try:
            async with httpx.AsyncClient(timeout=self._timeout) as http:
                resp = await http.get(url, headers={"X-MBX-APIKEY": self._api_key})
        except httpx.TimeoutException:
            raise BinanceNetworkError("Timed out while contacting Binance") from None
        except httpx.HTTPError as exc:
            raise BinanceNetworkError(f"Cannot reach Binance ({type(exc).__name__})") from None

        try:
            body = resp.json()
        except ValueError:
            body = None
        if resp.status_code >= 400:
            if isinstance(body, dict):
                raise BinanceAPIError(resp.status_code, body.get("code"), str(body.get("msg", "")))
            raise BinanceAPIError(resp.status_code, None, resp.text[:200])
        return body

    async def get_account(self) -> dict[str, Any]:
        return await self.signed_get("/fapi/v2/account")
