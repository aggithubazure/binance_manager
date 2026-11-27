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
export const maskKey = (k: string) => k.slice(0, 9) + "..." + k.slice(-4);
export const rng = (seed: number) => {
  let x = seed;
  return () => (x = (x * 16807) % 2147483647) / 2147483647;
};
