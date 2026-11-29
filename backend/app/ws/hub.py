import asyncio
import contextlib
import logging
from collections.abc import Callable
from dataclasses import dataclass, field
from types import SimpleNamespace
from typing import Any

from app.binance.client import BinanceFuturesClient
from app.binance.errors import BinanceError
from app.config import Settings
from app.futures.service import FuturesService
from app.ws.client import CLOSE_GOING_AWAY, HubClient, now_ms
from app.ws.normalize import normalize_rest_order
from app.ws.streams import Backoff, Connector, MarketStream, UserStream, default_connector

log = logging.getLogger("app.ws")

CLOSE_BINANCE_AUTH = 4502  # Binance rejected the account's API key while opening its user stream
RESYNC_MIN_INTERVAL = 1.0


@dataclass
class _MarketContext:
    stream: MarketStream
    clients: dict[int, HubClient] = field(default_factory=dict)


@dataclass
class _AccountContext:
    account_id: str
    is_testnet: bool
    client: BinanceFuturesClient
    stream: UserStream
    clients: dict[int, HubClient] = field(default_factory=dict)


def status_message(stream: str, state: str) -> dict[str, Any]:
    return {"type": "status", "stream": stream, "state": state, "ts": now_ms()}


def error_message(code: int | None, message: str) -> dict[str, Any]:
    return {"type": "error", "code": code, "message": message, "ts": now_ms()}


async def build_snapshot(client: BinanceFuturesClient, account_id: str, is_testnet: bool, reason: str) -> dict[str, Any]:
    """Balance + positions (with attached TP/SL) + open orders from REST, one consistent-ish read."""
    service = FuturesService(
        account=SimpleNamespace(id=account_id, is_testnet=is_testnet),  # type: ignore[arg-type]
        client=client,
        rules=None,  # type: ignore[arg-type]
        session=None,  # type: ignore[arg-type]
    )
    orders = await service.all_open_orders()
    balance, positions = await asyncio.gather(service.balance(), service.positions(open_orders=orders))
    return {
        "type": "snapshot",
        "reason": reason,
        "account_id": account_id,
        "ts": now_ms(),
        "balance": balance.model_dump(mode="json"),
        "positions": [p.model_dump(mode="json") for p in positions],
        "open_orders": [normalize_rest_order(o) for o in orders],
    }


