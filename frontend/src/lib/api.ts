import type {
  ApiAccount,
  ApiPosition,
  Balance,
  Candle,
  ConnectionTestResult,
  ExchangeInfoResponse,
  MarketTicker,
  PlaceOrderResult,
  PnlHistory,
  SymbolConfig,
} from "./types";

// Empty (default) = same-origin: requests go to /api/* and /ws/* on the page's own host, proxied to the backend by next.config rewrites.
export const API_URL = (process.env.NEXT_PUBLIC_API_URL ?? "").replace(/\/+$/, "");

export function wsBaseUrl(): string {
  const configured = process.env.NEXT_PUBLIC_WS_URL;
  if (configured) return configured.replace(/\/+$/, "");
  if (API_URL) return API_URL.replace(/^http/, "ws");
  return `${location.protocol === "https:" ? "wss" : "ws"}://${location.host}`;
}

/* ---------- errors ---------- */

export class ApiError extends Error {
  status: number;
  code: string | number | null;
  binanceMsg: string | null;
  constructor(status: number, detail: string, code: string | number | null = null, binanceMsg: string | null = null) {
    super(detail);
    this.name = "ApiError";
    this.status = status;
    this.code = code;
    this.binanceMsg = binanceMsg;
  }
}

/** `detail` is a string for our own errors but a list of objects for FastAPI request validation. */
function parseDetail(detail: unknown, fallback: string): string {
  if (typeof detail === "string") return detail;
  if (Array.isArray(detail)) {
    const parts = detail.map((d) => {
      if (typeof d === "string") return d;
      const loc = Array.isArray(d?.loc) ? d.loc.filter((x: unknown) => x !== "body" && x !== "query").join(".") : "";
      return [loc, d?.msg].filter(Boolean).join(": ");
    });
    return parts.filter(Boolean).join("; ") || fallback;
  }
  return fallback;
}

export function errorInfo(e: unknown): { title: string; msg: string } {
  if (e instanceof ApiError) {
    const code = e.code !== null && e.code !== undefined && e.code !== "" ? ` (${e.code})` : "";
    return { title: e.status === 0 ? "Lỗi kết nối" : `Lỗi${code}`, msg: e.message };
  }
  return { title: "Lỗi", msg: e instanceof Error ? e.message : String(e) };
}

/* ---------- token storage ---------- */

const REFRESH_KEY = "bm.refresh";
let accessToken: string | null = null;
let accessExp = 0; // epoch ms
let refreshing: Promise<boolean> | null = null;

type Listener = () => void;
const sessionLostListeners = new Set<Listener>();
export const onSessionLost = (fn: Listener) => {
  sessionLostListeners.add(fn);
  return () => void sessionLostListeners.delete(fn);
};

const storedRefresh = () => (typeof window === "undefined" ? null : window.localStorage.getItem(REFRESH_KEY));

function setTokens(t: { access_token: string; refresh_token: string; expires_in: number }) {
  accessToken = t.access_token;
  accessExp = Date.now() + t.expires_in * 1000;
  window.localStorage.setItem(REFRESH_KEY, t.refresh_token);
}

function clearTokens() {
  accessToken = null;
  accessExp = 0;
  if (typeof window !== "undefined") window.localStorage.removeItem(REFRESH_KEY);
}

export const hasStoredSession = () => !!storedRefresh();
export const accessTokenExpiresAt = () => accessExp;

async function raw(method: string, path: string, opts: { body?: unknown; query?: Record<string, unknown>; token?: string | null } = {}) {
  const url = new URL(API_URL + path, API_URL ? undefined : window.location.origin);
  for (const [k, v] of Object.entries(opts.query ?? {})) if (v !== undefined && v !== null && v !== "") url.searchParams.set(k, String(v));
  const headers: Record<string, string> = {};
  if (opts.body !== undefined) headers["Content-Type"] = "application/json";
  if (opts.token) headers.Authorization = `Bearer ${opts.token}`;
  let res: Response;
  try {
    res = await fetch(url, { method, headers, body: opts.body !== undefined ? JSON.stringify(opts.body) : undefined });
  } catch {
    throw new ApiError(0, "Không kết nối được tới máy chủ backend. Kiểm tra backend đang chạy và cấu hình NEXT_PUBLIC_API_URL / CORS.", "NETWORK");
  }
  if (res.status === 204) return undefined;
  const text = await res.text();
  let data: unknown = undefined;
  try {
    data = text ? JSON.parse(text) : undefined;
  } catch {
    data = undefined;
  }
  if (!res.ok) {
    const d = (data ?? {}) as { detail?: unknown; code?: string | number | null; binance_msg?: string | null };
    throw new ApiError(res.status, parseDetail(d.detail, `Lỗi máy chủ (HTTP ${res.status})`), d.code ?? null, d.binance_msg ?? null);
  }
  return data;
}

