import uuid

from fastapi import APIRouter, Depends, HTTPException, Response, status
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.audit import add_audit
from app.binance.client import BinanceAPIError, BinanceFuturesClient, BinanceNetworkError
from app.config import Settings
from app.db import utcnow
from app.deps import get_app_settings, get_current_user, get_secret_box, get_session
from app.models import BinanceAccount
from app.schemas import AccountCreate, AccountOut, AccountUpdate, ConnectionTestResult
from app.security import CryptoError, SecretBox, mask_api_key

router = APIRouter(prefix="/api/accounts", tags=["accounts"], dependencies=[Depends(get_current_user)])

BINANCE_HINTS = {
    -2014: "API key format is invalid.",
    -2015: "Invalid API key, IP not whitelisted, or missing Futures permission.",
    -2008: "Invalid API key.",
    -1021: "Server clock is out of sync with Binance (timestamp outside recvWindow).",
    -1022: "Invalid signature (check the API secret).",
}


def to_out(account: BinanceAccount, box: SecretBox) -> AccountOut:
    try:
        masked = mask_api_key(box.decrypt(account.api_key_encrypted))
    except CryptoError:
        masked = "<undecryptable>"
    return AccountOut(
        id=account.id,
        label=account.label,
        api_key=masked,
        is_testnet=account.is_testnet,
        is_active=account.is_active,
        last_verified_at=account.last_verified_at,
        created_at=account.created_at,
    )


async def _get_or_404(session: AsyncSession, account_id: uuid.UUID) -> BinanceAccount:
    account = await session.get(BinanceAccount, account_id)
    if account is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Account not found")
    return account


@router.get("", response_model=list[AccountOut])
async def list_accounts(
    session: AsyncSession = Depends(get_session), box: SecretBox = Depends(get_secret_box)
) -> list[AccountOut]:
    rows = (await session.execute(select(BinanceAccount).order_by(BinanceAccount.created_at))).scalars().all()
    return [to_out(a, box) for a in rows]


@router.post("", response_model=AccountOut, status_code=status.HTTP_201_CREATED)
async def create_account(
    body: AccountCreate, session: AsyncSession = Depends(get_session), box: SecretBox = Depends(get_secret_box)
) -> AccountOut:
    account = BinanceAccount(
        label=body.label,
        api_key_encrypted=box.encrypt(body.api_key),
        api_secret_encrypted=box.encrypt(body.api_secret),
        is_testnet=body.is_testnet,
        is_active=body.is_active,
    )
    session.add(account)
    await session.flush()
    add_audit(
        session,
        action="ACCOUNT_CREATE",
        status="success",
        account_id=account.id,
        payload={
            "label": account.label,
            "api_key": mask_api_key(body.api_key),
            "is_testnet": account.is_testnet,
            "is_active": account.is_active,
        },
    )
    await session.commit()
    return to_out(account, box)


@router.put("/{account_id}", response_model=AccountOut)
async def update_account(
    account_id: uuid.UUID,
    body: AccountUpdate,
    session: AsyncSession = Depends(get_session),
    box: SecretBox = Depends(get_secret_box),
) -> AccountOut:
    account = await _get_or_404(session, account_id)
    changes: dict = {}
    if body.label is not None and body.label != account.label:
        changes["label"] = {"from": account.label, "to": body.label}
        account.label = body.label
    if body.is_active is not None and body.is_active != account.is_active:
        changes["is_active"] = {"from": account.is_active, "to": body.is_active}
        account.is_active = body.is_active
    if body.api_key is not None and body.api_secret is not None:
        changes["api_key"] = {
            "from": to_out(account, box).api_key,
            "to": mask_api_key(body.api_key),
            "secret_rotated": True,
        }
        account.api_key_encrypted = box.encrypt(body.api_key)
        account.api_secret_encrypted = box.encrypt(body.api_secret)
        account.last_verified_at = None
        if body.is_testnet is not None and body.is_testnet != account.is_testnet:
            changes["is_testnet"] = {"from": account.is_testnet, "to": body.is_testnet}
            account.is_testnet = body.is_testnet
    if changes:
        add_audit(session, action="ACCOUNT_UPDATE", status="success", account_id=account.id, payload=changes)
    await session.commit()
    return to_out(account, box)


@router.delete("/{account_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_account(
    account_id: uuid.UUID, session: AsyncSession = Depends(get_session), box: SecretBox = Depends(get_secret_box)
) -> Response:
    account = await _get_or_404(session, account_id)
    add_audit(
        session,
        action="ACCOUNT_DELETE",
        status="success",
        account_id=account.id,
        payload={"label": account.label, "api_key": to_out(account, box).api_key, "is_testnet": account.is_testnet},
    )
    await session.delete(account)
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.post("/{account_id}/test", response_model=ConnectionTestResult)
async def test_connection(
    account_id: uuid.UUID,
    session: AsyncSession = Depends(get_session),
    box: SecretBox = Depends(get_secret_box),
    settings: Settings = Depends(get_app_settings),
) -> ConnectionTestResult:
    account = await _get_or_404(session, account_id)
    try:
        client = BinanceFuturesClient(
            settings.binance_base_url(account.is_testnet),
            box.decrypt(account.api_key_encrypted),
            box.decrypt(account.api_secret_encrypted),
            recv_window_ms=settings.binance_recv_window_ms,
            timeout=settings.binance_timeout_seconds,
        )
    except CryptoError as exc:
        raise HTTPException(status.HTTP_500_INTERNAL_SERVER_ERROR, str(exc))

    result: ConnectionTestResult
    try:
        info = await client.get_account()
    except BinanceAPIError as exc:
        hint = BINANCE_HINTS.get(exc.code or 0)
        message = f"{hint} (Binance: {exc.msg})" if hint else f"Binance rejected the request: {exc.msg or exc.status_code}"
        result = ConnectionTestResult(ok=False, message=message, binance_code=exc.code)
    except BinanceNetworkError as exc:
        result = ConnectionTestResult(ok=False, message=str(exc))
    else:
        can_trade = bool(info.get("canTrade")) if isinstance(info, dict) else False
        account.last_verified_at = utcnow()
        result = ConnectionTestResult(
            ok=can_trade,
            can_trade=can_trade,
            message="Connection OK" if can_trade else "API key is valid but trading is disabled (canTrade=false)",
            last_verified_at=account.last_verified_at,
        )

    add_audit(
        session,
        action="ACCOUNT_TEST",
        status="success" if result.ok else "failed",
        account_id=account.id,
        payload={"is_testnet": account.is_testnet, "can_trade": result.can_trade},
        error_message=None if result.ok else result.message,
    )
    await session.commit()
    return result
