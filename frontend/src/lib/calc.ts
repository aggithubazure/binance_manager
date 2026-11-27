import type { Balance, Mark, Order, Position } from "./types";

export type Marks = Record<string, Mark>;

export const dir = (p: Position) => (p.side === "long" ? 1 : -1);
export const markOf = (marks: Marks, p: { sym: string; mark?: number }) => marks[p.sym]?.mark ?? p.mark ?? 0;
export const initMargin = (p: Position) => (p.lev > 0 ? (p.size * p.entry) / p.lev : 0);
export const pnl = (p: Position, mark: number) => (mark - p.entry) * p.size * dir(p);
export const roi = (p: Position, mark: number) => {
  const m = initMargin(p);
  return m > 0 ? (pnl(p, mark) / m) * 100 : 0;
};
export const ratioCls = (r: number) => (r < 40 ? "text-up" : r < 70 ? "text-acc-text" : "text-dn");

export interface Metrics {
  wallet: number;
  up: number;
  mb: number;
  av: number;
  ratio: number;
}

/** Account metrics: server balance + live unrealized-PnL drift from mark-price ticks. */
export function acctMetrics(b: Balance | null, positions: Position[], marks: Marks): Metrics {
  if (!b) return { wallet: 0, up: 0, mb: 0, av: 0, ratio: 0 };
  const base = positions.reduce((t, p) => t + p.upnl, 0);
  const live = positions.reduce((t, p) => t + pnl(p, markOf(marks, p)), 0);
  const drift = positions.length ? live - base : 0;
  const mb = b.margin_balance + drift;
  return {
    wallet: b.wallet_balance,
    up: b.unrealized_pnl + drift,
    mb,
    av: Math.max(0, b.available_balance + drift),
    ratio: mb > 0 ? (b.maint_margin / mb) * 100 : 0,
  };
}

export function fundCount(nextMs?: number) {
  const t = nextMs
    ? nextMs - Date.now()
    : (() => {
        const d = new Date();
        const n = Math.floor(d.getUTCHours() / 8) * 8 + 8;
        return Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate(), n) - d.getTime();
      })();
  const s = Math.max(0, Math.floor(t / 1000));
  return [Math.floor(s / 3600), Math.floor((s % 3600) / 60), s % 60].map((x) => String(x).padStart(2, "0")).join(":");
}

export interface CondRow {
  p: Position;
  kind: "tp" | "sl";
  type: string;
  trig: string;
  val: number;
  orderId: number;
}

export function condRows(positions: Position[], dpOf: (sym: string) => number): CondRow[] {
  const r: CondRow[] = [];
  const f = (v: number, sym: string) => v.toLocaleString("en-US", { minimumFractionDigits: dpOf(sym), maximumFractionDigits: dpOf(sym) });
  const wt = (w: string) => (w === "MARK_PRICE" ? "Mark" : "Last");
  positions.forEach((p) => {
    if (p.tp)
      r.push({ p, kind: "tp", type: "Take Profit Market", trig: `${wt(p.tp.workingType)} ${p.side === "long" ? "≥" : "≤"} ${f(p.tp.price, p.sym)}`, val: p.tp.price, orderId: p.tp.orderId });
    if (p.sl)
      r.push({ p, kind: "sl", type: "Stop Market", trig: `${wt(p.sl.workingType)} ${p.side === "long" ? "≤" : "≥"} ${f(p.sl.price, p.sym)}`, val: p.sl.price, orderId: p.sl.orderId });
  });
  return r;
}

/** Reference price used to value an order in USDT: its limit price, else trigger price, else mark price. */
export function orderRefPrice(o: Order, mark: number): { price: number; src: "limit" | "trigger" | "mark" } {
  if (o.price > 0) return { price: o.price, src: "limit" };
  if (o.stop > 0) return { price: o.stop, src: "trigger" };
  if (o.activation > 0) return { price: o.activation, src: "trigger" };
  return { price: mark, src: "mark" };
}

/** Trigger text for a conditional open order (stop / take-profit / trailing). */
export function orderTrig(o: Order, dp: number): string {
  const f = (v: number) => v.toLocaleString("en-US", { minimumFractionDigits: dp, maximumFractionDigits: dp });
  const wt = o.workingType === "MARK_PRICE" ? "Mark" : "Last";
  if (o.type === "TRAILING_STOP_MARKET") return `Trail ${o.callback}%${o.activation ? ` @ ${f(o.activation)}` : ""}`;
  if (!o.stop) return "—";
  const up = o.type.startsWith("STOP") ? o.side === "buy" : o.side === "sell";
  return `${wt} ${up ? "≥" : "≤"} ${f(o.stop)}`;
}
