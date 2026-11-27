import { clsx, type ClassValue } from "clsx";
import { twMerge } from "tailwind-merge";

export function cn(...inputs: ClassValue[]) {
  return twMerge(clsx(inputs));
}

export const fmt = (n: number, d = 2) =>
  Number(n).toLocaleString("en-US", { minimumFractionDigits: d, maximumFractionDigits: d });
export const sg = (n: number, d = 2) => (n >= 0 ? "+" : "−") + fmt(Math.abs(n), d);
export const clr = (n: number) => (n >= 0 ? "text-up" : "text-dn");
export const clamp = (v: number, a: number, b: number) => Math.min(b, Math.max(a, v));
export const num = (v: string | number | undefined) => {
  const x = parseFloat(String(v ?? ""));
  return isNaN(x) ? 0 : x;
};
export const maskKey = (k: string) => (k.includes("...") || k.length < 14 ? k : k.slice(0, 4) + "..." + k.slice(-4));
/** Plain decimal string for API payloads (no exponent, no trailing zeros). */
export const dstr = (v: number, max = 12) => {
  const s = v.toFixed(max);
  return s.includes(".") ? s.replace(/0+$/, "").replace(/\.$/, "") : s;
};
export const tsFmt = (ms: number) => {
  const d = new Date(ms);
  const p = (x: number) => String(x).padStart(2, "0");
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`;
};
