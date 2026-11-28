/**
 * Fill / order-event notifications: classification of `order_update` events (entry, TP, SL, close, liquidation/ADL,
 * cancel, reject), message building, de-duplication and user settings. Pure logic (no React / store imports) so it can
 * be unit-tested with `npm test`; the store only wires it to WebSocket messages.
 */

export type NotifyKind = "entry" | "tp" | "sl" | "close" | "liq" | "cancel" | "reject";
export type FillKind = "entry" | "tp" | "sl" | "close" | "liq" | "adl";

export interface NotifySettings {
  entry: boolean;
  tp: boolean;
  sl: boolean;
  close: boolean;
  liq: boolean;
  cancel: boolean;
  reject: boolean;
  partial: boolean;
  sound: boolean;
  desktop: boolean;
}

export const DEFAULT_NOTIFY: NotifySettings = {
  entry: true,
  tp: true,
  sl: true,
  close: true,
  liq: true,
  cancel: false,
  reject: true,
  partial: true,
  sound: true,
  desktop: false,
};

export const NOTIFY_LABEL: Record<NotifyKind, string> = {
  entry: "Khớp lệnh vào (Entry)",
  tp: "Chốt lời (TP)",
  sl: "Cắt lỗ (SL / Trailing)",
  close: "Đóng vị thế khác (Limit / Market)",
  liq: "Thanh lý / ADL",
  cancel: "Lệnh bị hủy / hết hạn",
  reject: "Lệnh bị từ chối",
};

const LS_KEY = "term.notify";

export function readNotify(): NotifySettings {
  if (typeof window === "undefined") return { ...DEFAULT_NOTIFY };
  try {
    const raw = JSON.parse(window.localStorage.getItem(LS_KEY) ?? "{}");
    const out = { ...DEFAULT_NOTIFY };
    for (const k of Object.keys(out) as (keyof NotifySettings)[]) if (typeof raw?.[k] === "boolean") out[k] = raw[k];
    return out;
  } catch {
    return { ...DEFAULT_NOTIFY };
  }
}

export function writeNotify(s: NotifySettings) {
  if (typeof window !== "undefined") window.localStorage.setItem(LS_KEY, JSON.stringify(s));
}

type Raw = Record<string, unknown>;
const n = (v: unknown) => {
  const x = Number(v);
  return Number.isFinite(x) ? x : 0;
};
const s = (v: unknown) => (v == null ? "" : String(v));

/** Entry vs TP / SL / close / liquidation for a trade event, from the exchange's own order fields. */
export function classifyFill(o: Raw): FillKind {
  const cid = s(o.client_order_id);
  if (cid.startsWith("adl_autoclose")) return "adl";
  if (cid.startsWith("autoclose-") || cid.startsWith("settlement_autoclose-")) return "liq";
  const type = s(o.original_type || o.order_type);
  const closing = !!o.reduce_only || !!o.close_position;
  if (type.startsWith("TAKE_PROFIT") && closing) return "tp";
  if ((type.startsWith("STOP") || type === "TRAILING_STOP_MARKET") && closing) return "sl";
  if (closing) return "close";
  const side = s(o.side).toUpperCase();
  const ps = s(o.position_side).toUpperCase();
  // hedge mode: BUY on LONG / SELL on SHORT opens, the opposite reduces
  if (ps === "LONG" || ps === "SHORT") return (side === "BUY") === (ps === "LONG") ? "entry" : "close";
  // one-way mode: a fill that realises PnL reduced a position
  return n(o.realized_pnl) !== 0 ? "close" : "entry";
}

/** Bounded set of already-announced events (survives reconnects / replayed or duplicated messages). */
export class Deduper {
  private seen = new Set<string>();
  private cap: number;
  constructor(cap = 600) {
    this.cap = cap;
  }
  /** True the first time `key` is seen. */
  first(key: string): boolean {
    if (this.seen.has(key)) return false;
    this.seen.add(key);
    if (this.seen.size > this.cap) this.seen.delete(this.seen.values().next().value as string);
    return true;
  }
  clear() {
    this.seen.clear();
  }
}

