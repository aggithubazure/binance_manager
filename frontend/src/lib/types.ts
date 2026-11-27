export type Sym = "BTCUSDT" | "ETHUSDT" | "SOLUSDT";
export type Side = "long" | "short";
export type MarginMode = "Cross" | "Isolated";
export type View = "terminal" | "dashboard" | "history" | "admin";

export interface SymInfo {
  base: string;
  dp: number;
  last: number;
  open: number;
  hi: number;
  lo: number;
  fund: number;
}

export interface Position {
  id: number;
  sym: Sym;
  side: Side;
  lev: number;
  mode: MarginMode;
  size: number;
  entry: number;
  margin: number;
  tp: number;
  sl: number;
}

export interface Order {
  id: number;
  t: number;
  sym: Sym;
  type: string;
  side: "buy" | "sell";
  price: number;
  amt: number;
  filled: number;
  trig: string;
  reduce: boolean;
}

export interface Account {
  wallet: number;
  positions: Position[];
  orders: Order[];
  real: number;
}

export interface ApiKey {
  id: string;
  label: string;
  key: string;
  env: "Mainnet" | "Futures Testnet";
  fut: boolean;
  active: boolean;
  ver: string;
}

export interface ToastItem {
  id: number;
  type: "ok" | "er" | "in";
  title: string;
  msg?: string;
}

export const SYM_LIST: Sym[] = ["BTCUSDT", "ETHUSDT", "SOLUSDT"];

export function initialPrices(): Record<Sym, SymInfo> {
  const mk = (base: string, dp: number, last: number, fund: number): SymInfo => ({
    base,
    dp,
    last,
    open: last * (1 - 0.0124),
    hi: last * 1.012,
    lo: last * 0.981,
    fund,
  });
  return {
    BTCUSDT: mk("BTC", 1, 97250.4, 0.0001),
    ETHUSDT: mk("ETH", 2, 3412.55, -0.00012),
    SOLUSDT: mk("SOL", 2, 218.34, 0.00034),
  };
}

export function initialKeys(): ApiKey[] {
  return [
    { id: "k1", label: "TK Chính - Scalping", key: "vmPUZE6mvQ3xTe9aRk2LbN7sWd5YhCfG8k9L", env: "Mainnet", fut: true, active: true, ver: "2 phút trước" },
    { id: "k2", label: "TK Phụ - Swing", key: "Xw3nT8dKpL1bQy6VzJ0cRaE4oUm9HsFg2n7P", env: "Mainnet", fut: true, active: true, ver: "1 giờ trước" },
    { id: "k3", label: "Testnet - Bot thử nghiệm", key: "tQ8e1HbA5zLm0YwR3kJd7NxCvUp2oGs6F4iT", env: "Futures Testnet", fut: false, active: true, ver: "Hôm qua, 21:40" },
  ];
}

export function initialData(): Record<string, Account> {
  const now = Date.now();
  const ago = (m: number) => now - m * 60000;
  return {
    k1: {
      wallet: 24860.45,
      real: 412.8,
      positions: [
        { id: 1, sym: "BTCUSDT", side: "long", lev: 20, mode: "Cross", size: 0.25, entry: 96420, margin: 1205.25, tp: 99000, sl: 95000 },
        { id: 2, sym: "ETHUSDT", side: "short", lev: 10, mode: "Cross", size: 4.2, entry: 3485, margin: 1463.7, tp: 3300, sl: 3560 },
        { id: 3, sym: "SOLUSDT", side: "long", lev: 15, mode: "Isolated", size: 120, entry: 211.8, margin: 1694.4, tp: 235, sl: 204 },
      ],
      orders: [
        { id: 11, t: ago(18), sym: "BTCUSDT", type: "Limit", side: "buy", price: 95800, amt: 0.15, filled: 0, trig: "—", reduce: false },
        { id: 12, t: ago(52), sym: "ETHUSDT", type: "Stop Market", side: "buy", price: 3520, amt: 2, filled: 0, trig: "Mark ≥ 3,520.00", reduce: true },
        { id: 13, t: ago(140), sym: "SOLUSDT", type: "Limit", side: "sell", price: 226, amt: 60, filled: 25, trig: "—", reduce: true },
      ],
    },
    k2: {
      wallet: 9120.3,
      real: 0,
      positions: [],
      orders: [{ id: 21, t: ago(300), sym: "ETHUSDT", type: "Limit", side: "buy", price: 3280, amt: 1.5, filled: 0, trig: "—", reduce: false }],
    },
    k3: { wallet: 5000, real: 0, positions: [], orders: [] },
  };
}