/** Single-flight refresh: concurrent 401s share one refresh call (refresh tokens rotate). */
export function refreshSession(): Promise<boolean> {
  if (refreshing) return refreshing;
  const rt = storedRefresh();
  if (!rt) return Promise.resolve(false);
  refreshing = (async () => {
    try {
      setTokens((await raw("POST", "/api/auth/refresh", { body: { refresh_token: rt } })) as never);
      return true;
    } catch (e) {
      if (e instanceof ApiError && e.status !== 0) {
        clearTokens();
        sessionLostListeners.forEach((fn) => fn());
      }
      return false;
    } finally {
      refreshing = null;
    }
  })();
  return refreshing;
}

/** Current access token, refreshed first if it is about to expire. */
export async function getAccessToken(): Promise<string | null> {
  if (!accessToken || accessExp - Date.now() < 15_000) {
    if (!(await refreshSession())) return accessToken && accessExp > Date.now() ? accessToken : null;
  }
  return accessToken;
}

/** Current access token after a forced refresh (used to renew a live WebSocket session). */
export async function forceRefreshToken(): Promise<string | null> {
  return (await refreshSession()) ? accessToken : null;
}

export async function request<T>(method: string, path: string, opts: { body?: unknown; query?: Record<string, unknown> } = {}): Promise<T> {
  let token = await getAccessToken();
  try {
    return (await raw(method, path, { ...opts, token })) as T;
  } catch (e) {
    if (e instanceof ApiError && e.status === 401 && token) {
      if (await refreshSession()) {
        token = accessToken;
        return (await raw(method, path, { ...opts, token })) as T;
      }
      clearTokens();
      sessionLostListeners.forEach((fn) => fn());
    }
    throw e;
  }
}

/* ---------- auth ---------- */

export async function login(username: string, password: string) {
  setTokens((await raw("POST", "/api/auth/login", { body: { username, password } })) as never);
}

export async function logout() {
  const rt = storedRefresh();
  try {
    if (rt) await raw("POST", "/api/auth/logout", { body: { refresh_token: rt }, token: accessToken });
  } catch {
    /* best effort — the local session is dropped regardless */
  }
  clearTokens();
}

/** Restores a session after a page reload from the stored refresh token. */
export async function restoreSession(): Promise<boolean> {
  if (!storedRefresh()) return false;
  return refreshSession();
}

export const me = () => request<{ username: string; role: string }>("GET", "/api/auth/me");

/* ---------- accounts / exchange info / market ---------- */

export interface AccountInput {
  label?: string;
  is_active?: boolean;
  api_key?: string;
  api_secret?: string;
  is_testnet?: boolean;
}

export const accountsApi = {
  list: () => request<ApiAccount[]>("GET", "/api/accounts"),
  create: (b: AccountInput & { label: string; api_key: string; api_secret: string }) => request<ApiAccount>("POST", "/api/accounts", { body: b }),
  update: (id: string, b: AccountInput) => request<ApiAccount>("PUT", `/api/accounts/${id}`, { body: b }),
  remove: (id: string) => request<void>("DELETE", `/api/accounts/${id}`),
  test: (id: string) => request<ConnectionTestResult>("POST", `/api/accounts/${id}/test`),
};

export const exchangeInfo = (testnet: boolean) =>
  request<ExchangeInfoResponse>("GET", "/api/exchange-info", { query: { testnet, trading_only: true } });

export const marketApi = {
  ticker: (symbol: string, testnet: boolean) => request<MarketTicker>("GET", "/api/market/ticker", { query: { symbol, testnet } }),
  klines: (symbol: string, interval: string, testnet: boolean, limit = 150) =>
    request<Candle[]>("GET", "/api/market/klines", { query: { symbol, interval, limit, testnet } }),
};

