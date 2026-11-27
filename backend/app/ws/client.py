import asyncio
import itertools
import time
from collections import deque
from typing import Any

_ids = itertools.count(1)

CLOSE_UNAUTHORIZED = 4401
CLOSE_FORBIDDEN = 4403
CLOSE_NOT_FOUND = 4404
CLOSE_TOO_SLOW = 1013  # "try again later": the client reconnects and gets a fresh snapshot
CLOSE_GOING_AWAY = 1001


def now_ms() -> int:
    return int(time.time() * 1000)


class HubClient:
    """One frontend websocket as seen by the hub.

    Delivery rules (so a slow consumer can never block the hub or grow memory):
      * ``snapshot`` - single slot, always delivered first; a newer one replaces an unsent older one.
      * ``events`` (account/order updates, status) - bounded FIFO; overflowing it disconnects the client.
      * ``mark_price`` - latest-wins slot, merged per symbol, so a slow client just sees fewer ticks.
    """

    def __init__(self, account_id: str, is_testnet: bool, *, queue_size: int = 256, symbols: set[str] | None = None):
        self.id = next(_ids)
        self.account_id = account_id
        self.is_testnet = is_testnet
        self.symbols = symbols  # None = every symbol
        self._events: deque[dict[str, Any]] = deque()
        self._queue_size = queue_size
        self._snapshot: dict[str, Any] | None = None
        self._marks: dict[str, dict[str, Any]] = {}
        self._wake = asyncio.Event()
        self.closed = False
        self.close_code = CLOSE_GOING_AWAY
        self.close_reason = ""
        self.dropped_marks = 0

    # --- producers (hub side, never block) ----------------------------------

    def push_snapshot(self, message: dict[str, Any]) -> None:
        self._snapshot = message
        self._wake.set()

    def push_event(self, message: dict[str, Any]) -> bool:
        if self.closed:
            return False
        if len(self._events) >= self._queue_size:
            self.close(CLOSE_TOO_SLOW, "client too slow")
            return False
        self._events.append(message)
        self._wake.set()
        return True

    def push_marks(self, items: list[dict[str, Any]]) -> None:
        if self.closed:
            return
        for item in items:
            if self.symbols is None or item["symbol"] in self.symbols:
                self._marks[item["symbol"]] = item
        if self._marks:
            self._wake.set()

    def set_symbols(self, symbols: set[str] | None) -> None:
        self.symbols = symbols
        if symbols is not None:
            self._marks = {s: m for s, m in self._marks.items() if s in symbols}

    def close(self, code: int = CLOSE_GOING_AWAY, reason: str = "", *, drain: bool = False) -> None:
        """Stop accepting messages. With ``drain`` already-queued events are still delivered first."""
        if self.closed:
            return
        self.closed = True
        self.close_code = code
        self.close_reason = reason
        if not drain:
            self._events.clear()
        self._marks.clear()
        self._snapshot = None
        self._wake.set()

    # --- consumer (websocket writer) ----------------------------------------

    async def get(self, heartbeat_seconds: float) -> dict[str, Any] | None:
        """Next message to send; a ``ping`` after ``heartbeat_seconds`` idle; None once closed."""
        while True:
            if self.closed:
                return self._events.popleft() if self._events else None
            if self._snapshot is not None:
                message, self._snapshot = self._snapshot, None
                return message
            if self._events:
                return self._events.popleft()
            if self._marks:
                data, self._marks = list(self._marks.values()), {}
                return {"type": "mark_price", "ts": now_ms(), "data": data}
            self._wake.clear()
            try:
                await asyncio.wait_for(self._wake.wait(), heartbeat_seconds)
            except asyncio.TimeoutError:
                return {"type": "ping", "ts": now_ms()}
