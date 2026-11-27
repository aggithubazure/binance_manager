import type { Account, Position, Sym, SymInfo } from "./types";

export type Prices = Record<Sym, SymInfo>;

export const markOf = (p: Prices, s: Sym) => p[s].last * (1 + (s === "BTCUSDT" ? 0.00004 : -0.00003));
export const indexOf = (p: Prices, s: Sym) => p[s].last * 0.99985;
export const dir = (p: Position) => (p.side === "long" ? 1 : -1);
export const pnl = (p: Position, pr: Prices) => (markOf(pr, p.sym) - p.entry) * p.size * dir(p);
export const roi = (p: Position, pr: Prices) => (pnl(p, pr) / p.margin) * 100;
export const liqP = (p: Position) =>
  p.side === "long" ? p.entry * (1 - 1 / p.lev + 0.004) : p.entry * (1 + 1 / p.lev - 0.004);
export const maint = (p: Position, pr: Prices) => p.size * markOf(pr, p.sym) * 0.004;
export const ratioCls = (r: number) => (r < 40 ? "text-up" : r < 70 ? "text-acc-text" : "text-dn");

export function acctMetrics(a: Account, pr: Prices, lev: Record<Sym, number>) {
  const up = a.positions.reduce((s, p) => s + pnl(p, pr), 0);
  const used = a.positions.reduce((s, p) => s + p.margin, 0);
  const ordM = a.orders.filter((o) => !o.reduce).reduce((s, o) => s + (o.price * (o.amt - o.filled)) / lev[o.sym], 0);
  const mb = a.wallet + up;
  const av = Math.max(0, mb - used - ordM);
  const mm = a.positions.reduce((s, p) => s + maint(p, pr), 0);
  return { up, used, ordM, mb, av, ratio: mb > 0 ? (mm / mb) * 100 : 0, wallet: a.wallet };
}

export function fundCount() {
  const d = new Date();
  const n = Math.floor(d.getUTCHours() / 8) * 8 + 8;
  const t = Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate(), n) - d.getTime();
  const s = Math.floor(t / 1000);
  return [Math.floor(s / 3600), Math.floor((s % 3600) / 60), s % 60].map((x) => String(x).padStart(2, "0")).join(":");
}

export interface CondRow {
  p: Position;
  kind: "tp" | "sl";
  type: string;
  trig: string;
  val: number;
}

export function condRows(a: Account, pr: Prices): CondRow[] {
  const r: CondRow[] = [];
  const f = (v: number, s: Sym) => v.toLocaleString("en-US", { minimumFractionDigits: pr[s].dp, maximumFractionDigits: pr[s].dp });
  a.positions.forEach((p) => {
    if (p.tp) r.push({ p, kind: "tp", type: "Take Profit Market", trig: `Mark ${p.side === "long" ? "≥" : "≤"} ${f(p.tp, p.sym)}`, val: p.tp });
    if (p.sl) r.push({ p, kind: "sl", type: "Stop Market", trig: `Mark ${p.side === "long" ? "≤" : "≥"} ${f(p.sl, p.sym)}`, val: p.sl });
  });
  return r;
}
