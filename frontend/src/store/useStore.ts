import { create } from "zustand";
import { immer } from "zustand/middleware/immer";
import * as api from "@/lib/api";
import { ApiError, accountsApi, futuresApi, marketApi } from "@/lib/api";
import { FuturesSocket, type WsMessage } from "@/lib/ws";
import { fromApiPosition, fromRestOrder, fromWsOrder, mergeAccountPosition, ORDER_DONE } from "@/lib/normalize";
import type { Marks } from "@/lib/calc";
import { dstr, fmt, num } from "@/lib/utils";
import { checkTpSl, pendingKey, PENDING_MIN_AGE_MS, readPending, roiToPrice, writePending } from "@/lib/tpsl";
import { parseRecent, pushRecent } from "@/lib/symbols";
import { DEFAULT_NOTIFY, OrderNotifier, playTone, readNotify, requestDesktopPermission, showDesktop, writeNotify, type NotifySettings } from "@/lib/notify";
import type {
  ApiAccount,
  ApiPosition,
  Balance,
  MarginMode,
  MarketTicker,
  Order,
  PendingTpSl,
  Position,
  SymbolRules,
  ToastItem,
  View,
  WsState,
} from "@/lib/types";

export interface EntryForm {
  type: string;
  unit: "USDT" | "COIN";
  size: string;
  price: string;
  stop: string;
  callback: string;
  activation: string;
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

export interface KeyForm {
  label: string;
  key: string;
  secret: string;
  testnet: boolean;
}

const ORDER_TYPE: Record<string, string> = {
  Limit: "LIMIT",
  Market: "MARKET",
  "Stop Limit": "STOP",
  "Stop Market": "STOP_MARKET",
  "Trailing Stop": "TRAILING_STOP_MARKET",
};

interface State {
  authed: boolean | null; // null = restoring session
  view: View;
  sym: string;
  recent: string[];
  tab: "positions" | "orders" | "cond";
  hist: "orders" | "trades" | "funding";
  range: 7 | 30 | 90;
  hide: boolean;
  collapsed: boolean;
  theme: "dark" | "light";

  accounts: ApiAccount[];
  accountsLoaded: boolean;
  acct: string | null;
  rules: Record<string, SymbolRules>;
  rulesTestnet: boolean | null;
  balance: Balance | null;
  positions: Position[];
  orders: Order[];
  loaded: boolean;
  marks: Marks;
  tickers: Record<string, MarketTicker>;
  lev: Record<string, number>;
  marg: Record<string, MarginMode>;
  posMode: "One-Way" | "Hedge";
  wsState: WsState;
  wsNote: string;
  ping: number;
  busy: Record<string, boolean>;
  toasts: ToastItem[];
  pending: Record<string, PendingTpSl>;

  notify: NotifySettings;
  setNotify: (patch: Partial<NotifySettings>) => Promise<void>;
  toast: (type: ToastItem["type"], title: string, msg?: string, ms?: number) => void;
  dismissToast: (id: number) => void;
  fail: (title: string, e: unknown) => void;

  init: () => Promise<void>;
  login: (u: string, p: string) => Promise<boolean>;
  logout: () => Promise<void>;
  refreshAccounts: () => Promise<void>;
  switchAcct: (id: string) => void;

  setView: (v: View) => void;
  setSym: (s: string) => void;
  openChart: (s: string) => void;
  setTab: (t: State["tab"]) => void;
  setHist: (t: State["hist"]) => void;
  setRange: (r: State["range"]) => void;
  toggleHide: () => void;
  toggleCollapsed: () => void;
  toggleTheme: () => void;
  refreshTicker: () => Promise<void>;
  loadRest: () => Promise<void>;

  setMargMode: (m: MarginMode) => Promise<boolean>;
  togglePosMode: () => Promise<boolean>;
  setLev: (v: number) => Promise<boolean>;
  placeOrder: (a: PlaceArgs) => Promise<boolean>;
  editTpSl: (id: string, tp: number, sl: number) => Promise<boolean>;
  removeCond: (id: string, kind: "tp" | "sl") => Promise<boolean>;
  closeMarket: (id: string, qty?: number) => Promise<boolean>;
  closeLimit: (id: string, price: number, qty: number) => Promise<boolean>;
  closeAll: () => Promise<boolean>;
  cancelAll: () => Promise<boolean>;
  cancelOrder: (id: number) => Promise<boolean>;
  modifyOrder: (id: number, price: number, amt: number, extra?: { stop?: number; callback?: number; activation?: number; workingType?: string }) => Promise<boolean>;
  setPending: (orderId: number, tp: number, sl: number, workingType: PendingTpSl["workingType"], ctx?: Pick<PendingTpSl, "sym" | "side" | "positionSide">) => void;
  adjustMargin: (id: string, v: number, add: boolean) => Promise<boolean>;