/* ---------- futures ---------- */

export type TpSlSpec = { stop_price: string; working_type: string };

export interface OrderBody {
  symbol: string;
  side: "BUY" | "SELL";
  type: string;
  quantity?: string;
  quote_amount?: string;
  price?: string;
  stop_price?: string;
  time_in_force?: string;
  reduce_only?: boolean;
  position_side?: string;
  close_position?: boolean;
  working_type?: string;
  activation_price?: string;
  callback_rate?: string;
  take_profit?: TpSlSpec;
  stop_loss?: TpSlSpec;
}

const f = (id: string) => `/api/futures/${id}`;

export const futuresApi = {
  balance: (id: string) => request<Balance>("GET", `${f(id)}/balance`),
  positions: (id: string) => request<ApiPosition[]>("GET", `${f(id)}/positions`),
  openOrders: (id: string) => request<Record<string, unknown>[]>("GET", `${f(id)}/open-orders`),
  positionMode: (id: string) => request<{ dual_side_position: boolean }>("GET", `${f(id)}/position-mode`),
  symbolConfig: (id: string, symbol: string) => request<SymbolConfig>("GET", `${f(id)}/symbol-config`, { query: { symbol } }),
  pnlHistory: (id: string, days: number) =>
    request<PnlHistory>("GET", `${f(id)}/pnl-history`, { query: { days, tz_offset_minutes: -new Date().getTimezoneOffset() } }),
  historyOrders: (id: string, symbol: string, limit = 100) =>
    request<Record<string, unknown>[]>("GET", `${f(id)}/history/orders`, { query: { symbol, limit } }),
  historyTrades: (id: string, symbol: string, days = 7, limit = 200) =>
    request<Record<string, unknown>[]>("GET", `${f(id)}/history/trades`, { query: { symbol, days, limit } }),
  historyFunding: (id: string, days: number) => request<Record<string, unknown>[]>("GET", `${f(id)}/history/funding`, { query: { days } }),

  setLeverage: (id: string, symbol: string, leverage: number) => request("POST", `${f(id)}/leverage`, { body: { symbol, leverage } }),
  setMarginType: (id: string, symbol: string, margin_type: "ISOLATED" | "CROSSED") =>
    request("POST", `${f(id)}/margin-type`, { body: { symbol, margin_type } }),
  setPositionMode: (id: string, dual_side_position: boolean) => request("POST", `${f(id)}/position-mode`, { body: { dual_side_position } }),
  adjustMargin: (id: string, b: { symbol: string; amount: string; action: "add" | "reduce"; position_side?: string }) =>
    request("POST", `${f(id)}/position-margin`, { body: b }),

  placeOrder: (id: string, b: OrderBody) => request<PlaceOrderResult>("POST", `${f(id)}/orders`, { body: b }),
  amendOrder: (
    id: string,
    orderId: number,
    b: {
      symbol: string;
      side: "BUY" | "SELL";
      quantity?: string;
      price?: string;
      is_algo?: boolean;
      stop_price?: string;
      callback_rate?: string;
      activation_price?: string;
      working_type?: string;
    },
  ) => request("PUT", `${f(id)}/orders/${orderId}`, { body: b }),
  cancelOrder: (id: string, orderId: number, symbol: string, isAlgo = false) =>
    request("DELETE", `${f(id)}/orders/${orderId}`, { query: isAlgo ? { symbol, is_algo: true } : { symbol } }),
  cancelAll: (id: string, symbol: string) => request("DELETE", `${f(id)}/orders`, { query: { symbol } }),

  setTpSl: (
    id: string,
    b: {
      symbol: string;
      position_side?: string;
      take_profit?: TpSlSpec;
      stop_loss?: TpSlSpec;
      cancel_take_profit?: boolean;
      cancel_stop_loss?: boolean;
    },
  ) => request("POST", `${f(id)}/positions/tpsl`, { body: b }),
  closePosition: (id: string, b: { symbol: string; position_side?: string; type: "MARKET" | "LIMIT"; percent?: string; quantity?: string; price?: string }) =>
    request("POST", `${f(id)}/positions/close`, { body: b }),
  closeAll: (id: string) => request("POST", `${f(id)}/positions/close-all`),
};
