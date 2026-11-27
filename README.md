# Binance Manager

Binance USDⓈ-M Futures management app.

- `frontend/` — Next.js UI (currently mock data; wired to the API in phase 4)
- `backend/` — FastAPI + SQLAlchemy (async) + Alembic + PostgreSQL
- `docker-compose.yml` — backend + PostgreSQL

## Status

Phase 1 (done): admin auth (JWT access/refresh), Fernet-encrypted Binance credentials, accounts CRUD + test connection, audit logs.

Phase 2 (done): Binance Futures REST client, exchangeInfo cache + precision rules, balance / PnL history / orders / positions / TP-SL / close endpoints. Next: phase 3 (WebSocket hub), phase 4 (frontend wiring).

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

## API (phase 2 — Binance Futures)

All routes live under `/api/futures/{account_id}` (account UUID from `/api/accounts`), require JWT, and use the account's own key and its mainnet/testnet host. Write routes need `is_active=true` (otherwise `409`). Orders, TP/SL changes, closes, cancels and account settings are written to `audit_logs` (success **and** failure); credentials and signatures never appear in payloads.

| Method | Path | Notes |
| --- | --- | --- |
| GET | `/balance` | wallet, margin balance, available, unrealized PnL, margin ratio (%) |
| GET | `/pnl-history?days=30&tz_offset_minutes=0&symbol=` | `/fapi/v1/income` (REALIZED_PNL, FUNDING_FEE, COMMISSION) summed per local day, zero-filled, with cumulative net + totals (chart / PnL calendar) |
| GET | `/positions` | `positionAmt != 0`, with attached TP/SL (closePosition TAKE_PROFIT_MARKET / STOP_MARKET) |
| GET | `/open-orders?symbol=` | raw Binance open orders |
| GET/POST | `/position-mode` | one-way / hedge (`dual_side_position`); `-4059` = no change |
| POST | `/leverage`, `/margin-type`, `/position-margin` | `margin_type` ISOLATED/CROSSED (`-4046` = no change); margin `action` add/reduce |
| POST | `/orders` | LIMIT, MARKET, STOP, STOP_MARKET, TAKE_PROFIT, TAKE_PROFIT_MARKET, TRAILING_STOP_MARKET; `quantity` **or** `quote_amount` (USDT → coin); `reduce_only`, `position_side`, `close_position`, `working_type`; optional `take_profit` / `stop_loss` `{stop_price, working_type}` sent as `closePosition` conditional orders after the main order (a failing leg is reported in `*_error`, the main order still stands) |
| PUT | `/orders/{order_id}` | modify LIMIT order (`PUT /fapi/v1/order`): `{symbol, side, quantity, price}` |
| DELETE | `/orders/{order_id}?symbol=` , `/orders?symbol=` | cancel one / cancel all of a symbol |
| POST | `/positions/tpsl` | cancels the position's existing closePosition TP/SL of the kinds being replaced, then places new ones; `cancel_take_profit` / `cancel_stop_loss` remove without replacing; `position_side` required in hedge mode when both sides are open |
| POST | `/positions/close` | `{symbol, type: MARKET\|LIMIT, percent, price}` — reduce-only (not sent in hedge mode, where `positionSide` bounds the order) |
| POST | `/positions/close-all` | market-closes every open position; returns `{total, closed, failed, results[]}` |

Exchange rules (`/api/exchange-info`, JWT): `GET ?testnet=&trading_only=`, `GET /{symbol}`, `POST /refresh`. Rules are loaded from `/fapi/v1/exchangeInfo` at startup (`EXCHANGE_INFO_LOAD_ON_STARTUP`), refreshed every `EXCHANGE_INFO_REFRESH_SECONDS` (0 disables) and lazily on first use / unknown symbol. Prices are rounded **down** to `tickSize`, quantities to `stepSize` (`Decimal`, never float), then `minPrice/maxPrice`, `minQty/maxQty` (market lot size for market-type orders) and `minNotional` are checked locally before anything is sent.

### Errors

```json
{"detail": "Ký quỹ (margin) không đủ để thực hiện lệnh.", "code": -2019, "binance_msg": "Margin is insufficient."}
```

- Binance errors → `400` (`429` for rate limits/IP bans, `502` for 5xx) with a Vietnamese `detail` from a translation table (`app/binance/errors.py`), the Binance `code` and the raw `binance_msg`.
- Local pre-flight validation (precision, min qty/notional, TP/SL on the wrong side of price, no position, unknown symbol) → `422` with `{detail, code}` where `code` is a string such as `NOTIONAL_TOO_LOW`; nothing is sent to Binance.
- Network failures → `502` / `504` (timeout). `-1021` (clock skew) triggers a time resync and one transparent retry.
- Requests go through one shared pooled `httpx.AsyncClient` (`BINANCE_MAX_CONNECTIONS`), signed with HMAC-SHA256 (`BINANCE_RECV_WINDOW_MS`).