  saveKey: (id: string | null, f: KeyForm & { rotate: boolean }) => Promise<boolean>;
  toggleKey: (id: string) => Promise<void>;
  testKey: (id: string) => Promise<void>;
  deleteKey: (id: string) => Promise<boolean>;
}

let toastId = 0;
let socket: FuturesSocket | null = null;
let connSeq = 0;
let sentSymbols = "";
let resyncTimer: ReturnType<typeof setTimeout> | null = null;
const notifier = new OrderNotifier();
const localCancelled = new Set<number>();
const ls = {
  get: (k: string) => (typeof window === "undefined" ? null : window.localStorage.getItem(k)),
  set: (k: string, v: string) => typeof window !== "undefined" && window.localStorage.setItem(k, v),
};

const EMPTY_ACCOUNT_DATA = {
  balance: null,
  positions: [] as Position[],
  orders: [] as Order[],
  loaded: false,
  marks: {} as Marks,
  tickers: {} as Record<string, MarketTicker>,
  lev: {} as Record<string, number>,
  marg: {} as Record<string, MarginMode>,
  posMode: "One-Way" as const,
  wsState: "idle" as WsState,
  wsNote: "",
  ping: 0,
};

export const useStore = create<State>()(
  immer((set, get) => {
    const account = () => {
      const s = get();
      return s.accounts.find((a) => a.id === s.acct && a.is_active);
    };
    const dpOf = (sym: string) => get().rules[sym]?.price_precision ?? 2;
    const baseOf = (sym: string) => get().rules[sym]?.base_asset ?? sym.replace(/USDT$/, "");

    // Orders the user cancelled themselves (already confirmed by a toast): no second "cancelled" notice.
    const announceOrder = (msg: WsMessage, sym: string, status: string) => {
      const s = get();
      const oid = Number((msg.order as Record<string, unknown>).order_id);
      if (status === "CANCELED" && localCancelled.delete(oid)) return;
      const label = s.accounts.find((a) => a.id === s.acct)?.label ?? "";
      const n = notifier.describe(msg, s.acct ?? "",  { account: label, dp: dpOf(sym), base: baseOf(sym) }, s.notify);
      if (!n) return;
      s.toast(n.tone, n.title, n.body, n.kind === "liq" ? 15000 : 8000);
      if (s.notify.sound) playTone(n.kind);
      if (s.notify.desktop) showDesktop(n);
    };

    const errTitle = (title: string, e: unknown) => {
      if (e instanceof ApiError && e.code !== null && e.code !== "") return `${title} (${e.code})`;
      return title;
    };

    /** Runs a mutating call with a busy flag; reports failures as a toast and returns success. */
    const run = async (key: string, title: string, fn: () => Promise<unknown>): Promise<boolean> => {
      if (get().busy[key]) return false;
      set((s) => void (s.busy[key] = true));
      try {
        await fn();
        return true;
      } catch (e) {
        get().fail(title, e);
        return false;
      } finally {
        set((s) => void delete s.busy[key]);
      }
    };

    const needAcct = (): string | null => {
      const a = account();
      if (!a) get().toast("er", "Chưa có tài khoản", "Hãy thêm hoặc bật một API Key trong Admin.");
      return a?.id ?? null;
    };

    const findPos = (id: string) => get().positions.find((p) => p.id === id);
    const psArg = (p: Position) => (p.positionSide === "BOTH" ? undefined : p.positionSide);

    const syncSymbols = () => {
      const s = get();
      const list = Array.from(new Set([s.sym, ...s.positions.map((p) => p.sym), ...s.orders.map((o) => o.sym)])).sort();
      const key = list.join(",");
      if (key !== sentSymbols) {
        sentSymbols = key;
        socket?.setSymbols(list);
      }
    };

    const scheduleResync = () => {
      if (resyncTimer) return;
      resyncTimer = setTimeout(() => {
        resyncTimer = null;
        socket?.resync();
      }, 900);
    };

    const dropPending = (keys: string[]) => {
      if (!keys.some((k) => get().pending[k])) return;
      set((s) => {
        for (const k of keys) delete s.pending[k];
      });
      writePending(get().pending);
    };

    /** Places the held TP/SL (closePosition conditionals) once the entry order fills; drops it if the order dies. */
    const settlePending = async (orderId: number, status: string) => {
      const acct = get().acct;
      if (!acct) return;
      const key = pendingKey(acct, orderId);
      const pd = get().pending[key];
      if (!pd) return;
      if (["CANCELED", "EXPIRED", "REJECTED", "EXPIRED_IN_MATCH"].includes(status)) return dropPending([key]);
      if (status !== "FILLED" && status !== "PARTIALLY_FILLED") return;
      dropPending([key]);
      const dp = dpOf(pd.sym);
      try {
        await futuresApi.setTpSl(pd.acct, {
          symbol: pd.sym,
          position_side: pd.positionSide === "BOTH" ? undefined : pd.positionSide,
          take_profit: pd.tp ? { stop_price: dstr(pd.tp), working_type: pd.workingType } : undefined,
          stop_loss: pd.sl ? { stop_price: dstr(pd.sl), working_type: pd.workingType } : undefined,
        });
        get().toast("ok", "Đã đặt TP/SL cho lệnh vừa khớp", `${pd.sym}: TP ${pd.tp ? fmt(pd.tp, dp) : "—"} · SL ${pd.sl ? fmt(pd.sl, dp) : "—"}`);
        scheduleResync();
      } catch (e) {
        get().fail(`Lệnh #${orderId} đã khớp nhưng đặt TP/SL thất bại`, e);
      }
    };

    /** Forgets held TP/SL whose order is gone from the exchange without us seeing the fill (e.g. WS was down). */
    const prunePending = (openIds: Set<number>) => {
      const acct = get().acct;
      const now = Date.now();
      const stale = Object.entries(get().pending).filter(([, p]) => p.acct === acct && !openIds.has(p.orderId) && now - p.at > PENDING_MIN_AGE_MS);
      if (!stale.length) return;
      dropPending(stale.map(([k]) => k));
      get().toast("in", "TP/SL chờ khớp đã bị bỏ", `${stale.map(([, p]) => `${p.sym} #${p.orderId}`).join(", ")} không còn trên sàn — hãy kiểm tra vị thế và đặt TP/SL nếu cần.`);
    };

    const stopSocket = () => {
      socket?.stop();
      socket = null;
      sentSymbols = "";
      if (resyncTimer) clearTimeout(resyncTimer);
      resyncTimer = null;
    };

    const learnSymbolSettings = (positions: Position[]) =>
      set((s) => {
        for (const p of positions) {
          if (p.lev) s.lev[p.sym] = p.lev;
          s.marg[p.sym] = p.mode;
        }
      });

    const loadSymbolConfig = async (sym: string) => {
      const id = get().acct;
      if (!id) return;
      try {
        const c = await futuresApi.symbolConfig(id, sym);
        if (get().acct !== id) return;
        set((s) => {
          if (c.leverage) s.lev[sym] = c.leverage;
          if (c.margin_type) s.marg[sym] = c.margin_type === "ISOLATED" ? "Isolated" : "Cross";
        });
      } catch {
        /* non-critical: defaults stay until the user changes them */
      }
    };

    const applyWs = (msg: WsMessage) => {
      switch (msg.type) {
        case "snapshot": {
          const positions = ((msg.positions as ApiPosition[]) ?? []).map(fromApiPosition);
          const orders = ((msg.open_orders as Record<string, unknown>[]) ?? []).map((o) => fromWsOrder(o));
          set((s) => {
            s.balance = msg.balance as Balance;
            s.positions = positions;
            s.orders = orders;
            s.loaded = true;
            s.wsNote = "";
          });
          learnSymbolSettings(positions);
          syncSymbols();
          prunePending(new Set(orders.map((o) => o.id)));
          void loadSymbolConfig(get().sym);
          break;
        }
        case "mark_price": {
          const data = (msg.data as Record<string, number>[]) ?? [];
          set((s) => {
            for (const d of data)
              s.marks[String(d.symbol)] = {
                mark: Number(d.mark_price),
                index: Number(d.index_price),
                fund: Number(d.funding_rate),
                next: Number(d.next_funding_time),
              };
          });
          break;
        }
        case "account_update": {
          const balances = (msg.balances as Record<string, unknown>[]) ?? [];
          const ps = (msg.positions as Record<string, unknown>[]) ?? [];
          set((s) => {
            for (const b of balances) {
              if (!s.balance) break;
              const wallet = Number(b.wallet_balance);
              const row = s.balance.assets.find((a) => a.asset === b.asset);
              if (row) row.wallet_balance = wallet;
              if (b.asset === "USDT") s.balance.wallet_balance = wallet;
            }
            for (const u of ps) s.positions = mergeAccountPosition(s.positions, u);
          });
          syncSymbols();
          scheduleResync(); // liquidation price / available balance / TP-SL links come from the snapshot
          break;
        }
        case "order_update": {
          const raw = msg.order as Record<string, unknown>;
          if (!raw) break;
          const status = String(raw.status);
          const prev = get().orders.find((o) => o.id === Number(raw.order_id) && !o.isAlgo);
          const incoming = fromWsOrder(raw, prev);
          set((s) => {
            const i = s.orders.findIndex((o) => o.id === incoming.id && !o.isAlgo);
            if (ORDER_DONE.has(status)) {
              if (i >= 0) s.orders.splice(i, 1);
            } else if (i < 0) s.orders.unshift(incoming);
            else if (incoming.ut >= s.orders[i].ut) s.orders[i] = incoming;
          });
          announceOrder(msg, incoming.sym, status);
          syncSymbols();
          scheduleResync();
          void settlePending(incoming.id, status);
          break;
        }
        case "algo_update": {
          // Conditional (TP/SL, stop, trailing) orders live on the Algo API; this only keeps the tables in sync.
          // The fill after a trigger arrives as a regular order_update (and is announced there).
          const raw = msg.order as Record<string, unknown>;
          if (!raw) break;
          const incoming = fromWsOrder({ ...raw, is_algo: true });
          const status = String(raw.status);
          const final = msg.final === true || ORDER_DONE.has(status);
          set((s) => {
            const i = s.orders.findIndex((o) => o.id === incoming.id && o.isAlgo);
            if (final) {
              if (i >= 0) s.orders.splice(i, 1);
            } else if (i < 0) s.orders.unshift(incoming);
            else if (incoming.ut >= s.orders[i].ut) s.orders[i] = { ...incoming, t: s.orders[i].t };
          });
          if (status === "REJECTED" || status === "EXPIRED") {
            const reason = typeof msg.reason === "string" && msg.reason ? ` — ${msg.reason}` : "";
            if (!localCancelled.delete(incoming.id))
              get().toast("er", `Lệnh điều kiện bị ${status === "REJECTED" ? "từ chối" : "hết hạn"}`, `${incoming.sym} · #${incoming.id}${reason}`);
          }
          syncSymbols();
          scheduleResync();
          break;
        }
        case "leverage_update": {
          const sym = String(msg.symbol);
          const lv = Number(msg.leverage);
          set((s) => {
            s.lev[sym] = lv;
            s.positions.forEach((p) => p.sym === sym && (p.lev = lv));
          });
          break;
        }
        case "margin_call":
          get().toast("er", "CẢNH BÁO MARGIN CALL", "Vị thế sắp bị thanh lý. Hãy thêm ký quỹ hoặc giảm vị thế ngay.");
          break;
        case "status": {
          if (msg.stream === "user") {
            const bad = msg.state !== "connected";
            set((s) => void (s.wsNote = bad ? "Binance User Stream đang kết nối lại…" : ""));
          }
          break;
        }
        case "error":
          get().toast("er", msg.code ? `Lỗi realtime (${msg.code})` : "Lỗi realtime", String(msg.message ?? ""));
          break;
      }
    };

    const startSocket = (id: string) => {
      stopSocket();
      socket = new FuturesSocket(id, {
        onMessage: applyWs,
        onState: (state, note) =>
          set((s) => {
            s.wsState = state;
            if (state === "connecting" || state === "reconnecting") s.ping = 0;
            if (note) s.wsNote = note;
          }),
        onPing: (ms) => set((s) => void (s.ping = ms)),
        onFatal: (code, reason) => {
          set((s) => {
            s.wsState = "failed";
            s.wsNote = reason;
          });
          get().toast("er", `Mất kết nối realtime (${code})`, reason);
          if (code === 4401) void get().logout();
          else if (code === 4403 || code === 4404) void get().refreshAccounts();
        },
      });
      socket.setSymbols([get().sym]);
      sentSymbols = get().sym;
      socket.start();
    };

    const loadRules = async (testnet: boolean) => {
      if (get().rulesTestnet === testnet && Object.keys(get().rules).length) return;
      try {
        const info = await api.exchangeInfo(testnet);
        set((s) => {
          s.rules = Object.fromEntries(info.symbols.filter((x) => x.quote_asset === "USDT").map((x) => [x.symbol, x]));
          s.rulesTestnet = testnet;
          if (!s.rules[s.sym]) s.sym = s.rules["BTCUSDT"] ? "BTCUSDT" : Object.keys(s.rules)[0] ?? s.sym;
        });
      } catch (e) {
        get().fail("Không tải được danh sách symbol", e);
      }
    };

    const connectAccount = async (id: string | null) => {
      const seq = ++connSeq;
      stopSocket();
      set((s) => {
        s.acct = id;
        Object.assign(s, EMPTY_ACCOUNT_DATA);
      });
      const a = get().accounts.find((x) => x.id === id);
      if (!id || !a || !a.is_active) return;
      ls.set("acct", id);
      await loadRules(a.is_testnet);
      if (seq !== connSeq) return;
      startSocket(id);
      void get().loadRest();
      void get().refreshTicker();
    };

    return {
      authed: null,
      view: "terminal",
      sym: "BTCUSDT",
      recent: [],
      tab: "positions",
      hist: "orders",
      range: 30,
      hide: false,
      collapsed: false,
      theme: "dark",
      accounts: [],
      accountsLoaded: false,
      acct: null,
      rules: {},
      rulesTestnet: null,
      ...EMPTY_ACCOUNT_DATA,
      busy: {},
      toasts: [],
      pending: {},
      notify: DEFAULT_NOTIFY,
      setNotify: async (patch) => {
        const next = { ...get().notify, ...patch };
        if (patch.desktop) {
          const perm = await requestDesktopPermission();
          if (perm !== "granted") {
            next.desktop = false;
            get().toast("er", "Chưa bật được thông báo trình duyệt", perm === "unsupported" ? "Trình duyệt không hỗ trợ Notification." : "Bạn cần cho phép thông báo cho trang này trong cài đặt trình duyệt.");
          }
        }
        writeNotify(next);
        set((s) => {
          s.notify = next;
        });
      },
      toast: (type, title, msg, ms) =>
        set((s) => {
          s.toasts.push({ id: ++toastId, type, title, msg, ms });
          if (s.toasts.length > 5) s.toasts.shift();
        }),
      dismissToast: (id) =>
        set((s) => {
          s.toasts = s.toasts.filter((t) => t.id !== id);
        }),
      fail: (title, e) => {
        const { msg } = api.errorInfo(e);
        get().toast("er", errTitle(title, e), msg);
      },

      init: async () => {
        api.onSessionLost(() => {
          if (get().authed) {
            get().toast("in", "Phiên đăng nhập đã hết hạn", "Vui lòng đăng nhập lại.");
            void get().logout();
          }
        });
        const savedSym = ls.get("sym");
        if (savedSym) set({ sym: savedSym });
        set({ recent: parseRecent(ls.get("recentSyms")) });
        set({ pending: readPending(), notify: readNotify() });
        const ok = await api.restoreSession();
        set({ authed: ok });
        if (ok) await get().refreshAccounts();
      },
      login: async (u, p) => {
        try {
          await api.login(u, p);
        } catch (e) {
          get().fail("Đăng nhập thất bại", e);
          return false;
        }
        set({ authed: true });
        await get().refreshAccounts();
        return true;
      },
      logout: async () => {
        connSeq++;
        stopSocket();
        await api.logout();
        set((s) => {
          s.authed = false;
          s.accounts = [];
          s.accountsLoaded = false;
          s.acct = null;
          s.rules = {};
          s.rulesTestnet = null;
          Object.assign(s, EMPTY_ACCOUNT_DATA);
        });
      },
      refreshAccounts: async () => {
        try {
          const list = await accountsApi.list();
          set((s) => {
            s.accounts = list;
            s.accountsLoaded = true;
          });
        } catch (e) {
          get().fail("Không tải được danh sách tài khoản", e);
          return;
        }
        const s = get();
        const current = s.accounts.find((a) => a.id === s.acct && a.is_active);
        if (current) {
          if (s.wsState === "failed") void connectAccount(current.id);
          return;
        }
        const saved = s.accounts.find((a) => a.id === ls.get("acct") && a.is_active);
        const next = saved ?? s.accounts.find((a) => a.is_active);
        await connectAccount(next?.id ?? null);
      },
      switchAcct: (id) => {
        if (id === get().acct) return;
        void connectAccount(id);
        get().toast("in", "Đã chuyển tài khoản", get().accounts.find((a) => a.id === id)?.label);
      },

      setView: (v) => set({ view: v }),
      openChart: (sym) => {
        set({ view: "terminal" });
        get().setSym(sym);
        if (typeof document !== "undefined") requestAnimationFrame(() => document.querySelector("[data-od-id='chart-area']")?.scrollIntoView({ block: "nearest", behavior: "smooth" }));
      },
      setSym: (sym) => {
        const recent = pushRecent(get().recent, sym);
        set({ sym, recent });
        ls.set("sym", sym);
        ls.set("recentSyms", JSON.stringify(recent));
        syncSymbols();
        void get().refreshTicker();
        void loadSymbolConfig(sym);
      },
      setTab: (tab) => set({ tab }),
      setHist: (hist) => set({ hist }),
      setRange: (range) => set({ range }),
      toggleHide: () => set((s) => ({ hide: !s.hide })),
      toggleCollapsed: () => set((s) => ({ collapsed: !s.collapsed })),
      toggleTheme: () => set((s) => ({ theme: s.theme === "dark" ? "light" : "dark" })),

      refreshTicker: async () => {
        const a = account();
        const sym = get().sym;
        if (!a) return;
        try {
          const t = await marketApi.ticker(sym, a.is_testnet);
          set((s) => void (s.tickers[sym] = t));
        } catch {
          /* ticker is best effort; mark price keeps streaming */
        }
      },

      /** REST load of balance / positions / orders (initial paint, and fallback while the WS is down). */
      loadRest: async () => {
        const id = get().acct;
        if (!id) return;
        const [bal, pos, ord, mode] = await Promise.allSettled([
          futuresApi.balance(id),
          futuresApi.positions(id),
          futuresApi.openOrders(id),
          futuresApi.positionMode(id),
        ]);
        if (get().acct !== id) return;
        const failed = [bal, pos, ord].find((r) => r.status === "rejected") as PromiseRejectedResult | undefined;
        if (failed) get().fail("Không tải được dữ liệu tài khoản", failed.reason);
        set((s) => {
          if (get().wsState === "live" && s.loaded) return; // snapshot is newer than this REST data
          if (bal.status === "fulfilled") s.balance = bal.value;
          if (pos.status === "fulfilled") s.positions = pos.value.map(fromApiPosition);
          if (ord.status === "fulfilled") s.orders = ord.value.map(fromRestOrder);
          if (mode.status === "fulfilled") s.posMode = mode.value.dual_side_position ? "Hedge" : "One-Way";
          s.loaded = true;
        });
        if (mode.status === "fulfilled") set((s) => void (s.posMode = mode.value.dual_side_position ? "Hedge" : "One-Way"));
        if (pos.status === "fulfilled") learnSymbolSettings(pos.value.map(fromApiPosition));
        syncSymbols();
        void loadSymbolConfig(get().sym);
      },

      setMargMode: async (m) => {
        const id = needAcct();
        if (!id) return false;
        const sym = get().sym;
        const ok = await run("margin", "Đổi Margin mode thất bại", () => futuresApi.setMarginType(id, sym, m === "Isolated" ? "ISOLATED" : "CROSSED"));
        if (ok) {
          set((s) => void (s.marg[sym] = m));
          get().toast("ok", "Margin mode", `${sym}: ${m}`);
        }
        return ok;
      },
      togglePosMode: async () => {
        const id = needAcct();
        if (!id) return false;
        const hedge = get().posMode === "One-Way";
        const ok = await run("posmode", "Đổi Position Mode thất bại", () => futuresApi.setPositionMode(id, hedge));
        if (ok) {
          set((s) => void (s.posMode = hedge ? "Hedge" : "One-Way"));
          get().toast("in", "Position Mode", hedge ? "Hedge Mode: cho phép Long & Short đồng thời." : "One-Way Mode");
        }
        return ok;
      },
      setLev: async (v) => {
        const id = needAcct();
        if (!id) return false;
        const sym = get().sym;
        const ok = await run("leverage", "Đổi đòn bẩy thất bại", () => futuresApi.setLeverage(id, sym, v));
        if (ok) {
          set((s) => {
            s.lev[sym] = v;
            s.positions.forEach((p) => p.sym === sym && (p.lev = v));
          });
          get().toast("ok", "Đã đổi đòn bẩy", `${sym}: ${v}x`);
          scheduleResync();
        }
        return ok;
      },

      placeOrder: async ({ side, form, price, coin }) => {
        const id = needAcct();
        if (!id) return false;
        const s = get();
        const sym = s.sym;
        const type = ORDER_TYPE[form.type];
        const size = num(form.size);
        if (size <= 0 || coin <= 0) {
          s.toast("er", "Khối lượng không hợp lệ", "Nhập Size hoặc chọn % khả dụng.");
          return false;
        }
        const dd = side === "buy" ? 1 : -1;
        const lev = s.lev[sym] || 1;
        const dp = dpOf(sym);
        const working = form.trig === "Mark" ? "MARK_PRICE" : "CONTRACT_PRICE";

        const body: api.OrderBody = { symbol: sym, side: side === "buy" ? "BUY" : "SELL", type };
        if (form.unit === "USDT") body.quote_amount = dstr(size);
        else body.quantity = dstr(size);
        if (type === "LIMIT" || type === "STOP") {
          if (!num(form.price)) {
            s.toast("er", "Thiếu giá", "Nhập giá cho lệnh Limit.");
            return false;
          }
          body.price = dstr(num(form.price));
          body.time_in_force = "GTC";
        }
        if (type === "STOP" || type === "STOP_MARKET") {
          if (!num(form.stop)) {
            s.toast("er", "Thiếu giá kích hoạt", "Nhập Trigger price cho lệnh Stop.");
            return false;
          }
          body.stop_price = dstr(num(form.stop));
          body.working_type = working;
        }
        if (type === "TRAILING_STOP_MARKET") {
          body.callback_rate = dstr(num(form.callback) || 1);
          if (num(form.activation)) body.activation_price = dstr(num(form.activation));
          body.working_type = working;
        }
        if (s.posMode === "Hedge") {
          // hedge mode rejects reduceOnly: closing a LONG means SELL on the LONG leg
          body.position_side = form.reduce ? (side === "buy" ? "SHORT" : "LONG") : side === "buy" ? "LONG" : "SHORT";
        } else if (form.reduce) body.reduce_only = true;

        let tpP = 0;
        let slP = 0;
        if (form.tpsl && !form.reduce) {
          const isLong = dd > 0;
          const tp = num(form.tp);
          const sl = num(form.sl);
          // same reference the backend validates against: order price, else trigger / activation, else the market price
          const ref = type === "LIMIT" || type === "STOP" ? num(form.price) : type === "STOP_MARKET" ? num(form.stop) : type === "TRAILING_STOP_MARKET" ? num(form.activation) || price : price;
          tpP = tp ? (form.tpMode === "price" ? tp : roiToPrice("tp", isLong, ref, tp, lev)) : 0;
          slP = sl ? (form.tpMode === "price" ? sl : roiToPrice("sl", isLong, ref, sl, lev)) : 0;
          const issue = checkTpSl(isLong, tpP, slP, ref, type === "MARKET" ? "giá hiện tại" : "giá vào lệnh");
          if (issue) {
            s.toast("er", issue.title, issue.msg);
            return false;
          }
          // The backend can only attach TP/SL (closePosition conditionals) to entry orders; conditional/trailing entries
          // and anything Binance refuses before the position exists are held here and placed when the entry fills.
          if (type === "MARKET" || type === "LIMIT" || type === "STOP") {
            if (tpP) body.take_profit = { stop_price: tpP.toFixed(dp), working_type: working };
            if (slP) body.stop_loss = { stop_price: slP.toFixed(dp), working_type: working };
          }
        }

        let res: Awaited<ReturnType<typeof futuresApi.placeOrder>> | undefined;
        const ok = await run("place", "Đặt lệnh thất bại", async () => {
          res = await futuresApi.placeOrder(id, body);
        });
        if (!ok || !res) return false;
        const qty = res.normalized?.quantity ?? dstr(coin, 8);
        get().toast("ok", type === "MARKET" ? "Market order đã gửi" : "Đặt lệnh thành công", `${form.type} ${side === "buy" ? "Buy" : "Sell"} ${qty} ${baseOf(sym)}`);

        const orderId = Number(res.order?.orderId);
        const entryFilled = String(res.order?.status) === "FILLED";
        const tpErr = res.take_profit_error;
        const slErr = res.stop_loss_error;
        const direct = !!body.take_profit || !!body.stop_loss;
        const hold = { tp: 0, sl: 0 };
        const canHold = type !== "MARKET" && !entryFilled;
        if (tpP && (!direct || (tpErr && canHold))) hold.tp = tpP;
        if (slP && (!direct || (slErr && canHold))) hold.sl = slP;
        for (const [label, err, held] of [["TP", tpErr, hold.tp], ["SL", slErr, hold.sl]] as const) {
          if (err && !held) get().toast("er", errTitle(`Đặt ${label} thất bại`, { code: null, ...err }), err.detail ?? err.message ?? "");
        }
        if ((hold.tp || hold.sl) && orderId) {
          get().setPending(orderId, hold.tp, hold.sl, working, { sym, side, positionSide: (body.position_side as PendingTpSl["positionSide"] | undefined) ?? "BOTH" });
          const why = [tpErr, slErr].find(Boolean);
          get().toast(
            "in",
            "TP/SL sẽ đặt khi lệnh khớp",
            `Binance không nhận TP/SL khi chưa có vị thế${why ? ` (${why.detail ?? why.message ?? ""})` : ""}. Hệ thống tự gửi TP/SL ngay khi lệnh khớp — hãy giữ trang này mở.`,
          );
        }
        set((st) => void (st.tab = type === "MARKET" ? "positions" : "orders"));
        if (get().wsState !== "live") void get().loadRest();
        return true;
      },

      setPending: (orderId, tp, sl, workingType, ctx) => {
        const acct = get().acct;
        const o = get().orders.find((x) => x.id === orderId);
        const prior = acct ? get().pending[pendingKey(acct, orderId)] : undefined;
        const ref = ctx ?? o ?? (prior ? { sym: prior.sym, side: prior.side, positionSide: prior.positionSide } : undefined);
        if (!acct || !ref) return;
        const key = pendingKey(acct, orderId);
        if (!tp && !sl) return dropPending([key]);
        set((s) => {
          s.pending[key] = { acct, orderId, sym: ref.sym, side: ref.side, positionSide: ref.positionSide, tp, sl, workingType, at: prior?.at ?? Date.now() };
        });
        writePending(get().pending);
      },

      editTpSl: async (id, tp, sl) => {
        const acct = needAcct();
        const p = findPos(id);
        if (!acct || !p) return false;
        if (!tp && !sl && !p.tp && !p.sl) return true;
        const wt = (x: typeof p.tp) => x?.workingType ?? "MARK_PRICE";
        const ok = await run("tpsl:" + id, "Cập nhật TP/SL thất bại", () =>
          futuresApi.setTpSl(acct, {
            symbol: p.sym,
            position_side: psArg(p),
            take_profit: tp ? { stop_price: dstr(tp), working_type: wt(p.tp) } : undefined,
            stop_loss: sl ? { stop_price: dstr(sl), working_type: wt(p.sl) } : undefined,
            cancel_take_profit: !tp && !!p.tp,
            cancel_stop_loss: !sl && !!p.sl,
          }),
        );
        if (ok) {
          const dp = dpOf(p.sym);
          get().toast("ok", "Cập nhật TP/SL thành công", `${p.sym}: TP ${tp ? fmt(tp, dp) : "—"} · SL ${sl ? fmt(sl, dp) : "—"}`);
          scheduleResync();
        }
        return ok;
      },
      removeCond: async (id, kind) => {
        const acct = needAcct();
        const p = findPos(id);
        if (!acct || !p) return false;
        const ok = await run("tpsl:" + id + kind, "Hủy " + kind.toUpperCase() + " thất bại", () =>
          futuresApi.setTpSl(acct, {
            symbol: p.sym,
            position_side: psArg(p),
            cancel_take_profit: kind === "tp",
            cancel_stop_loss: kind === "sl",
          }),
        );
        if (ok) {
          get().toast("ok", "Đã hủy " + kind.toUpperCase(), p.sym);
          scheduleResync();
        }
        return ok;
      },
      closeMarket: async (id, qty) => {
        const acct = needAcct();
        const p = findPos(id);
        if (!acct || !p) return false;
        const partial = !!qty && qty < p.size;
        const ok = await run("close:" + id, "Đóng vị thế thất bại", () =>
          futuresApi.closePosition(acct, {
            symbol: p.sym,
            position_side: psArg(p),
            type: "MARKET",
            ...(partial ? { quantity: dstr(qty!) } : { percent: "100" }),
          }),
        );
        if (ok) get().toast("ok", "Đã gửi lệnh đóng vị thế (Market)", partial ? `${p.sym} · ${dstr(qty!)}` : p.sym);
        return ok;
      },
      closeLimit: async (id, price, qty) => {
        const acct = needAcct();
        const p = findPos(id);
        if (!acct || !p) return false;
        if (qty <= 0 || qty > p.size * (1 + 1e-9) || price <= 0) {
          get().toast("er", "Giá trị không hợp lệ", "Kiểm tra giá và số lượng đóng (không vượt quá vị thế).");
          return false;
        }
        const ok = await run("close:" + id, "Đặt lệnh đóng Limit thất bại", () =>
          futuresApi.closePosition(acct, {
            symbol: p.sym,
            position_side: psArg(p),
            type: "LIMIT",
            ...(qty >= p.size ? { percent: "100" } : { quantity: dstr(qty) }),
            price: dstr(price),
          }),
        );
        if (ok) {
          get().toast("ok", "Đặt lệnh đóng Limit", `${p.sym} · ${dstr(Math.min(qty, p.size))} @ ${fmt(price, dpOf(p.sym))}`);
          set((s) => void (s.tab = "orders"));
        }
        return ok;
      },
      closeAll: async () => {
        const acct = needAcct();
        if (!acct) return false;
        let res: unknown;
        const ok = await run("closeall", "Đóng tất cả vị thế thất bại", async () => {
          res = await futuresApi.closeAll(acct);
        });
        if (!ok) return false;
        const r = res as { total: number; closed: number; failed: number; results: { symbol: string; status: string; error?: { code: number | null; message: string } }[] };
        if (r.failed > 0) {
          get().toast("er", `Đóng ${r.closed}/${r.total} vị thế`, "Một số vị thế không đóng được:");
          r.results.filter((x) => x.status === "failed").forEach((x) => get().toast("er", `${x.symbol}${x.error?.code ? ` (${x.error.code})` : ""}`, x.error?.message));
        } else get().toast("ok", "Đã đóng tất cả vị thế", `${r.closed} vị thế (Market)`);
        return true;
      },
      cancelAll: async () => {
        const acct = needAcct();
        if (!acct) return false;
        const syms = Array.from(new Set(get().orders.map((o) => o.sym)));
        const symOrders = get().orders.map((o) => [o.id, o.sym] as const);
        symOrders.forEach(([id]) => localCancelled.add(id));
        const results: PromiseSettledResult<unknown>[] = [];
        const ok = await run("cancelall", "Hủy tất cả lệnh thất bại", async () => {
          results.push(...(await Promise.allSettled(syms.map((sy) => futuresApi.cancelAll(acct, sy)))));
        });
        if (!ok) symOrders.forEach(([id]) => localCancelled.delete(id));
        if (!ok) return false;
        const bad = results.map((r, i) => ({ r, sym: syms[i] })).filter((x) => x.r.status === "rejected");
        const okSyms = new Set(syms.filter((_, i) => results[i].status === "fulfilled"));
        symOrders.filter(([, sy]) => !okSyms.has(sy)).forEach(([id]) => localCancelled.delete(id));
        dropPending(Object.entries(get().pending).filter(([, p]) => p.acct === acct && okSyms.has(p.sym)).map(([k]) => k));
        bad.forEach((x) => get().fail(`Hủy lệnh ${x.sym} thất bại`, (x.r as PromiseRejectedResult).reason));
        if (bad.length < syms.length) get().toast("ok", "Đã hủy tất cả lệnh", `${syms.length - bad.length}/${syms.length} hợp đồng`);
        return bad.length === 0;
      },
      cancelOrder: async (oid) => {
        const acct = needAcct();
        const o = get().orders.find((x) => x.id === oid);
        if (!acct || !o) return false;
        localCancelled.add(oid); // the WS CANCELED event can beat the REST response
        const ok = await run("cancel:" + oid, "Hủy lệnh thất bại", () => futuresApi.cancelOrder(acct, oid, o.sym, !!o.isAlgo));
        if (!ok) localCancelled.delete(oid);
        if (ok) {
          dropPending([pendingKey(acct, oid)]);
          get().toast("ok", "Đã hủy lệnh", `${o.sym} · #${oid}`);
        }
        return ok;
      },
      modifyOrder: async (oid, price, amt, extra) => {
        const acct = needAcct();
        const o = get().orders.find((x) => x.id === oid);
        if (!acct || !o) return false;
        const side = o.side === "buy" ? "BUY" : "SELL";
        if (o.isAlgo) {
          // Algo orders cannot be amended in place: the backend cancels and re-places them (restoring the old one on failure).
          const body: Parameters<typeof futuresApi.amendOrder>[2] = { symbol: o.sym, side, is_algo: true };
          if (extra?.stop && extra.stop > 0) body.stop_price = dstr(extra.stop);
          if (extra?.callback && extra.callback > 0) body.callback_rate = dstr(extra.callback);
          if (extra?.activation && extra.activation > 0) body.activation_price = dstr(extra.activation);
          if (!o.closePosition && amt > 0) body.quantity = dstr(amt);
          if (price > 0 && (o.type === "STOP" || o.type === "TAKE_PROFIT")) body.price = dstr(price);
          if (extra?.workingType) body.working_type = extra.workingType;
          const ok = await run("modify:" + oid, "Sửa lệnh điều kiện thất bại", () => futuresApi.amendOrder(acct, oid, body));
          if (ok) {
            get().toast("ok", "Đã sửa lệnh điều kiện", `${o.sym} @ ${fmt(extra?.stop || o.stop, dpOf(o.sym))} (hủy + đặt lại)`);
            scheduleResync();
          }
          return ok;
        }
        if (price <= 0 || amt <= o.filled) {
          get().toast("er", "Giá trị không hợp lệ", "Amount phải lớn hơn phần đã khớp.");
          return false;
        }
        const ok = await run("modify:" + oid, "Sửa lệnh thất bại", () =>
          futuresApi.amendOrder(acct, oid, { symbol: o.sym, side, quantity: dstr(amt), price: dstr(price) }),
        );
        if (ok) get().toast("ok", "Sửa lệnh thành công", `${o.sym} @ ${fmt(price, dpOf(o.sym))}`);
        return ok;
      },
      adjustMargin: async (id, v, add) => {
        const acct = needAcct();
        const p = findPos(id);
        if (!acct || !p) return false;
        if (v <= 0) {
          get().toast("er", "Số tiền không hợp lệ");
          return false;
        }
        const ok = await run("margin:" + id, add ? "Thêm ký quỹ thất bại" : "Giảm ký quỹ thất bại", () =>
          futuresApi.adjustMargin(acct, { symbol: p.sym, amount: dstr(v), action: add ? "add" : "reduce", position_side: psArg(p) }),
        );
        if (ok) {
          get().toast("ok", add ? "Đã thêm ký quỹ" : "Đã giảm ký quỹ", `${p.sym}: ${fmt(v)} USDT`);
          scheduleResync();
        }
        return ok;
      },

      saveKey: async (id, f) => {
        const mode = f.testnet;
        let saved: ApiAccount | undefined;
        const ok = await run("savekey", id ? "Cập nhật API Key thất bại" : "Thêm API Key thất bại", async () => {
          if (id) {
            const body: api.AccountInput = { label: f.label };
            if (f.rotate) Object.assign(body, { api_key: f.key.trim(), api_secret: f.secret.trim(), is_testnet: mode });
            saved = await accountsApi.update(id, body);
          } else {
            saved = await accountsApi.create({ label: f.label, api_key: f.key.trim(), api_secret: f.secret.trim(), is_testnet: mode, is_active: true });
          }
        });
        if (!ok || !saved) return false;
        get().toast("ok", id ? "Đã cập nhật API Key" : "Đã thêm API Key", f.label);
        const wasCurrent = id === get().acct;
        if (wasCurrent && f.rotate) set((s) => void (s.rulesTestnet = null));
        await get().refreshAccounts();
        if (!id && saved) void get().testKey(saved.id);
        return true;
      },
      toggleKey: async (id) => {
        const a = get().accounts.find((x) => x.id === id);
        if (!a) return;
        const ok = await run("toggle:" + id, "Đổi trạng thái key thất bại", () => accountsApi.update(id, { is_active: !a.is_active }));
        if (!ok) return;
        get().toast("in", a.is_active ? "Key đã tắt" : "Key đã bật", a.label);
        if (a.is_active && id === get().acct) await connectAccount(null);
        await get().refreshAccounts();
      },
      testKey: async (id) => {
        const a = get().accounts.find((x) => x.id === id);
        let r: Awaited<ReturnType<typeof accountsApi.test>> | undefined;
        const ok = await run("test:" + id, "Test kết nối thất bại", async () => {
          r = await accountsApi.test(id);
        });
        if (!ok || !r) return;
        if (r.ok) get().toast("ok", "Kết nối thành công", `${a?.label ?? ""} · Enable Futures ✓`);
        else get().toast("er", r.binance_code ? `Kết nối thất bại (${r.binance_code})` : "Kết nối thất bại", r.message);
        try {
          const list = await accountsApi.list();
          set((s) => void (s.accounts = list));
        } catch {
          /* list refresh is cosmetic (last verified time) */
        }
      },
      deleteKey: async (id) => {
        const a = get().accounts.find((x) => x.id === id);
        const ok = await run("delete:" + id, "Xóa API Key thất bại", () => accountsApi.remove(id));
        if (!ok) return false;
        get().toast("in", "Đã xóa API Key", a?.label);
        if (id === get().acct) await connectAccount(null);
        await get().refreshAccounts();
        return true;
      },
    };
  }),
);

export const useActiveAccount = () => useStore((s) => s.accounts.find((a) => a.id === s.acct && a.is_active));
export const dpFor = (rules: Record<string, SymbolRules>, sym: string) => rules[sym]?.price_precision ?? 2;
export const baseFor = (rules: Record<string, SymbolRules>, sym: string) => rules[sym]?.base_asset ?? sym.replace(/USDT$/, "");