class Hub:
    """Fan-out of Binance streams to frontend websockets.

    * one market stream per environment (mainnet/testnet), shared by all clients;
    * one user data stream per account, shared by all clients watching that account;
    * both are started by the first client and stopped (listenKey deleted) after the last one leaves.
    """

    def __init__(
        self,
        settings: Settings,
        client_factory: Callable[[Any], BinanceFuturesClient],
        *,
        connector: Connector = default_connector,
        stable_seconds: float = 10.0,
    ):
        self._settings = settings
        self._client_factory = client_factory
        self._connector = connector
        self._stable_seconds = stable_seconds
        self._lock = asyncio.Lock()
        self._markets: dict[bool, _MarketContext] = {}
        self._accounts: dict[str, _AccountContext] = {}
        self._last_resync: dict[int, float] = {}
        self._closed = False

    # --- introspection (tests / health) --------------------------------------------

    @property
    def market_stream_count(self) -> int:
        return len(self._markets)

    @property
    def user_stream_count(self) -> int:
        return len(self._accounts)

    def client_count(self, account_id: str | None = None) -> int:
        if account_id is not None:
            ctx = self._accounts.get(account_id)
            return len(ctx.clients) if ctx else 0
        return sum(len(c.clients) for c in self._accounts.values())

    # --- stream factories -----------------------------------------------------------

    def _new_backoff(self) -> Backoff:
        return Backoff(self._settings.ws_backoff_base, self._settings.ws_backoff_max)

    def _market_context(self, is_testnet: bool) -> _MarketContext:
        ctx = self._markets.get(is_testnet)
        if ctx is None:

            def on_marks(items: list[dict[str, Any]]) -> None:
                for c in list(ctx.clients.values()):
                    c.push_marks(items)

            def on_state(state: str) -> None:
                for c in list(ctx.clients.values()):
                    c.push_event(status_message("market", state))

            stream = MarketStream(
                self._settings.ws_market_base_url(is_testnet),
                on_marks,
                connector=self._connector,
                backoff=self._new_backoff(),
                on_state=on_state,
                stable_seconds=self._stable_seconds,
            )
            ctx = self._markets[is_testnet] = _MarketContext(stream)
        return ctx

    def _account_context(self, account: Any) -> _AccountContext:
        account_id = str(account.id)
        ctx = self._accounts.get(account_id)
        if ctx is None:
            client = self._client_factory(account)

            def on_event(message: dict[str, Any]) -> None:
                for c in list(ctx.clients.values()):
                    c.push_event(message)

            def on_state(state: str) -> None:
                for c in list(ctx.clients.values()):
                    c.push_event(status_message("user", state))

            async def on_resync() -> None:
                await self._send_snapshot(ctx, list(ctx.clients.values()), "resync")

            async def on_fatal(code: int | None, message: str) -> None:
                for c in list(ctx.clients.values()):
                    c.push_event(error_message(code, message))
                    c.close(CLOSE_BINANCE_AUTH, "binance_auth_failed", drain=True)

            stream = UserStream(
                lambda key, testnet=account.is_testnet: self._settings.ws_user_stream_url(testnet, key),
                client,
                on_event=on_event,
                on_resync=on_resync,
                on_fatal=on_fatal,
                keepalive_seconds=self._settings.listen_key_keepalive_seconds,
                connector=self._connector,
                backoff=self._new_backoff(),
                on_state=on_state,
                stable_seconds=self._stable_seconds,
            )
            ctx = self._accounts[account_id] = _AccountContext(account_id, account.is_testnet, client, stream)
        return ctx

    # --- client lifecycle -------------------------------------------------------------

    async def attach(self, client: HubClient, account: Any) -> None:
        """Register a client with both streams and queue its initial snapshot."""
        async with self._lock:
            if self._closed:
                client.close(CLOSE_GOING_AWAY, "server_shutdown")
                return
            market = self._market_context(client.is_testnet)
            market.clients[client.id] = client
            market.stream.start()
            ctx = self._account_context(account)
            ctx.clients[client.id] = client
            ctx.stream.start()
            for name, stream in (("market", market.stream), ("user", ctx.stream)):
                if stream.state != "disconnected":
                    client.push_event(status_message(name, stream.state))
        await self._send_snapshot(ctx, [client], "connect")

    async def detach(self, client: HubClient) -> None:
        self._last_resync.pop(client.id, None)
        async with self._lock:
            market = self._markets.get(client.is_testnet)
            if market is not None:
                market.clients.pop(client.id, None)
                if not market.clients:
                    del self._markets[client.is_testnet]
                    await market.stream.stop()
            ctx = self._accounts.get(client.account_id)
            if ctx is not None:
                ctx.clients.pop(client.id, None)
                if not ctx.clients:
                    del self._accounts[client.account_id]
                    await self._stop_account(ctx)

    async def _stop_account(self, ctx: _AccountContext) -> None:
        await ctx.stream.stop()
        await ctx.stream.close_listen_key()

    async def disconnect_account(self, account_id: str, code: int = CLOSE_GOING_AWAY, reason: str = "") -> None:
        """Drop every client of an account (key changed / deactivated / deleted)."""
        async with self._lock:
            ctx = self._accounts.pop(account_id, None)
            if ctx is None:
                return
            for c in list(ctx.clients.values()):
                c.close(code, reason)
            ctx.clients.clear()
            await self._stop_account(ctx)
            for is_testnet, market in list(self._markets.items()):
                for cid in [cid for cid, c in market.clients.items() if c.account_id == account_id]:
                    del market.clients[cid]
                if not market.clients:
                    del self._markets[is_testnet]
                    await market.stream.stop()

    async def resync_client(self, client: HubClient) -> None:
        loop = asyncio.get_running_loop()
        last = self._last_resync.get(client.id)
        if last is not None and loop.time() - last < RESYNC_MIN_INTERVAL:
            client.push_event(error_message(None, "resync quá nhanh, vui lòng thử lại sau"))
            return
        self._last_resync[client.id] = loop.time()
        ctx = self._accounts.get(client.account_id)
        if ctx is not None:
            await self._send_snapshot(ctx, [client], "resync")

    async def _send_snapshot(self, ctx: _AccountContext, clients: list[HubClient], reason: str) -> None:
        if not clients:
            return
        try:
            snapshot = await build_snapshot(ctx.client, ctx.account_id, ctx.is_testnet, reason)
        except BinanceError as exc:
            code = getattr(exc, "code", None)
            for c in clients:
                c.push_event(error_message(code, exc.user_message))
            return
        except Exception as exc:
            log.warning("snapshot failed: %s", type(exc).__name__)
            for c in clients:
                c.push_event(error_message(None, "Không thể tải snapshot tài khoản"))
            return
        for c in clients:
            if not c.closed:
                c.push_snapshot(snapshot)

    async def shutdown(self) -> None:
        async with self._lock:
            self._closed = True
            accounts, self._accounts = list(self._accounts.values()), {}
            markets, self._markets = list(self._markets.values()), {}
            for ctx in accounts:
                for c in list(ctx.clients.values()):
                    c.close(CLOSE_GOING_AWAY, "server_shutdown")
            for market in markets:
                for c in list(market.clients.values()):
                    c.close(CLOSE_GOING_AWAY, "server_shutdown")
            for ctx in accounts:
                with contextlib.suppress(Exception):
                    await self._stop_account(ctx)
            for market in markets:
                with contextlib.suppress(Exception):
                    await market.stream.stop()
