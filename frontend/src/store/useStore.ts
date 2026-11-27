import { create } from "zustand";
import { immer } from "zustand/middleware/immer";
import { acctMetrics, dir, markOf, type Prices } from "@/lib/calc";
import { clamp, fmt, num, sg, maskKey } from "@/lib/utils";
import {
  initialData,
  initialKeys,
  initialPrices,
  type Account,
  type ApiKey,
  type MarginMode,
  type Sym,
  type ToastItem,
  type View,
} from "@/lib/types";

export const EMPTY_ACC: Account = { wallet: 0, positions: [], orders: [], real: 0 };

export interface EntryForm {
  type: string;
  unit: "USDT" | "COIN";
  size: string;
  price: string;
  stop: string;
  pct: number;
  tpsl: boolean;
  tpMode: "price" | "roi";
  tp: string;
  sl: string;
  trig: "Mark" | "Last";
  reduce: boolean;
}

export interface PlaceArgs {
  side: "buy" | "sell";
  form: EntryForm;
  price: number;
  coin: number;
  cost: number;
}

interface State {
  view: View;
  sym: Sym;
  tab: "positions" | "orders" | "cond";
  hist: "orders" | "trades" | "funding";
  range: 7 | 30 | 90;
  hide: boolean;
  collapsed: boolean;
  theme: "dark" | "light";
  acct: string;
  keys: ApiKey[];
  data: Record<string, Account>;
  lev: Record<Sym, number>;
  marg: Record<Sym, MarginMode>;
  posMode: "One-Way" | "Hedge";
  ping: number;
  rc: boolean;
  prices: Prices;
  toasts: ToastItem[];

  toast: (type: ToastItem["type"], title: string, msg?: string) => void;
  dismissToast: (id: number) => void;
  setView: (v: View) => void;
  setSym: (s: Sym) => void;
  setTab: (t: State["tab"]) => void;
  setHist: (t: State["hist"]) => void;
  setRange: (r: State["range"]) => void;
  toggleHide: () => void;
  toggleCollapsed: () => void;
  toggleTheme: () => void;
  switchAcct: (id: string) => void;
  tick: () => void;
  setRc: (v: boolean) => void;
  setMargMode: (m: MarginMode) => void;
  togglePosMode: () => void;
  setLev: (v: number) => void;

  placeOrder: (a: PlaceArgs) => boolean;
  editTpSl: (id: number, tp: number, sl: number) => void;
  removeCond: (id: number, kind: "tp" | "sl") => void;
  closeMarket: (id: number) => void;
  closeLimit: (id: number, pct: number, price: number) => boolean;
  closeAll: () => void;
  cancelAll: () => void;
  cancelOrder: (id: number) => void;
  modifyOrder: (id: number, price: number, amt: number) => boolean;
  adjustMargin: (id: number, v: number, add: boolean) => boolean;

  saveKey: (id: string | null, f: { label: string; key: string; env: ApiKey["env"] }) => void;
  toggleKey: (id: string) => void;
  testKey: (id: string) => void;
  copyKey: (id: string) => void;
  deleteKey: (id: string) => void;
}

let uid = 100;
let toastId = 0;

