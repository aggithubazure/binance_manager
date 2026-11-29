import type { ApiPosition, Order, Position, TpSl, AttachedOrder } from "./types";

type Raw = Record<string, unknown>;

const n = (v: unknown): number => {
  const x = typeof v === "number" ? v : parseFloat(String(v ?? ""));
  return Number.isFinite(x) ? x : 0;
};
const s = (v: unknown, d = ""): string => (v === undefined || v === null ? d : String(v));

const tpsl = (a: AttachedOrder | null): TpSl | null =>
  a ? { orderId: a.order_id, type: a.type, price: a.stop_price, workingType: a.working_type ?? "MARK_PRICE" } : null;

export const posId = (symbol: string, positionSide: string) => `${symbol}:${positionSide}`;

export function fromApiPosition(p: ApiPosition): Position {
  return {
    id: posId(p.symbol, p.position_side),
    sym: p.symbol,
    side: p.side === "LONG" ? "long" : "short",
    positionSide: p.position_side,
    lev: p.leverage,
    mode: p.margin_type === "ISOLATED" ? "Isolated" : "Cross",
    size: p.size,
    entry: p.entry_price,
    mark: p.mark_price,
    liq: p.liquidation_price,
    upnl: p.unrealized_pnl,
    isoMargin: p.isolated_margin,
    tp: tpsl(p.take_profit),
    sl: tpsl(p.stop_loss),
  };
}

/** Order object of the WebSocket hub (`snapshot.open_orders[]` and `order_update.order`). */
export function fromWsOrder(o: Raw, prev?: Order): Order {
  const ut = n(o.update_time) || Date.now();
  return {
    id: n(o.order_id),
    t: prev?.t ?? (n(o.time) || ut),
    ut,
    sym: s(o.symbol),
    type: s(o.original_type || o.order_type, "LIMIT"),
    side: s(o.side) === "BUY" ? "buy" : "sell",
    price: n(o.price),
    stop: n(o.stop_price),
    amt: n(o.quantity),
    filled: n(o.filled_qty),
    reduce: !!o.reduce_only,
    closePosition: !!o.close_position,
    positionSide: s(o.position_side, "BOTH") as Order["positionSide"],
    workingType: s(o.working_type, "CONTRACT_PRICE"),
    tif: s(o.time_in_force),
    callback: n(o.callback_rate),
    activation: n(o.activation_price),
    status: s(o.status, "NEW"),
    ...(o.is_algo ? { isAlgo: true } : {}),
  };
}

/** Raw Binance open order (REST `GET /open-orders`, camelCase) — used for the initial load before the WS snapshot. */
export function fromRestOrder(o: Raw): Order {
  return {
    id: n(o.orderId),
    t: n(o.time),
    ut: n(o.updateTime) || n(o.time),
    sym: s(o.symbol),
    type: s(o.origType || o.type, "LIMIT"),
    side: s(o.side) === "BUY" ? "buy" : "sell",
    price: n(o.price),
    stop: n(o.stopPrice),
    amt: n(o.origQty),
    filled: n(o.executedQty),
    reduce: !!o.reduceOnly,
    closePosition: !!o.closePosition,
    positionSide: s(o.positionSide, "BOTH") as Order["positionSide"],
    workingType: s(o.workingType, "CONTRACT_PRICE"),
    tif: s(o.timeInForce),
    callback: n(o.priceRate),
    activation: n(o.activatePrice),
    status: s(o.status, "NEW"),
    ...(o.isAlgo ? { isAlgo: true } : {}),
  };
}

export const ORDER_DONE = new Set(["FILLED", "CANCELED", "EXPIRED", "REJECTED", "EXPIRED_IN_MATCH"]);

export const ORDER_LABEL: Record<string, string> = {
  LIMIT: "Limit",
  MARKET: "Market",
  STOP: "Stop Limit",
  STOP_MARKET: "Stop Market",
  TAKE_PROFIT: "Take Profit Limit",
  TAKE_PROFIT_MARKET: "Take Profit Market",
  TRAILING_STOP_MARKET: "Trailing Stop",
};

/** Merge an `account_update.positions[]` item into the position list (position_amt 0 ⇒ closed). */
export function mergeAccountPosition(list: Position[], u: Raw): Position[] {
  const sym = s(u.symbol);
  const ps = s(u.position_side, "BOTH");
  const id = posId(sym, ps);
  const amt = n(u.position_amt);
  if (amt === 0) return list.filter((p) => p.id !== id);
  const side = ps === "BOTH" ? (amt > 0 ? "long" : "short") : ps === "LONG" ? "long" : "short";
  const prev = list.find((p) => p.id === id);
  const next: Position = {
    id,
    sym,
    side,
    positionSide: ps as Position["positionSide"],
    lev: prev?.lev ?? 0,
    mode: s(u.margin_type).toUpperCase() === "ISOLATED" ? "Isolated" : prev?.mode ?? "Cross",
    size: Math.abs(amt),
    entry: n(u.entry_price),
    mark: prev?.mark ?? n(u.entry_price),
    liq: prev?.liq ?? 0,
    upnl: n(u.unrealized_pnl),
    isoMargin: n(u.isolated_wallet) || prev?.isoMargin || 0,
    tp: prev?.tp ?? null,
    sl: prev?.sl ?? null,
  };
  return prev ? list.map((p) => (p.id === id ? next : p)) : [...list, next];
}
