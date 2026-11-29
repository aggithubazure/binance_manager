import type { Candle, Order, PendingTpSl, Position } from "./types.ts";

export const INTERVAL_MS: Record<string, number> = {
  "1m": 60_000,
  "5m": 300_000,
  "15m": 900_000,
  "1H": 3_600_000,
  "4H": 14_400_000,
  "1D": 86_400_000,
};

/**
 * Apply the live price to the forming candle. When the wall clock has moved past the last candle's
 * interval (REST poll not back yet) a new candle is opened so the chart keeps moving.
 */
export function mergeLive(candles: Candle[], price: number, now: number, intervalMs: number): Candle[] {
  if (!candles.length || !(price > 0)) return candles;
  const out = candles.slice();
  let last = out[out.length - 1];
  if (intervalMs > 0 && now >= last.t + intervalMs) {
    const t = Math.floor(now / intervalMs) * intervalMs;
    last = { t, o: price, h: price, l: price, c: price, v: 0 };
    out.push(last);
    return out;
  }
  out[out.length - 1] = { ...last, c: price, h: Math.max(last.h, price), l: Math.min(last.l, price) };
  return out;
}

export type LineKind = "tp" | "sl" | "buy" | "sell" | "trail" | "pending";

export interface ChartLine {
  key: string;
  price: number;
  kind: LineKind;
  label: string;
}

const isCond = (o: Order) => o.type.startsWith("STOP") || o.type.startsWith("TAKE_PROFIT") || o.type === "TRAILING_STOP_MARKET";

const TYPE_LABEL: Record<string, string> = {
  LIMIT: "LMT",
  STOP: "STP-L",
  STOP_MARKET: "STP",
  TAKE_PROFIT: "TP-L",
  TAKE_PROFIT_MARKET: "TP",
  TRAILING_STOP_MARKET: "TRAIL",
};

/** Horizontal lines for open orders (regular + algo), the position's TP/SL and TP/SL waiting for an entry fill. */
export function buildOverlayLines(
  sym: string,
  acct: string | null,
  orders: Order[],
  pos: Position | undefined,
  pending: Record<string, PendingTpSl>,
): ChartLine[] {
  const lines: ChartLine[] = [];
  const seen = new Set<number>();
  for (const o of orders) {
    if (o.sym !== sym) continue;
    seen.add(o.id);
    const cond = isCond(o);
    const price = cond ? o.stop || o.activation : o.price;
    if (!(price > 0)) continue;
    let kind: LineKind = o.side === "buy" ? "buy" : "sell";
    let label = TYPE_LABEL[o.type] ?? o.type;
    if (o.closePosition || o.reduce) {
      if (o.type.startsWith("TAKE_PROFIT")) {
        kind = "tp";
        label = "TP";
      } else if (o.type.startsWith("STOP")) {
        kind = "sl";
        label = "SL";
      }
    }
    if (o.type === "TRAILING_STOP_MARKET") kind = "trail";
    const qty = o.closePosition ? "" : ` ${o.amt}`;
    lines.push({ key: `${o.isAlgo ? "a" : "o"}${o.id}`, price, kind, label: `${label} ${o.side === "buy" ? "B" : "S"}${qty}`.trim() });
  }
  if (pos) {
    for (const [c, kind, label] of [
      [pos.tp, "tp", "TP"],
      [pos.sl, "sl", "SL"],
    ] as const) {
      if (c && c.price > 0 && !seen.has(c.orderId)) lines.push({ key: `p${kind}${c.orderId}`, price: c.price, kind, label });
    }
  }
  for (const p of Object.values(pending)) {
    if (p.sym !== sym || (acct && p.acct !== acct)) continue;
    if (p.tp > 0) lines.push({ key: `pt${p.orderId}`, price: p.tp, kind: "pending", label: "TP chờ" });
    if (p.sl > 0) lines.push({ key: `ps${p.orderId}`, price: p.sl, kind: "pending", label: "SL chờ" });
  }
  return lines;
}

/** Index of the candle under pixel `x` (chart body is `bodyWidth` wide, candles evenly spaced), or -1. */
export function candleIndexAt(x: number, bodyWidth: number, count: number): number {
  if (count <= 0 || bodyWidth <= 0 || x < 0 || x > bodyWidth) return -1;
  return Math.min(count - 1, Math.floor((x / bodyWidth) * count));
}