export const useStore = create<State>()(
  immer((set, get) => {
    const acc = (s: State) => {
      const ok = s.keys.find((k) => k.id === s.acct && k.active);
      return ok ? s.data[s.acct] : undefined;
    };
    const firstActive = (s: State, skip?: string) => s.keys.find((k) => k.active && k.id !== skip)?.id ?? "";
    const closePos = (a: Account, id: number, price: number, qty: number) => {
      const p = a.positions.find((x) => x.id === id)!;
      const part = qty / p.size;
      const real = (price - p.entry) * qty * dir(p);
      a.wallet += real;
      a.real += real;
      if (part >= 0.9999) a.positions = a.positions.filter((x) => x.id !== id);
      else {
        p.size -= qty;
        p.margin *= 1 - part;
      }
      return real;
    };

    return {
      view: "terminal",
      sym: "BTCUSDT",
      tab: "positions",
      hist: "orders",
      range: 30,
      hide: false,
      collapsed: false,
      theme: "dark",
      acct: "k1",
      keys: initialKeys(),
      data: initialData(),
      lev: { BTCUSDT: 20, ETHUSDT: 10, SOLUSDT: 15 },
      marg: { BTCUSDT: "Cross", ETHUSDT: "Cross", SOLUSDT: "Isolated" },
      posMode: "One-Way",
      ping: 24,
      rc: false,
      prices: initialPrices(),
      toasts: [],

      toast: (type, title, msg) =>
        set((s) => {
          s.toasts.push({ id: ++toastId, type, title, msg });
        }),
      dismissToast: (id) =>
        set((s) => {
          s.toasts = s.toasts.filter((t) => t.id !== id);
        }),
      setView: (v) => set({ view: v }),
      setSym: (sym) => set({ sym }),
      setTab: (tab) => set({ tab }),
      setHist: (hist) => set({ hist }),
      setRange: (range) => set({ range }),
      toggleHide: () => set((s) => ({ hide: !s.hide })),
      toggleCollapsed: () => set((s) => ({ collapsed: !s.collapsed })),
      toggleTheme: () => set((s) => ({ theme: s.theme === "dark" ? "light" : "dark" })),
      switchAcct: (id) => {
        set({ acct: id });
        get().toast("in", "Đã chuyển tài khoản", get().keys.find((k) => k.id === id)?.label);
      },
      tick: () =>
        set((s) => {
          (Object.keys(s.prices) as Sym[]).forEach((k) => {
            const p = s.prices[k];
            p.last *= 1 + (Math.random() - 0.495) * 0.0005;
            p.hi = Math.max(p.hi, p.last);
            p.lo = Math.min(p.lo, p.last);
          });
          s.ping = clamp(s.ping + Math.round((Math.random() - 0.5) * 8), 14, 58);
        }),
      setRc: (v) => set({ rc: v }),
      setMargMode: (m) => {
        set((s) => {
          s.marg[s.sym] = m;
        });
        get().toast("ok", "Margin mode", `${get().sym}: ${m}`);
      },
      togglePosMode: () => {
        set((s) => {
          s.posMode = s.posMode === "One-Way" ? "Hedge" : "One-Way";
        });
        const m = get().posMode;
        get().toast("in", "Position Mode", m === "Hedge" ? "Hedge Mode: cho phép Long & Short đồng thời." : "One-Way Mode");
      },
      setLev: (v) => {
        set((s) => {
          s.lev[s.sym] = v;
        });
        get().toast("ok", "Đã đổi đòn bẩy", `${get().sym}: ${v}x`);
      },

      placeOrder: ({ side, form, price, coin, cost }) => {
        const s = get();
        const { toast } = s;
        const key = s.keys.find((k) => k.id === s.acct && k.active);
        if (!key) return toast("er", "Chưa có tài khoản", "Hãy thêm hoặc bật một API Key."), false;
        if (coin <= 0) return toast("er", "Khối lượng không hợp lệ", "Nhập Size hoặc chọn % khả dụng."), false;
        if (!key.fut) return toast("er", "API Error -2015", "Key thiếu quyền Enable Futures."), false;
        const lev = s.lev[s.sym];
        const m = acctMetrics(s.data[s.acct], s.prices, s.lev);
        if (!form.reduce && cost > m.av)
          return toast("er", "Margin is insufficient", `Cần ${fmt(cost)} USDT, khả dụng ${fmt(m.av)} USDT. (-2019)`), false;

        const info = s.prices[s.sym];
        const d = side === "buy" ? "long" : "short";
        const dd = side === "buy" ? 1 : -1;
        const tp = num(form.tp);
        const sl = num(form.sl);
        let tpP = 0;
        let slP = 0;
        if (form.tpsl) {
          tpP = tp ? (form.tpMode === "price" ? tp : price * (1 + (dd * tp) / 100 / lev)) : 0;
          slP = sl ? (form.tpMode === "price" ? sl : price * (1 - (dd * Math.abs(sl)) / 100 / lev)) : 0;
          if (tpP && (dd > 0 ? tpP <= price : tpP >= price))
            return toast("er", "TP không hợp lệ", `Giá TP phải ${dd > 0 ? "cao" : "thấp"} hơn giá vào lệnh.`), false;
          if (slP && (dd > 0 ? slP >= price : slP <= price))
            return toast("er", "SL không hợp lệ", `Giá SL phải ${dd > 0 ? "thấp" : "cao"} hơn giá vào lệnh.`), false;
        }

        let note: [ToastItem["type"], string, string] | null = null;
        let err: string | null = null;
        let goOrders = false;
        set((st) => {
          const a = acc(st)!;
          const pos = a.positions.find((p) => p.sym === st.sym);
          if (form.type === "Market") {
            if (form.reduce) {
              if (!pos || pos.side === d) {
                err = "Không có vị thế ngược chiều để giảm. (-2022)";
                return;
              }
              pos.size = Math.max(0, pos.size - coin);
              pos.margin = (pos.size * pos.entry) / pos.lev;
              if (pos.size <= 1e-9) a.positions = a.positions.filter((x) => x !== pos);
            } else if (pos && pos.side === d) {
              const ns = pos.size + coin;
              pos.entry = (pos.entry * pos.size + price * coin) / ns;
              pos.size = ns;
              pos.margin = (ns * pos.entry) / pos.lev;
              if (tpP) pos.tp = tpP;
              if (slP) pos.sl = slP;
            } else if (pos) {
              note = ["in", "One-Way mode", "Vị thế ngược chiều sẽ được giảm/đảo."];
              pos.size -= coin;
              if (pos.size <= 0) a.positions = a.positions.filter((x) => x !== pos);
              else pos.margin = (pos.size * pos.entry) / pos.lev;
            } else
              a.positions.push({ id: ++uid, sym: st.sym, side: d, lev, mode: st.marg[st.sym], size: +coin.toFixed(4), entry: price, margin: cost, tp: tpP || 0, sl: slP || 0 });
          } else {
            goOrders = true;
            const trigV = num(form.stop) || price;
            a.orders.unshift({
              id: ++uid,
              t: Date.now(),
              sym: st.sym,
              type: form.type,
              side,
              price,
              amt: +coin.toFixed(4),
              filled: 0,
              trig: form.type.startsWith("Stop") ? `Mark ${side === "buy" ? "≥" : "≤"} ${fmt(trigV, info.dp)}` : "—",
              reduce: form.reduce,
            });
            if (goOrders) st.tab = "orders";
          }
        });
        if (err) return toast("er", "ReduceOnly rejected", err), false;
        if (note) toast(...(note as [ToastItem["type"], string, string]));
        if (form.type === "Market")
          toast("ok", "Market order filled", `${side === "buy" ? "Long" : "Short"} ${coin.toFixed(4)} ${info.base} @ ${fmt(price, info.dp)}`);
        else toast("ok", "Đặt lệnh thành công", `${form.type} ${side === "buy" ? "Buy" : "Sell"} ${coin.toFixed(4)} ${info.base} @ ${fmt(price, info.dp)}`);
        return true;
      },

      editTpSl: (id, tp, sl) => {
        let sym: Sym = "BTCUSDT";
        set((s) => {
          const p = acc(s)?.positions.find((x) => x.id === id);
          if (!p) return;
          p.tp = tp;
          p.sl = sl;
          sym = p.sym;
        });
        const dp = get().prices[sym].dp;
        get().toast("ok", "Cập nhật TP/SL thành công", `${sym}: TP ${tp ? fmt(tp, dp) : "—"} · SL ${sl ? fmt(sl, dp) : "—"}`);
      },
      removeCond: (id, kind) => {
        let sym = "";
        set((s) => {
          const p = acc(s)?.positions.find((x) => x.id === id);
          if (p) {
            p[kind] = 0;
            sym = p.sym;
          }
        });
        get().toast("ok", "Đã hủy " + kind.toUpperCase(), sym);
      },
      closeMarket: (id) => {
        const s0 = get();
        const p = s0.data[s0.acct].positions.find((x) => x.id === id);
        if (!p) return;
        let r = 0;
        set((s) => {
          r = closePos(acc(s)!, id, markOf(s.prices, p.sym), p.size);
        });
        get().toast("ok", "Đóng vị thế (Market)", `${p.sym} · Realized ${sg(r)} USDT`);
      },
      closeLimit: (id, pct, price) => {
        const s0 = get();
        const p = s0.data[s0.acct].positions.find((x) => x.id === id);
        if (!p) return false;
        const pc = clamp(pct, 0, 100);
        if (!pc || !price) return s0.toast("er", "Giá trị không hợp lệ", "Kiểm tra giá và % khối lượng."), false;
        set((s) => {
          acc(s)!.orders.unshift({ id: ++uid, t: Date.now(), sym: p.sym, type: "Limit", side: p.side === "long" ? "sell" : "buy", price, amt: +((p.size * pc) / 100).toFixed(4), filled: 0, trig: "—", reduce: true });
          s.tab = "orders";
        });
        get().toast("ok", "Đặt lệnh đóng Limit", `${p.sym} · ${pc}% @ ${fmt(price, s0.prices[p.sym].dp)}`);
        return true;
      },
      closeAll: () => {
        let t = 0;
        set((s) => {
          const a = acc(s)!;
          [...a.positions].forEach((p) => {
            t += closePos(a, p.id, markOf(s.prices, p.sym), p.size);
          });
        });
        get().toast("ok", "Đã đóng tất cả vị thế", `Realized ${sg(t)} USDT`);
      },
      cancelAll: () => {
        set((s) => {
          acc(s)!.orders = [];
        });
        get().toast("ok", "Đã hủy tất cả lệnh", "Margin được giải phóng.");
      },
      cancelOrder: (id) => {
        set((s) => {
          const a = acc(s)!;
          a.orders = a.orders.filter((o) => o.id !== id);
        });
        get().toast("ok", "Đã hủy lệnh", "Order #" + id);
      },
      modifyOrder: (id, price, amt) => {
        const s0 = get();
        const o = s0.data[s0.acct].orders.find((x) => x.id === id);
        if (!o) return false;
        if (price <= 0 || amt <= o.filled)
          return s0.toast("er", "Giá trị không hợp lệ", "Amount phải lớn hơn phần đã khớp."), false;
        set((s) => {
          const x = acc(s)!.orders.find((y) => y.id === id)!;
          x.price = price;
          x.amt = amt;
        });
        s0.toast("ok", "Sửa lệnh thành công", `${o.sym} @ ${fmt(price, s0.prices[o.sym].dp)}`);
        return true;
      },
      adjustMargin: (id, v, add) => {
        const s0 = get();
        const p = s0.data[s0.acct].positions.find((x) => x.id === id);
        if (!p) return false;
        if (v <= 0) return s0.toast("er", "Số tiền không hợp lệ"), false;
        if (add && v > acctMetrics(s0.data[s0.acct], s0.prices, s0.lev).av)
          return s0.toast("er", "Margin is insufficient", "Không đủ số dư khả dụng. (-2019)"), false;
        if (!add && v >= p.margin * 0.5) return s0.toast("er", "Không thể giảm", "Tối đa 50% ký quỹ hiện tại."), false;
        set((s) => {
          const x = acc(s)!.positions.find((y) => y.id === id)!;
          x.margin += add ? v : -v;
          x.lev = Math.max(1, Math.round((x.size * x.entry) / x.margin));
        });
        get().toast("ok", add ? "Đã thêm ký quỹ" : "Đã giảm ký quỹ", `${p.sym}: ${fmt(v)} USDT`);
        return true;
      },

      saveKey: (id, f) => {
        if (id) {
          set((s) => {
            Object.assign(s.keys.find((x) => x.id === id)!, f);
          });
          get().toast("ok", "Đã cập nhật API Key", f.label);
        } else {
          const nid = "k" + ++uid;
          set((s) => {
            s.keys.push({ id: nid, ...f, fut: true, active: true, ver: "Vừa xong" });
            s.data[nid] = { wallet: 1000, positions: [], orders: [], real: 0 };
            if (!s.keys.find((x) => x.id === s.acct && x.active)) s.acct = nid;
          });
          get().toast("ok", "Đã thêm API Key", "Kết nối thành công · Enable Futures ✓");
        }
      },
      toggleKey: (id) => {
        set((s) => {
          const k = s.keys.find((x) => x.id === id)!;
          k.active = !k.active;
          if (!k.active && s.acct === k.id) s.acct = firstActive(s);
          else if (k.active && !s.keys.find((x) => x.id === s.acct && x.active)) s.acct = k.id;
        });
        const k = get().keys.find((x) => x.id === id)!;
        get().toast("in", k.active ? "Key đã bật" : "Key đã tắt", k.label);
      },
      testKey: (id) => {
        const k = get().keys.find((x) => x.id === id)!;
        if (k.fut) {
          set((s) => {
            s.keys.find((x) => x.id === id)!.ver = "Vừa xong";
          });
          get().toast("ok", "Kết nối thành công", `${k.label} · ${get().ping}ms · Enable Futures ✓`);
        } else
          get().toast("er", "API Error -2015", "Invalid API-key, IP, or permissions for action. Kiểm tra quyền Enable Futures & IP Whitelist.");
      },
      copyKey: (id) => {
        const k = get().keys.find((x) => x.id === id)!;
        navigator.clipboard?.writeText(k.key).catch(() => {});
        get().toast("in", "Đã copy API Key", maskKey(k.key));
      },
      deleteKey: (id) => {
        const k = get().keys.find((x) => x.id === id)!;
        set((s) => {
          s.keys = s.keys.filter((x) => x.id !== id);
          if (s.acct === id) s.acct = firstActive(s);
        });
        get().toast("ok", "Đã xóa API Key", k.label);
      },
    };
  }),
);

export function useAcc() {
  return useStore((s) => {
    const ok = s.keys.find((k) => k.id === s.acct && k.active);
    return (ok && s.data[s.acct]) || EMPTY_ACC;
  });
}
export const useActiveKey = () => useStore((s) => s.keys.find((k) => k.id === s.acct && k.active));
