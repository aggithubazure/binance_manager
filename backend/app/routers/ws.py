import asyncio
import contextlib
import json
import logging
import time
import uuid
from typing import Any

from fastapi import APIRouter, WebSocket, WebSocketDisconnect

from app.models import BinanceAccount, User
from app.security import TokenError, decode_token
from app.ws.client import CLOSE_FORBIDDEN, CLOSE_NOT_FOUND, CLOSE_UNAUTHORIZED, HubClient, now_ms
from app.ws.hub import error_message

log = logging.getLogger("app.ws")
router = APIRouter(tags=["websocket"])

MAX_SYMBOLS = 1000
CLOSE_INTERNAL = 1011


def _extract_token(ws: WebSocket) -> tuple[str | None, str | None]:
    """Token from `?token=` or from the `Sec-WebSocket-Protocol: bearer, <token>` subprotocol."""
    token = ws.query_params.get("token")
    if token:
        return token, None
    protocols = [p.strip() for p in ws.scope.get("subprotocols", [])]
    if len(protocols) >= 2 and protocols[0].lower() == "bearer":
        return protocols[1], "bearer"
    return None, None


async def _reject(ws: WebSocket, code: int, reason: str) -> None:
    with contextlib.suppress(Exception):
        await ws.close(code=code, reason=reason)


async def _sender(ws: WebSocket, client: HubClient, heartbeat: float) -> None:
    while True:
        message = await client.get(heartbeat)
        if message is None:
            return
        await ws.send_text(json.dumps(message, separators=(",", ":")))


def _parse_symbols(value: Any) -> set[str] | None:
    if value is None:
        return None
    if not isinstance(value, list) or len(value) > MAX_SYMBOLS or not all(isinstance(s, str) for s in value):
        raise ValueError("symbols phải là danh sách chuỗi hoặc null")
    return {s.strip().upper() for s in value if s.strip()}


async def _receiver(ws: WebSocket, client: HubClient, hub: Any, state: dict[str, Any], settings: Any) -> None:
    while True:
        try:
            text = await ws.receive_text()
        except WebSocketDisconnect:
            return
        try:
            data = json.loads(text)
            op = data.get("op")
        except (ValueError, AttributeError):
            client.push_event(error_message(None, "Tin nhắn không hợp lệ (cần JSON có trường op)"))
            continue
        if op == "ping":
            client.push_event({"type": "pong", "ts": now_ms()})
        elif op == "pong":
            continue
        elif op == "set_symbols":
            try:
                symbols = _parse_symbols(data.get("symbols"))
            except ValueError as exc:
                client.push_event(error_message(None, str(exc)))
                continue
            client.set_symbols(symbols)
            client.push_event({"type": "symbols", "symbols": sorted(symbols) if symbols is not None else None})
        elif op == "resync":
            await hub.resync_client(client)
        elif op == "auth":
            try:
                payload = decode_token(settings, str(data.get("token", "")), "access")
            except TokenError:
                client.push_event(error_message(CLOSE_UNAUTHORIZED, "Token không hợp lệ hoặc đã hết hạn"))
                continue
            if payload.get("sub") != state["sub"]:
                client.push_event(error_message(CLOSE_UNAUTHORIZED, "Token thuộc người dùng khác"))
                continue
            state["exp"] = float(payload["exp"])
            state["changed"].set()
            client.push_event({"type": "auth_ok", "ts": now_ms(), "expires_at": int(state["exp"])})
        else:
            client.push_event(error_message(None, f"Lệnh không được hỗ trợ: {op}"))


async def _expiry_watch(client: HubClient, state: dict[str, Any]) -> None:
    """Close the socket when the access token expires, unless the client refreshes it with `auth`."""
    while True:
        remaining = state["exp"] - time.time()
        if remaining <= 0:
            client.push_event(error_message(CLOSE_UNAUTHORIZED, "Token đã hết hạn"))
            client.close(CLOSE_UNAUTHORIZED, "token_expired", drain=True)
            return
        state["changed"].clear()
        with contextlib.suppress(asyncio.TimeoutError):
            await asyncio.wait_for(state["changed"].wait(), remaining)


@router.websocket("/ws/futures/{account_id}")
async def futures_ws(websocket: WebSocket, account_id: str) -> None:
    app_state = websocket.app.state
    settings = app_state.settings
    token, subprotocol = _extract_token(websocket)
    # Accept first so the browser can read our custom close code (a handshake rejection is opaque).
    await websocket.accept(subprotocol=subprotocol)

    if not token:
        return await _reject(websocket, CLOSE_UNAUTHORIZED, "missing_token")
    try:
        payload = decode_token(settings, token, "access")
        user_id = int(payload["sub"])
    except (TokenError, ValueError, KeyError):
        return await _reject(websocket, CLOSE_UNAUTHORIZED, "invalid_token")
    try:
        account_uuid = uuid.UUID(account_id)
    except ValueError:
        return await _reject(websocket, CLOSE_NOT_FOUND, "account_not_found")

    async with app_state.sessionmaker() as session:
        user = await session.get(User, user_id)
        account = await session.get(BinanceAccount, account_uuid) if user is not None else None
    if user is None:
        return await _reject(websocket, CLOSE_UNAUTHORIZED, "invalid_token")
    if account is None:
        return await _reject(websocket, CLOSE_NOT_FOUND, "account_not_found")
    if not account.is_active:
        return await _reject(websocket, CLOSE_FORBIDDEN, "account_inactive")

    hub = app_state.hub
    client = HubClient(str(account.id), account.is_testnet, queue_size=settings.ws_client_queue_size)
    try:
        await hub.attach(client, account)
    except Exception as exc:
        log.warning("ws attach failed: %s", type(exc).__name__)
        await hub.detach(client)
        return await _reject(websocket, CLOSE_INTERNAL, "internal_error")

    state = {"sub": payload["sub"], "exp": float(payload["exp"]), "changed": asyncio.Event()}
    tasks = [
        asyncio.create_task(_sender(websocket, client, settings.ws_heartbeat_seconds)),
        asyncio.create_task(_receiver(websocket, client, hub, state, settings)),
        asyncio.create_task(_expiry_watch(client, state)),
    ]
    try:
        await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
    finally:
        # Shielded: a cancelled handler (server shutdown) must still release its hub registration.
        await asyncio.shield(_cleanup(websocket, hub, client, tasks))


async def _cleanup(websocket: WebSocket, hub: Any, client: HubClient, tasks: list[asyncio.Task]) -> None:
    for t in tasks:
        t.cancel()
    await asyncio.gather(*tasks, return_exceptions=True)
    await hub.detach(client)
    await _reject(websocket, client.close_code, client.close_reason)
