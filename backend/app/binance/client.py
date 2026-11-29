import hashlib
import hmac
import time
from decimal import Decimal
from typing import Any
from urllib.parse import urlencode

import httpx

from app.binance.errors import BinanceAPIError, BinanceError, BinanceNetworkError


def fmt_decimal(value: Decimal) -> str:
    """Plain (non-scientific) decimal string, e.g. Decimal('1E-8') -> '0.00000001'."""
    text = format(value, "f")
    if "." in text:
        text = text.rstrip("0").rstrip(".")
    return text or "0"

__all__ = [
    "BinanceAPIError",
    "BinanceError",
    "BinanceFuturesClient",
    "BinanceNetworkError",
    "TimeSync",
    "sign",
]

TIMESTAMP_OUT_OF_WINDOW = -1021


def sign(secret: str, query: str) -> str:
    return hmac.new(secret.encode(), query.encode(), hashlib.sha256).hexdigest()


def _clean_params(params: dict[str, Any] | None) -> dict[str, Any]:
    """Drop None values and render bools the way Binance expects."""
    out: dict[str, Any] = {}
    for key, value in (params or {}).items():
        if value is None:
            continue
        if isinstance(value, bool):
            out[key] = "true" if value else "false"
        elif isinstance(value, Decimal):
            out[key] = fmt_decimal(value)
        else:
            out[key] = value
    return out


class TimeSync:
    """Per-environment offset between the local clock and Binance server time."""

    def __init__(self) -> None:
        self._offsets: dict[str, int] = {}

    def offset_ms(self, base_url: str) -> int:
        return self._offsets.get(base_url, 0)

    def now_ms(self, base_url: str) -> int:
        return int(time.time() * 1000) + self.offset_ms(base_url)

    async def sync(self, http: httpx.AsyncClient, base_url: str, timeout: float = 10.0) -> int:
        started = time.time()
        try:
            resp = await http.get(f"{base_url}/fapi/v1/time", timeout=timeout)
            server_time = int(resp.json()["serverTime"])
        except (httpx.HTTPError, ValueError, KeyError, TypeError):
            raise BinanceNetworkError("Không đồng bộ được thời gian với Binance") from None
        finished = time.time()
        # Assume the server stamped the response halfway through the round trip.
        local_mid_ms = int((started + finished) / 2 * 1000)
        self._offsets[base_url] = server_time - local_mid_ms
        return self._offsets[base_url]