export interface Notice {
  kind: NotifyKind;
  tone: "ok" | "er" | "in";
  title: string;
  body: string;
  key: string;
}

export interface NoticeCtx {
  account: string;
  dp: number;
  base: string;
  now?: number;
}

/** Events older than this are history (e.g. replayed after a reconnect), not news. */
export const STALE_EVENT_MS = 120_000;

const nf = (v: number, d: number) => v.toLocaleString("en-US", { minimumFractionDigits: d, maximumFractionDigits: d });
const signed = (v: number) => (v >= 0 ? "+" : "−") + nf(Math.abs(v), 2);
const qtyStr = (v: number) => v.toLocaleString("en-US", { maximumFractionDigits: 8 });

const FILL_TITLE: Record<FillKind, string> = {
  entry: "Entry đã khớp",
  tp: "Chốt lời (TP) đã khớp",
  sl: "Cắt lỗ (SL) đã khớp",
  close: "Đóng vị thế đã khớp",
  liq: "BỊ THANH LÝ",
  adl: "Bị ADL (giảm vị thế tự động)",
};

/**
 * Turns one `order_update` message into a notification, or null when there is nothing to announce (not a fill /
 * terminal event, duplicate, stale, or just bookkeeping). Realised PnL of partial fills is accumulated per order.
 */
export class OrderNotifier {
  private dedupe = new Deduper();
  private pnl = new Map<string, number>();

  reset() {
    this.dedupe.clear();
    this.pnl.clear();
  }

  describe(msg: Raw, acct: string, ctx: NoticeCtx, settings: NotifySettings): Notice | null {
    const o = msg.order as Raw | undefined;
    if (!o) return null;
    const status = s(o.status);
    const exec = s(msg.execution_type);
    const eventTime = n(msg.event_time);
    const now = ctx.now ?? Date.now();
    const stale = eventTime > 0 && now - eventTime > STALE_EVENT_MS;
    const orderId = s(o.order_id);
    const sym = s(o.symbol);
    const sideTxt = s(o.side).toUpperCase() === "BUY" ? "Buy" : "Sell";
    const ps = s(o.position_side).toUpperCase();
    const head = `${ctx.account} · ${sym} ${sideTxt}${ps === "LONG" || ps === "SHORT" ? ` (${ps})` : ""}`;

    const isFill = (exec === "TRADE" || exec === "CALCULATED" || exec === "") && (status === "FILLED" || status === "PARTIALLY_FILLED") && n(o.last_filled_qty || o.filled_qty) > 0;
    if (isFill) {
      const tradeId = s(o.trade_id);
      const key = `${acct}:${orderId}:${tradeId || `${status}:${n(o.filled_qty)}`}`;
      if (!this.dedupe.first(key)) return null;
      const pnlKey = `${acct}:${orderId}`;
      const total = (this.pnl.get(pnlKey) ?? 0) + n(o.realized_pnl);
      if (status === "FILLED") this.pnl.delete(pnlKey);
      else this.pnl.set(pnlKey, total);
      if (stale) return null;

      const fk = classifyFill(o);
      const kind: NotifyKind = fk === "adl" ? "liq" : fk;
      const partial = status === "PARTIALLY_FILLED";
      if (!settings[kind] || (partial && !settings.partial)) return null;

      const qty = partial ? n(o.last_filled_qty) : n(o.filled_qty);
      const price = partial ? n(o.last_filled_price) || n(o.avg_price) : n(o.avg_price) || n(o.last_filled_price) || n(o.price);
      const parts = [head, `${qtyStr(qty)} ${ctx.base} @ ${nf(price, ctx.dp)}`, `≈ ${nf(qty * price, 2)} USDT`];
      if (partial) parts.push(`đã khớp ${qtyStr(n(o.filled_qty))}/${qtyStr(n(o.quantity))}`);
      if (fk !== "entry" && (total !== 0 || status === "FILLED")) parts.push(`PnL ${signed(total)} USDT`);
      const fee = n(o.commission);
      if (fee > 0 && s(o.commission_asset) === "USDT") parts.push(`phí ${nf(fee, 4)} USDT`);
      const tone: Notice["tone"] = fk === "entry" ? "in" : fk === "tp" ? "ok" : fk === "close" ? (total < 0 ? "er" : "ok") : "er";
      return { kind, tone, title: FILL_TITLE[fk] + (partial ? " (một phần)" : ""), body: parts.join(" · "), key };
    }

    if (status === "CANCELED" || status === "EXPIRED" || status === "EXPIRED_IN_MATCH" || status === "REJECTED") {
      if (status === "EXPIRED" && s(o.original_type) === "MARKET") return null;
      const key = `${acct}:${orderId}:${status}`;
      if (!this.dedupe.first(key) || stale) return null;
      const kind: NotifyKind = status === "REJECTED" ? "reject" : "cancel";
      if (!settings[kind]) return null;
      const type = s(o.original_type || o.order_type);
      const what = status === "REJECTED" ? "Lệnh bị từ chối" : status === "CANCELED" ? "Lệnh đã bị hủy" : "Lệnh hết hạn";
      const price = n(o.price) || n(o.stop_price);
      const body = [head, type, `${qtyStr(n(o.quantity))} ${ctx.base}`, price ? `@ ${nf(price, ctx.dp)}` : "", `#${orderId}`].filter(Boolean).join(" · ");
      return { kind, tone: status === "REJECTED" ? "er" : "in", title: what, body, key };
    }
    return null;
  }
}

