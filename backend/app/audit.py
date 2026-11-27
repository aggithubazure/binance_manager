import uuid
from typing import Any

from sqlalchemy.ext.asyncio import AsyncSession

from app.models import AuditLog


def add_audit(
    session: AsyncSession,
    *,
    action: str,
    status: str,
    account_id: uuid.UUID | None = None,
    symbol: str | None = None,
    payload: dict[str, Any] | None = None,
    error_message: str | None = None,
) -> AuditLog:
    """Stage an audit row in the caller's transaction. Never pass secrets in payload."""
    entry = AuditLog(
        account_id=account_id,
        action=action,
        symbol=symbol,
        payload_json=payload,
        status=status,
        error_message=error_message,
    )
    session.add(entry)
    return entry