class BinanceFuturesClient:
    """Async signed REST client for Binance USDⓈ-M Futures.

    Uses a shared pooled ``httpx.AsyncClient`` owned by the application. Credentials only
    live on this short-lived object and are never logged or put into exception messages.
    """

    def __init__(
        self,
        http: httpx.AsyncClient,
        base_url: str,
        api_key: str | None = None,
        api_secret: str | None = None,
        *,
        recv_window_ms: int = 5000,
        timeout: float = 10.0,
        time_sync: TimeSync | None = None,
    ):
        self._http = http
        self.base_url = base_url.rstrip("/")
        self._api_key = api_key
        self._api_secret = api_secret
        self._recv_window_ms = recv_window_ms
        self._timeout = timeout
        self._time_sync = time_sync or TimeSync()

    async def _send(self, method: str, url: str, headers: dict[str, str]) -> Any:
        try:
            resp = await self._http.request(method, url, headers=headers, timeout=self._timeout)
        except httpx.TimeoutException:
            raise BinanceNetworkError("Hết thời gian chờ khi kết nối tới Binance", timeout=True) from None
        except httpx.HTTPError as exc:
            raise BinanceNetworkError(f"Không thể kết nối tới Binance ({type(exc).__name__})") from None

        try:
            body = resp.json()
        except ValueError:
            body = None
        if resp.status_code >= 400:
            if isinstance(body, dict):
                raise BinanceAPIError(resp.status_code, body.get("code"), str(body.get("msg", "")))
            raise BinanceAPIError(resp.status_code, None, resp.text[:200])
        return body

    async def public_get(self, path: str, params: dict[str, Any] | None = None) -> Any:
        query = urlencode(_clean_params(params))
        url = f"{self.base_url}{path}" + (f"?{query}" if query else "")
        return await self._send("GET", url, {})

    def _signed_url(self, path: str, params: dict[str, Any] | None) -> str:
        query = urlencode(
            {
                **_clean_params(params),
                "recvWindow": self._recv_window_ms,
                "timestamp": self._time_sync.now_ms(self.base_url),
            }
        )
        assert self._api_secret is not None
        return f"{self.base_url}{path}?{query}&signature={sign(self._api_secret, query)}"

    async def signed_request(self, method: str, path: str, params: dict[str, Any] | None = None) -> Any:
        if not self._api_key or not self._api_secret:
            raise BinanceError("API credentials are required for signed requests")
        headers = {"X-MBX-APIKEY": self._api_key}
        try:
            return await self._send(method, self._signed_url(path, params), headers)
        except BinanceAPIError as exc:
            if exc.code != TIMESTAMP_OUT_OF_WINDOW:
                raise
        # Clock drift: resync once and retry (the rejected request had no effect).
        await self._time_sync.sync(self._http, self.base_url, self._timeout)
        return await self._send(method, self._signed_url(path, params), headers)

    async def api_key_request(self, method: str, path: str) -> Any:
        """API-key-only endpoints (user data stream listenKey): no timestamp, no signature."""
        if not self._api_key:
            raise BinanceError("API key is required")
        return await self._send(method, f"{self.base_url}{path}", {"X-MBX-APIKEY": self._api_key})

    async def signed_get(self, path: str, params: dict[str, Any] | None = None) -> Any:
        return await self.signed_request("GET", path, params)

    async def signed_post(self, path: str, params: dict[str, Any] | None = None) -> Any:
        return await self.signed_request("POST", path, params)

    async def signed_put(self, path: str, params: dict[str, Any] | None = None) -> Any:
        return await self.signed_request("PUT", path, params)

    async def signed_delete(self, path: str, params: dict[str, Any] | None = None) -> Any:
        return await self.signed_request("DELETE", path, params)

    # --- thin endpoint wrappers -------------------------------------------------

    async def get_account(self) -> dict[str, Any]:
        return await self.signed_get("/fapi/v2/account")

    async def get_position_risk(self, symbol: str | None = None) -> list[dict[str, Any]]:
        return await self.signed_get("/fapi/v2/positionRisk", {"symbol": symbol})

    async def get_open_orders(self, symbol: str | None = None) -> list[dict[str, Any]]:
        return await self.signed_get("/fapi/v1/openOrders", {"symbol": symbol})

    async def create_listen_key(self) -> str:
        data = await self.api_key_request("POST", "/fapi/v1/listenKey")
        return str(data["listenKey"])

    async def keepalive_listen_key(self) -> None:
        await self.api_key_request("PUT", "/fapi/v1/listenKey")

    async def delete_listen_key(self) -> None:
        await self.api_key_request("DELETE", "/fapi/v1/listenKey")

    async def get_mark_price(self, symbol: str) -> str:
        data = await self.public_get("/fapi/v1/premiumIndex", {"symbol": symbol})
        return str(data["markPrice"])

    async def new_order(self, params: dict[str, Any]) -> dict[str, Any]:
        return await self.signed_post("/fapi/v1/order", params)

    async def modify_order(self, params: dict[str, Any]) -> dict[str, Any]:
        return await self.signed_put("/fapi/v1/order", params)

    async def cancel_order(self, symbol: str, order_id: int) -> dict[str, Any]:
        return await self.signed_delete("/fapi/v1/order", {"symbol": symbol, "orderId": order_id})

    async def cancel_all_open_orders(self, symbol: str) -> dict[str, Any]:
        return await self.signed_delete("/fapi/v1/allOpenOrders", {"symbol": symbol})

    # --- Algo (conditional) orders ----------------------------------------------
    # Binance moved every conditional type (STOP, STOP_MARKET, TAKE_PROFIT, TAKE_PROFIT_MARKET,
    # TRAILING_STOP_MARKET) off /fapi/v1/order (error -4120) onto the Algo Order API.

    async def new_algo_order(self, params: dict[str, Any]) -> dict[str, Any]:
        return await self.signed_post("/fapi/v1/algoOrder", {"algoType": "CONDITIONAL", **params})

    async def cancel_algo_order(self, algo_id: int) -> dict[str, Any]:
        return await self.signed_delete("/fapi/v1/algoOrder", {"algoId": algo_id})

    async def cancel_all_algo_orders(self, symbol: str) -> dict[str, Any]:
        return await self.signed_delete("/fapi/v1/algoOpenOrders", {"symbol": symbol})

    async def get_open_algo_orders(self, symbol: str | None = None) -> list[dict[str, Any]]:
        return await self.signed_get("/fapi/v1/openAlgoOrders", {"symbol": symbol})

    async def get_algo_order(self, algo_id: int) -> dict[str, Any]:
        return await self.signed_get("/fapi/v1/algoOrder", {"algoId": algo_id})

    async def get_all_algo_orders(self, symbol: str, limit: int = 100) -> list[dict[str, Any]]:
        return await self.signed_get("/fapi/v1/allAlgoOrders", {"symbol": symbol, "limit": limit})
