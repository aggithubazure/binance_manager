"""Reconnecting Binance websocket streams (shared market stream + per-account user data stream)."""

import asyncio
import contextlib
import json
import logging
import random
from collections.abc import AsyncIterator, Awaitable, Callable
from typing import Any

from app.binance.client import BinanceFuturesClient
from app.binance.errors import BinanceAPIError
from app.ws.normalize import normalize_mark_prices, normalize_user_event

log = logging.getLogger("app.ws")

# -2014/-2015: bad API key / permissions/IP, -2008: invalid key id, -1022: bad signature
FATAL_AUTH_CODES = {-2014, -2015, -2008, -1022}
LISTEN_KEY_NOT_FOUND = -1125
KEEPALIVE_RETRY_SECONDS = 30.0

Connector = Callable[[str], Any]  # url -> async context manager yielding an async iterator of frames
StateCallback = Callable[[str], Awaitable[None] | None]


def default_connector(url: str) -> Any:
    from websockets.asyncio.client import connect

    return connect(url, ping_interval=20, ping_timeout=20, close_timeout=5, max_size=2**22)


class Backoff:
    """Exponential backoff with equal jitter: delay in [d/2, d] where d = min(cap, base * factor**n)."""

    def __init__(self, base: float = 1.0, cap: float = 60.0, factor: float = 2.0, rng: Callable[[], float] = random.random):
        self.base = base
        self.cap = cap
        self.factor = factor
        self._rng = rng
        self.attempt = 0

    def next_delay(self) -> float:
        raw = min(self.cap, self.base * (self.factor**self.attempt))
        self.attempt += 1
        return raw / 2 + self._rng() * raw / 2

    def reset(self) -> None:
        self.attempt = 0


class StreamFatal(Exception):
    """Reconnecting will not help (e.g. the API key was revoked)."""

    def __init__(self, code: int | None, message: str):
        super().__init__(message)
        self.code = code
        self.message = message


class ReconnectingStream:
    def __init__(
        self,
        name: str,
        *,
        connector: Connector = default_connector,
        backoff: Backoff | None = None,
        on_state: StateCallback | None = None,
        stable_seconds: float = 10.0,
    ):
        self.name = name
        self._connector = connector
        self._backoff = backoff or Backoff()
        self._on_state = on_state
        self._stable_seconds = stable_seconds
        self._task: asyncio.Task[None] | None = None
        self._force: asyncio.Event | None = None
        self.state = "disconnected"
        self.connect_count = 0

    # --- hooks ------------------------------------------------------------------

    async def _prepare(self) -> str:
        raise NotImplementedError

    async def _on_message(self, raw: str | bytes) -> bool:
        """Return False to drop the connection and reconnect."""
        raise NotImplementedError

    async def _on_resync(self) -> None:
        """Called after a (re)connect that may have missed events."""

    async def _on_fatal(self, exc: StreamFatal) -> None:
        """Called once when the stream gives up for good."""

    def _background(self) -> list[Awaitable[None]]:
        return []

    # --- lifecycle --------------------------------------------------------------

    def start(self) -> None:
        if self._task is None or self._task.done():
            self._force = asyncio.Event()
            self._task = asyncio.create_task(self._run(), name=f"ws-stream-{self.name}")

    async def stop(self) -> None:
        task, self._task = self._task, None
        if task is not None:
            task.cancel()
            with contextlib.suppress(asyncio.CancelledError, Exception):
                await task
        self.state = "disconnected"

    def request_reconnect(self) -> None:
        if self._force is not None:
            self._force.set()

    async def _emit(self, state: str) -> None:
        self.state = state
        if self._on_state is not None:
            result = self._on_state(state)
            if asyncio.iscoroutine(result):
                await result

    async def _run(self) -> None:
        loop = asyncio.get_running_loop()
        had_failure = False
        while True:
            started: float | None = None
            try:
                url = await self._prepare()
                async with self._connector(url) as ws:
                    started = loop.time()
                    self.connect_count += 1
                    await self._emit("connected")
                    if had_failure or self.connect_count > 1:
                        await self._safe(self._on_resync())
                    await self._pump(ws)
            except asyncio.CancelledError:
                raise
            except StreamFatal as exc:
                log.warning("stream %s stopped: %s", self.name, exc.message)
                await self._emit("disconnected")
                await self._safe(self._on_fatal(exc))
                return
            except Exception as exc:  # never log the exception text: URLs may carry a listenKey
                log.warning("stream %s error: %s", self.name, type(exc).__name__)
            had_failure = True
            if started is not None and loop.time() - started >= self._stable_seconds:
                self._backoff.reset()
            await self._emit("reconnecting")
            await asyncio.sleep(self._backoff.next_delay())

    async def _safe(self, awaitable: Awaitable[None]) -> None:
        try:
            await awaitable
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            log.warning("stream %s callback failed: %s", self.name, type(exc).__name__)

    async def _pump(self, ws: AsyncIterator[str | bytes]) -> None:
        assert self._force is not None
        self._force.clear()
        reader = asyncio.create_task(self._read(ws))
        forced = asyncio.create_task(self._force.wait())
        extras = [asyncio.ensure_future(c) for c in self._background()]
        tasks = {reader, forced, *extras}
        try:
            done, _ = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
        finally:
            for t in tasks:
                t.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)
        for t in done:
            if t is not forced and not t.cancelled():
                t.result()  # re-raise StreamFatal / transport errors

    async def _read(self, ws: AsyncIterator[str | bytes]) -> None:
        async for raw in ws:
            if not await self._on_message(raw):
                return


