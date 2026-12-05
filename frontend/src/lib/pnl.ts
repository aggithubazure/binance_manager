import type { SymbolRules } from "./types";
import { floorQty } from "./qty.ts";

export interface PnlPreview {
  pnl: number;
  roi: number;
  /** price is on the wrong side for this kind (TP not in profit / SL not in loss direction) */
  wrongSide: boolean;
}

/** Estimated PnL (USDT, before fees) and ROI % on initial margin when the TP/SL price is hit. */
export function tpslPreview(kind: "tp" | "sl", isLong: boolean, entry: number, price: number, qty: number, lev: number): PnlPreview | null {
  if (!(entry > 0) || !(price > 0) || !(qty > 0)) return null;
  const d = isLong ? 1 : -1;
  const pnl = (price - entry) * qty * d;
  const margin = (entry * qty) / Math.max(lev, 1);
  return { pnl, roi: margin > 0 ? (pnl / margin) * 100 : 0, wrongSide: kind === "tp" ? pnl <= 0 : pnl >= 0 };
}

export interface CloseQty {
  coin: number;
  usdt: number;
  error?: string;
}

/**
 * Resolve a custom close amount. `input` is in `unit`; the result is floored to stepSize and never exceeds `size`.
 * `price` is the reference price (limit price or mark) used for the USDT <-> coin conversion.
 */
export function closeQty(unit: "COIN" | "USDT", input: number, price: number, size: number, r?: SymbolRules): CloseQty {
  const none = (error: string): CloseQty => ({ coin: 0, usdt: 0, error });
  if (!(input > 0)) return none("Nhập số lượng đóng lớn hơn 0.");
  if (!(price > 0)) return none("Chưa có giá tham chiếu để quy đổi.");
  const raw = unit === "USDT" ? input / price : input;
  if (raw > size * (1 + 1e-9)) return none(`Vượt quá vị thế hiện có (${size}).`);
  const coin = raw >= size * (1 - 1e-9) ? size : Math.min(floorQty(raw, r), size);
  const usdt = coin * price;
  if (!(coin > 0)) return none("Số lượng quá nhỏ so với bước khối lượng (stepSize).");
  const minQty = Number(r?.min_qty ?? 0);
  if (minQty > 0 && coin < minQty) return { coin, usdt, error: `Số lượng tối thiểu là ${r?.min_qty} (minQty).` };
  const minNotional = Number(r?.min_notional ?? 0);
  const full = coin >= size * (1 - 1e-9);
  // Closing the whole position is always allowed (reduce-only is exempt from minNotional on Binance)
  if (!full && minNotional > 0 && usdt < minNotional) return { coin, usdt, error: `Giá trị lệnh tối thiểu là ${minNotional} USDT (minNotional) — hoặc đóng toàn bộ vị thế.` };
  return { coin, usdt };
}
