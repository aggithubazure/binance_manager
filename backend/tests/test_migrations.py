import os
import subprocess
import sys
from pathlib import Path

import sqlalchemy as sa
from cryptography.fernet import Fernet

BACKEND_DIR = Path(__file__).resolve().parent.parent


def run_alembic(env_extra: dict, *args: str) -> subprocess.CompletedProcess:
    env = {**os.environ, **env_extra}
    return subprocess.run(
        [sys.executable, "-m", "alembic", *args], cwd=BACKEND_DIR, env=env, capture_output=True, text=True
    )


def test_migration_upgrade_matches_models_and_downgrades(tmp_path):
    db = tmp_path / "mig.db"
    env = {
        "SECRET_KEY": "s" * 48,
        "ENCRYPTION_MASTER_KEY": Fernet.generate_key().decode(),
        "DATABASE_URL": f"sqlite+aiosqlite:///{db}",
        "ADMIN_USERNAME": "admin",
        "ADMIN_PASSWORD": "correct-horse-battery",
    }
    up = run_alembic(env, "upgrade", "head")
    assert up.returncode == 0, up.stderr

    tables = set(sa.inspect(sa.create_engine(f"sqlite:///{db}")).get_table_names())
    assert {"users", "binance_accounts", "audit_logs", "revoked_tokens"} <= tables

    check = run_alembic(env, "check")  # fails if models drifted from the migration
    assert check.returncode == 0, check.stdout + check.stderr

    down = run_alembic(env, "downgrade", "base")
    assert down.returncode == 0, down.stderr