class MarketStream(ReconnectingStream):
    """`!markPrice@arr@1s` - one instance per environment, shared by every client."""

    def __init__(self, base_url: str, on_marks: Callable[[list[dict[str, Any]]], None], **kwargs: Any):
        super().__init__("market", **kwargs)
        self._url = f"{base_url.rstrip('/')}/ws/!markPrice@arr@1s"
        self._on_marks = on_marks

    async def _prepare(self) -> str:
        return self._url

    async def _on_message(self, raw: str | bytes) -> bool:
        try:
            items = normalize_mark_prices(json.loads(raw))
        except ValueError:
            return True
        if items:
            self._on_marks(items)
        return True


class UserStream(ReconnectingStream):
    """User data stream for one account: listenKey lifecycle + event fan-out."""

    def __init__(
        self,
        base_url: str | Callable[[str], str],
        client: BinanceFuturesClient,
        *,
        on_event: Callable[[dict[str, Any]], None],
        on_resync: Callable[[], Awaitable[None]] | None = None,
        on_fatal: Callable[[int | None, str], Awaitable[None]] | None = None,
        keepalive_seconds: float = 1800.0,
        **kwargs: Any,
    ):
        super().__init__("user", **kwargs)
        self._url_for = base_url if callable(base_url) else (lambda key, b=base_url.rstrip("/"): f"{b}/ws/{key}")
        self._client = client
        self._emit_event = on_event
        self._resync_cb = on_resync
        self._fatal_cb = on_fatal
        self._keepalive_seconds = keepalive_seconds
        self.listen_key: str | None = None
        self.keepalive_count = 0

    async def _prepare(self) -> str:
        try:
            self.listen_key = await self._client.create_listen_key()
        except BinanceAPIError as exc:
            if exc.code in FATAL_AUTH_CODES or exc.status_code in (401, 403):
                raise StreamFatal(exc.code, exc.user_message) from None
            raise
        return self._url_for(self.listen_key)

    async def _on_message(self, raw: str | bytes) -> bool:
        try:
            event = json.loads(raw)
        except ValueError:
            return True
        if isinstance(event, dict) and event.get("e") == "listenKeyExpired":
            return False  # reconnect with a freshly created listenKey
        message = normalize_user_event(event)
        if message is not None:
            self._emit_event(message)
        return True

    async def _on_resync(self) -> None:
        if self._resync_cb is not None:
            await self._resync_cb()

    async def _on_fatal(self, exc: StreamFatal) -> None:
        if self._fatal_cb is not None:
            await self._fatal_cb(exc.code, exc.message)

    def _background(self) -> list[Awaitable[None]]:
        return [self._keepalive_loop()]

    async def _keepalive_loop(self) -> None:
        delay = self._keepalive_seconds
        while True:
            await asyncio.sleep(delay)
            try:
                await self._client.keepalive_listen_key()
            except BinanceAPIError as exc:
                if exc.code == LISTEN_KEY_NOT_FOUND:
                    self.request_reconnect()
                    return
                if exc.code in FATAL_AUTH_CODES or exc.status_code in (401, 403):
                    raise StreamFatal(exc.code, exc.user_message) from None
                delay = min(KEEPALIVE_RETRY_SECONDS, self._keepalive_seconds)
            except Exception:
                delay = min(KEEPALIVE_RETRY_SECONDS, self._keepalive_seconds)
            else:
                self.keepalive_count += 1
                delay = self._keepalive_seconds

    async def close_listen_key(self) -> None:
        """Best-effort DELETE so Binance stops the stream as soon as nobody is listening."""
        if self.listen_key is None:
            return
        self.listen_key = None
        try:
            await self._client.delete_listen_key()
        except Exception as exc:
            log.warning("listenKey delete failed: %s", type(exc).__name__)
