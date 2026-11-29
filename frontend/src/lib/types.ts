export type Side = "long" | "short";
export type MarginMode = "Cross" | "Isolated";
export type View = "terminal" | "dashboard" | "history" | "admin";
export type PositionSide = "BOTH" | "LONG" | "SHORT";

/* ---------- Backend (REST) shapes ---------- */

export interface ApiAccount {
  id: string; // UUID
  label: string;
  api_key: string; // masked, e.g. vmPU...8k9L — the secret is never returned
  is_testnet: boolean;
  is_active: boolean;
  last_verified_at: string | null;
  created_at: string;
}

export interface ConnectionTestResult {
  ok: boolean;
  can_trade: boolean;
  message: string;
  binance_code: number | null;
  last_verified_at: string | null;
}

export interface SymbolRules {
  symbol: string;
  status: string;
  contract_type: string;
  base_asset: string;
  quote_asset: string;
  price_precision: number;
  quantity_precision: number;
  tick_size: string;
  step_size: string;
  min_qty: string;
  min_notional: string;
}

export interface ExchangeInfoResponse {
  testnet: boolean;
  loaded_at: string | null;
  count: number;
  symbols: SymbolRules[];
}

export interface AssetBalance {
  asset: string;
  wallet_balance: number;
  available_balance: number;
  unrealized_pnl: number;
  margin_balance: number;
}

export interface Balance {
  wallet_balance: number;
  margin_balance: number;
  available_balance: number;
  unrealized_pnl: number;
  maint_margin: number;
  initial_margin: number;
  margin_ratio: number;
  can_trade: boolean;
  assets: AssetBalance[];
}

export interface AttachedOrder {
  order_id: number;
  type: string;
  stop_price: number;
  working_type: string | null;
}

export interface ApiPosition {
  symbol: string;
  side: "LONG" | "SHORT";
  position_side: PositionSide;
  size: number;
  position_amt: number;
  entry_price: number;
  mark_price: number;
  liquidation_price: number;
  leverage: number;
  margin_type: string;
  unrealized_pnl: number;
  roe_percent: number;
  notional: number;
  isolated_margin: number;
  take_profit: AttachedOrder | null;
  stop_loss: AttachedOrder | null;
}

export interface PnlDay {
  date: string;
  realized_pnl: number;
  funding_fee: number;
  commission: number;
  net: number;
  cumulative_net: number;
  trades: number;
}

export interface PnlHistory {
  start_date: string;
  end_date: string;
  days: PnlDay[];
  totals: {
    realized_pnl: number;
    funding_fee: number;
    commission: number;
    net: number;
    trades: number;
    profitable_days: number;
    losing_days: number;
  };
}

export interface MarketTicker {
  symbol: string;
  last_price: number;
  open_price: number;
  high_price: number;
  low_price: number;
  price_change_percent: number;
  volume: number;
  quote_volume: number;
}

export interface Candle {
  t: number;
  o: number;
  h: number;
  l: number;
  c: number;
  v: number;
}

export interface SymbolConfig {
  symbol: string;
  leverage: number | null;
  margin_type: string | null;
}

export interface PlaceOrderResult {
  order: Record<string, unknown>;
  normalized: Record<string, string | null>;
  take_profit?: Record<string, unknown> | null;
  stop_loss?: Record<string, unknown> | null;
  take_profit_error?: { detail?: string; message?: string; code?: number | string | null } | null;
  stop_loss_error?: { detail?: string; message?: string; code?: number | string | null } | null;
}

/** TP/SL waiting for an entry order to fill; placed as closePosition conditionals once the fill arrives. */
export interface PendingTpSl {
  acct: string;
  orderId: number;
  sym: string;
  side: "buy" | "sell";
  positionSide: PositionSide;
  tp: number; // 0 = none
  sl: number;
  workingType: "MARK_PRICE" | "CONTRACT_PRICE";
  at: number; // creation time (ms)
}

/* ---------- UI models ---------- */

export interface Mark {
  mark: number;
  index: number;
  fund: number;
  next: number;
}

export interface TpSl {
  orderId: number;
  type: string;
  price: number;
  workingType: string;
}

export interface Position {
  id: string; // `${symbol}:${positionSide}`
  sym: string;
  side: Side;
  positionSide: PositionSide;
  lev: number;
  mode: MarginMode;
  size: number;
  entry: number;
  mark: number; // last REST/WS-snapshot mark; the live mark lives in store.marks
  liq: number;
  upnl: number;
  isoMargin: number;
  tp: TpSl | null;
  sl: TpSl | null;
}

export interface Order {
  id: number;
  t: number;
  ut: number;
  sym: string;
  type: string; // Binance order type (LIMIT, STOP_MARKET, ...)
  side: "buy" | "sell";
  price: number;
  stop: number;
  amt: number;
  filled: number;
  reduce: boolean;
  closePosition: boolean;
  positionSide: PositionSide;
  workingType: string;
  tif: string;
  callback: number;
  activation: number;
  status: string;
  /** Algo (conditional) order: `id` is the algoId, cancelled/amended through the Algo Order API. */
  isAlgo?: boolean;
}

export interface ToastItem {
  id: number;
  type: "ok" | "er" | "in";
  title: string;
  msg?: string;
  /** auto-dismiss delay (ms); default 4400 */
  ms?: number;
}

export type WsState = "idle" | "connecting" | "live" | "reconnecting" | "failed";