/* ---------- browser side effects (no-ops outside the browser) ---------- */

let audio: AudioContext | null = null;

const TONES: Record<NotifyKind, number[]> = {
  entry: [660, 880],
  tp: [784, 988, 1175],
  sl: [440, 330],
  close: [660],
  liq: [330, 262, 330, 262],
  cancel: [440],
  reject: [330, 247],
};

export function playTone(kind: NotifyKind) {
  if (typeof window === "undefined") return;
  try {
    const AC = window.AudioContext ?? (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
    if (!AC) return;
    audio ??= new AC();
    if (audio.state === "suspended") void audio.resume();
    const ctx = audio;
    TONES[kind].forEach((f, i) => {
      const t0 = ctx.currentTime + i * 0.14;
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.frequency.value = f;
      osc.type = "sine";
      gain.gain.setValueAtTime(0.0001, t0);
      gain.gain.exponentialRampToValueAtTime(0.18, t0 + 0.02);
      gain.gain.exponentialRampToValueAtTime(0.0001, t0 + 0.16);
      osc.connect(gain).connect(ctx.destination);
      osc.start(t0);
      osc.stop(t0 + 0.18);
    });
  } catch {
    /* audio is best-effort (autoplay policy) */
  }
}

export const desktopSupported = () => typeof window !== "undefined" && "Notification" in window;
export const desktopPermission = (): NotificationPermission | "unsupported" => (desktopSupported() ? Notification.permission : "unsupported");

export async function requestDesktopPermission(): Promise<NotificationPermission | "unsupported"> {
  if (!desktopSupported()) return "unsupported";
  if (Notification.permission !== "default") return Notification.permission;
  try {
    return await Notification.requestPermission();
  } catch {
    return Notification.permission;
  }
}

/** OS notification, only while the tab is in the background (otherwise the in-app toast is enough). */
export function showDesktop(notice: Notice, force = false) {
  if (!desktopSupported() || Notification.permission !== "granted") return;
  if (!force && typeof document !== "undefined" && document.visibilityState === "visible" && document.hasFocus()) return;
  try {
    new Notification(notice.title, { body: notice.body, tag: notice.key, requireInteraction: notice.kind === "liq" });
  } catch {
    /* some mobile browsers only allow ServiceWorker notifications */
  }
}
