# Binance Manager

Binance USDⓈ-M Futures management app.

- `frontend/` — Next.js UI (currently mock data; wired to the API in phase 4)
- `backend/` — FastAPI + SQLAlchemy (async) + Alembic + PostgreSQL
- `docker-compose.yml` — backend + PostgreSQL

## Status

Phase 1 (done): admin auth (JWT access/refresh), Fernet-encrypted Binance credentials, accounts CRUD + test connection, audit logs.

## Run with Docker

```bash
cp backend/.env.example backend/.env
# edit backend/.env: set SECRET_KEY, ENCRYPTION_MASTER_KEY, ADMIN_PASSWORD
docker compose up --build
```

API on http://localhost:8000 (docs at `/docs`). Migrations run automatically on start; the admin user is seeded from `ADMIN_USERNAME`/`ADMIN_PASSWORD` if absent.

Generate keys:

```bash
python -c "import secrets; print(secrets.token_urlsafe(48))"                                    # SECRET_KEY
python -c "from cryptography.fernet import Fernet; print(Fernet.generate_key().decode())"       # ENCRYPTION_MASTER_KEY
```

Back up `ENCRYPTION_MASTER_KEY`: without it stored API keys cannot be decrypted.

## Run backend locally / tests

```bash
cd backend
python -m venv .venv && .venv/Scripts/activate    # Linux/macOS: source .venv/bin/activate
pip install -r requirements-dev.txt
pytest                                            # uses SQLite (aiosqlite), no external services
alembic upgrade head
uvicorn app.main:create_app --factory --reload
```

## API (phase 1)

| Method | Path | Notes |
| --- | --- | --- |
| POST | `/api/auth/login` | `{username, password}` → access + refresh tokens |
| POST | `/api/auth/refresh` | rotates refresh token (old one revoked) |
| POST | `/api/auth/logout` | revokes the given refresh token |
| GET | `/api/auth/me` | current user |
| GET/POST | `/api/accounts` | API key masked (`vmPU...8k9L`); secret is never returned |
| PUT/DELETE | `/api/accounts/{id}` | label / is_active / rotate keys (key+secret together) |
| POST | `/api/accounts/{id}/test` | signed `GET /fapi/v2/account`, checks `canTrade` |

All endpoints except login/refresh/logout and `/api/health` require `Authorization: Bearer <access_token>`.
