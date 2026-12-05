# Binance Manager

Binance USDⓈ-M Futures management app.

- `frontend/` — Next.js UI wired to the backend REST API + WebSocket hub (no mock data)
- `backend/` — FastAPI + SQLAlchemy (async) + Alembic + PostgreSQL
- `docker-compose.yml` — frontend + backend + PostgreSQL

## Status

Phase 1 (done): admin auth (JWT access/refresh), Fernet-encrypted Binance credentials, accounts CRUD + test connection, audit logs.

Phase 2 (done): Binance Futures REST client, exchangeInfo cache + precision rules, balance / PnL history / orders / positions / TP-SL / close endpoints.

Phase 3 (done): WebSocket hub `/ws/futures/{account_id}` (mark price + funding, user data stream fan-out, snapshots, auto-reconnect).

Phase 4 (done): frontend wired to REST + WS (see [Frontend (phase 4)](#frontend-phase-4)).

## Run with Docker

```bash
cp backend/.env.example backend/.env
# edit backend/.env: set SECRET_KEY, ENCRYPTION_MASTER_KEY, ADMIN_PASSWORD
docker compose up --build
```

UI on http://localhost:3000 (log in with `ADMIN_USERNAME`/`ADMIN_PASSWORD`), API docs on http://localhost:8000/docs (published on 127.0.0.1 only). Migrations run automatically on start; the admin user is seeded from `ADMIN_USERNAME`/`ADMIN_PASSWORD` if absent.

**Same-origin by default.** The browser only talks to the frontend (`:3000`): `next.config.mjs` proxies `/api/*` and `/ws/*` (including the WebSocket upgrade) to the backend (`BACKEND_INTERNAL_URL`, `http://backend:8000` in compose). So you expose **one** hostname/port, there is no CORS involved and `NEXT_PUBLIC_API_URL` / `NEXT_PUBLIC_WS_URL` stay empty. `CORS_ORIGINS` is only needed if you bypass the proxy (see below).

### Public access with Cloudflare Tunnel

Do not point the tunnel at the backend directly and do not leave `NEXT_PUBLIC_API_URL=http://localhost:8000` (that makes the visitor's browser call *its own* localhost). Point one hostname at the frontend:

```yaml
# ~/.cloudflared/config.yml  (cloudflared on the same machine as the app)
tunnel: <TUNNEL_ID>
credentials-file: /path/to/<TUNNEL_ID>.json
ingress:
  - hostname: app.example.com
    service: http://localhost:3000
  - service: http_status:404
```

(`cloudflared` inside the compose network: use `service: http://frontend:3000`.) WebSockets work through Cloudflare Tunnel out of the box, and the page becomes `https` so the client automatically uses `wss://app.example.com/ws/...`.

Optional two-hostname setup (UI + API on separate hostnames): build the frontend with `NEXT_PUBLIC_API_URL=https://api.example.com` (WS URL derives from it, or set `NEXT_PUBLIC_WS_URL=wss://api.example.com`), add a second ingress rule `api.example.com -> http://localhost:8000`, and set `CORS_ORIGINS=https://app.example.com` in `backend/.env`. These values are baked at `next build`, so rebuild after changing them.

**Security before going public:** change `ADMIN_PASSWORD` (never keep a demo password), use long random `SECRET_KEY`/`ENCRYPTION_MASTER_KEY`, and put Cloudflare Access (Zero Trust) in front of the hostname before adding mainnet keys. The app has JWT auth but no login rate limiting.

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
| GET | `/open-orders?symbol=` | Binance open orders **plus** open algo (conditional) orders (`isAlgo`, `algoId`) |
| GET/POST | `/position-mode` | one-way / hedge (`dual_side_position`); `-4059` = no change |
| POST | `/leverage`, `/margin-type`, `/position-margin` | `margin_type` ISOLATED/CROSSED (`-4046` = no change); margin `action` add/reduce |
| POST | `/orders` | LIMIT, MARKET, STOP, STOP_MARKET, TAKE_PROFIT, TAKE_PROFIT_MARKET, TRAILING_STOP_MARKET; `quantity` **or** `quote_amount` (USDT → coin); `reduce_only`, `position_side`, `close_position`, `working_type`; optional `take_profit` / `stop_loss` `{stop_price, working_type}` sent as `closePosition` conditional orders after the main order (a failing leg is reported in `*_error`, the main order still stands) |
| PUT | `/orders/{order_id}` | modify LIMIT order (`PUT /fapi/v1/order`): `{symbol, side, quantity, price}` |
| DELETE | `/orders/{order_id}?symbol=` , `/orders?symbol=` | cancel one / cancel all of a symbol |
| POST | `/positions/tpsl` | cancels the position's existing closePosition TP/SL of the kinds being replaced, then places new ones; `cancel_take_profit` / `cancel_stop_loss` remove without replacing; `position_side` required in hedge mode when both sides are open |
| POST | `/positions/close` | `{symbol, type: MARKET\|LIMIT, percent \| quantity, price}` — reduce-only (not sent in hedge mode, where `positionSide` bounds the order). `quantity` (coin) takes precedence over `percent`, is floored to stepSize and rejected with `CLOSE_QTY_TOO_HIGH` if above the position size |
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

### TP/SL behaviour

- `POST /orders` with `take_profit` / `stop_loss` places the entry, then closePosition conditionals. A failed leg does **not** fail the entry: it comes back as `take_profit_error` / `stop_loss_error` = `{code, message, detail}` (`detail` == `message`, so clients can read `detail` like every other error).
- Binance only accepts closePosition TP/SL once a position exists, and TP/SL cannot be attached to a resting order. The web terminal therefore keeps TP/SL for unfilled entries (Limit/Stop with a rejected leg, Stop Market, Trailing) in `localStorage` (`term.pendingTpsl`, shown as a "TP/SL chờ" chip on the order) and sends `POST /positions/tpsl` when the WS reports the order filled. It only works while a tab is open; entries whose order vanished without a fill are dropped with a notice. The same box is editable from *Modify Order*.
- TP/SL is not available together with Reduce-Only, and the backend rejects it for Stop Market / Take-Profit-Market / Trailing entries (`422`).

### Conditional orders = Algo Order API (Mainnet since the 2025 migration)

Binance USDⓈ-M moved **every** conditional order type (`STOP`, `STOP_MARKET`, `TAKE_PROFIT`, `TAKE_PROFIT_MARKET`, `TRAILING_STOP_MARKET`) to the Algo Order API; `POST /fapi/v1/order` answers `-4120` ("use the Algo Order API"). The backend therefore routes them as follows (`app/binance/algo.py`, `app/futures/service.py`):

| Action | Binance endpoint |
| --- | --- |
| place conditional order (incl. attached TP/SL, `/positions/tpsl`, Stop/Trailing from the terminal) | `POST /fapi/v1/algoOrder` with `algoType=CONDITIONAL`; `stopPrice → triggerPrice`, `activationPrice → activatePrice`, `newClientOrderId → clientAlgoId` |
| list | `GET /fapi/v1/openOrders` **+** `GET /fapi/v1/openAlgoOrders`, merged. Algo rows have `isAlgo: true`, `algoId`, and `orderId == algoId`; positions' TP/SL come from the algo rows |
| cancel one | `DELETE /fapi/v1/algoOrder` (`DELETE /orders/{id}?symbol=…&is_algo=true`) |
| cancel all of a symbol | `DELETE /fapi/v1/allOpenOrders` **and** `DELETE /fapi/v1/algoOpenOrders` (response: regular result + `algo`) |
| modify (`PUT /orders/{id}` with `is_algo: true`, optional `stop_price`, `price`, `quantity`, `callback_rate`, `activation_price`, `working_type`) | algo orders cannot be amended: `GET algoOrder` → **cancel** (a duplicate closePosition order would be rejected with `-4130`) → place the new one. If the re-place fails the old order is re-placed (`422`, `code: ALGO_REPLACE_FAILED`, `detail` says whether it was restored) |
| `/positions/tpsl` | lists open algo orders of the symbol, cancels the old closePosition TP/SL by `algoId`, places the new ones via `algoOrder` |

WebSocket: `ALGO_UPDATE` is normalized to `{"type":"algo_update","event_time","execution_type":"NEW|TRIGGERING|TRIGGERED|FINISHED|CANCELED|REJECTED|EXPIRED","final":bool,"triggered_order_id","reason","order":{…same shape as order_update, "is_algo":true,"algo_id"}}` and `snapshot.open_orders[]` includes algo orders (`is_algo: true`). The actual fill after a trigger arrives as a regular `order_update`, so fill notifications are unchanged. The frontend upserts algo orders keyed by `(is_algo, order_id)` and removes them when `final`.

> Not verified against real Binance Mainnet/Testnet (no keys were available): request/response shapes follow the official Algo Order API docs and the connector source and are covered by respx mocks only. Testnet may behave differently.

## WebSocket hub (phase 3)

`ws://<host>/ws/futures/{account_id}` — realtime Mark Price + Funding Rate (shared market stream) and the account's user data stream (balances, positions, orders), fanned out to every connected frontend.

**Auth.** An *access* token (never the refresh token), passed as `?token=<jwt>` **or** as subprotocols: `new WebSocket(url, ["bearer", token])` (the server accepts with subprotocol `bearer`). The socket is always accepted first and then closed with an application code so the browser can read it (a handshake rejection is opaque to JS):

| Close code | Meaning |
| --- | --- |
| `4401` | missing / invalid / expired token (also sent when the token expires mid-session — see `auth` op) |
| `4403` | account is not active (also sent to live sockets when the account is deactivated) |
| `4404` | account id malformed / not found (also when the account is deleted) |
| `4502` | Binance rejected the account's API key when opening the user stream (an `error` message precedes it); do not auto-retry |
| `1013` | client too slow, its bounded queue overflowed — reconnect, you get a fresh snapshot |
| `1001` | server shutdown / credentials changed — reconnect |

Tokens in URLs may end up in proxy/access logs; prefer the subprotocol form behind a logging proxy.

**Client → server** (JSON text frames): `{"op":"ping"}` → `pong`; `{"op":"set_symbols","symbols":["BTCUSDT"]}` limits `mark_price` to those symbols (`null` = all; default all) → `symbols` ack; `{"op":"resync"}` → fresh `snapshot` (throttled to 1/s); `{"op":"auth","token":"<new access token>"}` extends the session before the current token expires (→ `auth_ok`).

**Server → client.** All messages are `{"type": ..., "ts": <ms>, ...}`; numbers are JSON numbers (floats), order ids are integers, times are epoch ms.

| `type` | Payload |
| --- | --- |
| `snapshot` | `reason` (`connect`\|`resync`), `account_id`, `balance` (same shape as `GET /balance`), `positions[]` (same shape as `GET /positions`, incl. `take_profit`/`stop_loss`), `open_orders[]` (order object below). Always the first message after connect and after every Binance reconnect (`resync`). **Replace** local state with it. |
| `mark_price` | `data[]`: `{symbol, mark_price, index_price, funding_rate, next_funding_time, event_time}`. Sent at most ~1/s per symbol; a slow client receives the latest value only (conflated). |
| `account_update` | `event_time`, `reason` (`ORDER`, `FUNDING_FEE`, `DEPOSIT`…), `balances[]` `{asset, wallet_balance, cross_wallet_balance, balance_change}`, `positions[]` `{symbol, position_side, position_amt, entry_price, break_even_price, accumulated_realized, unrealized_pnl, margin_type, isolated_wallet}`. A position with `position_amt: 0` was closed. Only changed items are included — **merge** by symbol/asset (+ `position_side`). |
| `order_update` | `event_time`, `execution_type` (`NEW`, `TRADE`, `CANCELED`, `EXPIRED`, `AMENDMENT`…), `order`: `{order_id, client_order_id, symbol, side, order_type, original_type, time_in_force, status, quantity, filled_qty, price, avg_price, stop_price, reduce_only, close_position, position_side, working_type, activation_price, callback_rate, update_time, last_filled_qty, last_filled_price, commission, commission_asset, trade_id, realized_pnl}`. Upsert by `order_id` (ignore if `update_time` is older); remove from open orders when `status` is `FILLED`/`CANCELED`/`EXPIRED`/`REJECTED`. `snapshot.open_orders[]` uses the same object without the trade fields. |
| `leverage_update` | `symbol`, `leverage` |
| `margin_call` | `cross_wallet_balance`, `positions[]` `{symbol, position_side, position_amt, margin_type, mark_price, unrealized_pnl, maint_margin_required}` |
| `status` | `stream` (`market`\|`user`), `state` (`connected`\|`reconnecting`\|`disconnected`) — Binance-side connectivity; show a "reconnecting" badge, data is resynced automatically |
| `error` | `code` (Binance code or `null`), `message` (Vietnamese) |
| `ping` / `pong` | app-level heartbeat every `WS_HEARTBEAT_SECONDS` when idle (protocol-level pings are also handled by uvicorn); `pong` answers a client `ping` |
| `symbols` / `auth_ok` | acks for `set_symbols` / `auth` (`auth_ok.expires_at` = new token expiry, epoch s) |

**How it works** (`app/ws/`): one market connection `!markPrice@arr@1s` per environment (mainnet `wss://fstream.binance.com/market/ws/!markPrice@arr@1s`, testnet `wss://stream.binancefuture.com/ws/...`) shared by all clients, opened by the first client and closed with the last; one user data stream per account (`POST /fapi/v1/listenKey`; mainnet connects to `wss://fstream.binance.com/private/ws?listenKey=...&events=ORDER_TRADE_UPDATE/ACCOUNT_UPDATE/ACCOUNT_CONFIG_UPDATE/MARGIN_CALL/ALGO_UPDATE`, testnet to the legacy `/ws/<listenKey>`; Binance retired the legacy mainnet `/ws` and `/stream` URLs on 2026-04-23, an old `.env` with the bare `wss://fstream.binance.com` is upgraded automatically; override with `WS_MARKET_URL_*` / `WS_PRIVATE_URL_*`; not verified against real Binance), `PUT` keepalive every `LISTEN_KEY_KEEPALIVE_SECONDS`=30 min, a `listenKeyExpired` event or `-1125` creates a new key, `DELETE` when the last client leaves). Both reconnect with exponential backoff + jitter (`WS_BACKOFF_BASE`..`WS_BACKOFF_MAX`, equal jitter) and the user stream resyncs every client with a fresh snapshot after each reconnect. Each client has a bounded event queue (`WS_CLIENT_QUEUE_SIZE`); marks are conflated, so one slow browser never blocks the others. Changing/deactivating/deleting an account drops its live sockets; app shutdown closes all sockets and deletes listenKeys.

## Frontend (phase 4)

Next.js 15 app in `frontend/`; all mock data was removed. Config: `frontend/.env.example` (`NEXT_PUBLIC_API_URL` empty = same-origin via rewrites to `BACKEND_INTERNAL_URL`; optional `NEXT_PUBLIC_WS_URL`).

```bash
cd frontend
cp .env.example .env.local
npm install
npm run dev        # http://localhost:3000  (proxies /api and /ws to BACKEND_INTERNAL_URL, default http://127.0.0.1:8000)
npm run lint       # tsc --noEmit
npm run build
```

- `src/lib/api.ts` — typed REST client: bearer token, single-flight refresh on 401 then retry, `ApiError{status, code, detail}`; backend `detail` (Vietnamese) + `code` are shown in toasts. Tokens live in `localStorage` (access + refresh); logout revokes the refresh token.
- `src/lib/ws.ts` — hub client: subprotocol auth, ping/pong, `set_symbols`, token renewal (`auth`), exponential-backoff reconnect on abnormal close/1013/1001, fatal handling of 4401 (logout), 4403/4404 (reload accounts), 4502 (no retry).
- `src/store/useStore.ts` — zustand store: accounts (UUID ids), exchange-info rules, balance/positions/orders from REST + WS snapshot, `order_update` upsert, `account_update` merge, realtime mark price/funding, all trading actions with per-action busy flags.
- App is guarded by a login screen; the topbar shows the WS connection state.
- **Fill notifications** (`src/lib/notify.ts`, bell icon in the topbar): every `order_update` trade event is classified from the exchange's own fields into **Entry** (opening fill), **TP** (`TAKE_PROFIT*` closing), **SL** (`STOP*`/`TRAILING_STOP_MARKET` closing), **close** (other reduce-only / position-reducing fills), **liquidation / ADL** (`autoclose-*`, `adl_autoclose`, `CALCULATED`), plus cancelled/expired and rejected orders. The toast (8 s, 15 s for liquidation) shows account, symbol, side, qty @ fill price, `≈ USDT`, realised PnL (TP/SL/close, accumulated over partial fills) and fees. Settings (per type, partial fills, sound, browser notification) are stored in `localStorage` key `term.notify`; "browser notification" asks for permission when switched on and only fires while the tab is in the background. Events are de-duplicated per `account:orderId:tradeId`, events older than 2 min (replays) and snapshot orders never notify, and orders you cancelled yourself are not announced twice. Unit tests: `npm test`.
  *Limitation:* alerts only arrive while a tab is open and the WS is connected. Notifying with the tab closed needs Web Push (VAPID keys, a service worker, a backend subscription store and a server-side listener per account) — not implemented.

Extra backend endpoints added for the UI (all JWT-protected):

| Method | Path | Notes |
| --- | --- | --- |
| GET | `/api/futures/{id}/history/orders?symbol&limit` | `allOrders`, newest first |
| GET | `/api/futures/{id}/history/trades?symbol&days(1-7)&limit` | `userTrades` (Binance allows 7 days max, per symbol) |
| GET | `/api/futures/{id}/history/funding?days(1-90)&symbol` | `FUNDING_FEE` income |
| GET | `/api/futures/{id}/symbol-config?symbol` | leverage + margin type of a symbol |
| GET | `/api/market/ticker?symbol&testnet` | 24h ticker (public data via the backend) |
| GET | `/api/market/klines?symbol&interval&limit&testnet` | `[{t,o,h,l,c,v}]` for the chart |

`GET /api/futures/{id}/balance` now also returns `assets[]` for the Dashboard wallet table.

Terminal chart: draws open orders (LIMIT/STOP/algo), position TP/SL, pending TP/SL, entry and liquidation lines, refreshed from the store (REST + WS) right after any place/modify/cancel; the last candle follows the live price and rolls over at each interval boundary; klines are polled every 3 s while the WS is not live (slower when it is); hover/touch shows a crosshair with OHLC, change % and volume.

Known limits: Binance has no cross-symbol "cancel all" (the UI cancels per symbol); order amend only supports LIMIT orders; per-position margin ratio is not shown (not computable client-side); not verified against live Binance/PostgreSQL/Docker in this repo's CI.

