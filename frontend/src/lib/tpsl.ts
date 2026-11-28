import type { PendingTpSl } from "./types";

export const PENDING_MIN_AGE_MS = 60_000;

/** Price that realises `roi` % return (on margin) from `ref`; TP is in profit direction, SL in loss direction. */
export function roiToPrice(kind: "tp" | "sl", isLong: boolean, ref: number, roi: number, lev: number): number {
  const d = isLong ? 1 : -1;
  const move = (Math.abs(roi) / 100 / Math.max(lev, 1)) * (kind === "tp" ? 1 : -1);
  return ref * (1 + d * move);
}

export interface TpSlIssue {
  title: string;
  msg: string;
}

/** Side-aware sanity check mirroring the backend: TP is above entry for longs (below for shorts), SL the opposite. */
export function checkTpSl(isLong: boolean, tp: number, sl: number, ref: number, refLabel = "giá vào lệnh"): TpSlIssue | null {
  if (!(ref > 0)) return null;
  if (tp && (isLong ? tp <= ref : tp >= ref))
    return { title: "TP không hợp lệ", msg: `Lệnh ${isLong ? "Long" : "Short"}: giá TP phải ${isLong ? "cao" : "thấp"} hơn ${refLabel}.` };
  if (sl && (isLong ? sl >= ref : sl <= ref))
    return { title: "SL không hợp lệ", msg: `Lệnh ${isLong ? "Long" : "Short"}: giá SL phải ${isLong ? "thấp" : "cao"} hơn ${refLabel}.` };
  return null;
}

export const pendingKey = (acct: string, orderId: number) => `${acct}:${orderId}`;

const LS_KEY = "term.pendingTpsl";

export function readPending(): Record<string, PendingTpSl> {
  if (typeof window === "undefined") return {};
  try {
    const raw = JSON.parse(window.localStorage.getItem(LS_KEY) ?? "{}");
    return raw && typeof raw === "object" ? raw : {};
  } catch {
    return {};
  }
}

export function writePending(p: Record<string, PendingTpSl>) {
  if (typeof window !== "undefined") window.localStorage.setItem(LS_KEY, JSON.stringify(p));
}
