import type { SymbolRules } from "./types";

const ls = (): Storage | null => (typeof window === "undefined" ? null : window.localStorage);

export type AmountUnit = "COIN" | "USDT";

/** Preferred amount unit, shared by Order Entry and Modify Order. */
export const getUnit = (): AmountUnit => (ls()?.getItem("term.unit") === "COIN" ? "COIN" : "USDT");
export const setUnit = (u: AmountUnit) => ls()?.setItem("term.unit", u);

const decimals = (s: string | undefined) => {
  const t = (s ?? "").trim();
  if (!t.includes(".")) return 0;
  return t.replace(/0+$/, "").split(".")[1]?.length ?? 0;
};

/** Floor v to a multiple of step, avoiding binary float noise. */
export function floorStep(v: number, step: string | number | undefined): number {
  const st = Number(step);
  if (!(st > 0) || !(v > 0)) return v > 0 ? v : 0;
  const d = Math.max(decimals(String(step)), 0);
  const scale = 10 ** d;
  const units = Math.floor(Math.round((v / st) * 1e8) / 1e8);
  return Math.round(units * st * scale) / scale;
}

export const floorQty = (v: number, r?: SymbolRules) => floorStep(v, r?.step_size);
export const floorPrice = (v: number, r?: SymbolRules) => floorStep(v, r?.tick_size);

/** Coin quantity text with the symbol's step precision. */
export const qtyText = (v: number, r?: SymbolRules) => (v ? v.toFixed(r?.quantity_precision ?? decimals(r?.step_size)) : "");

export interface QtyCheck {
  ok: boolean;
  error?: string;
}

/** Client-side mirror of the backend precision rules (qty already floored to stepSize). */
export function checkQty(qty: number, price: number, filled: number, r?: SymbolRules): QtyCheck {
  if (!(price > 0)) return { ok: false, error: "Giá phải lớn hơn 0." };
  if (!(qty > 0)) return { ok: false, error: "Số lượng quá nhỏ so với bước khối lượng (stepSize) của symbol." };
  if (qty <= filled) return { ok: false, error: "Số lượng mới phải lớn hơn phần đã khớp." };
  const minQty = Number(r?.min_qty ?? 0);
  if (minQty > 0 && qty < minQty) return { ok: false, error: `Số lượng tối thiểu là ${r?.min_qty} (minQty).` };
  const minNotional = Number(r?.min_notional ?? 0);
  if (minNotional > 0 && qty * price < minNotional) return { ok: false, error: `Giá trị lệnh tối thiểu là ${minNotional} USDT (minNotional).` };
  return { ok: true };
}
