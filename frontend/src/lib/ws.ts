import { accessTokenExpiresAt, forceRefreshToken, getAccessToken, wsBaseUrl } from "./api";
import type { WsState } from "./types";

export interface WsMessage {
  type: string;
  ts?: number;
  [k: string]: unknown;
}

export interface SocketHandlers {
  onMessage: (msg: WsMessage) => void;
  onState: (state: WsState, note?: string) => void;
  onPing: (ms: number) => void;
  /** The server closed with a code we must not retry (4401 after failed refresh, 4403, 4404, 4502). */
  onFatal: (code: number, reason: string) => void;
}

const NO_RETRY = new Set([4403, 4404, 4502]);
const PING_EVERY_MS = 20_000;
const STALE_AFTER_MS = 75_000;
const BACKOFF_BASE_MS = 1_000;
const BACKOFF_MAX_MS = 30_000;

/** Exponential backoff with equal jitter: [d/2, d] where d = min(max, base * 2^attempt). */
export function backoffDelay(attempt: number, rand = Math.random): number {
  const d = Math.min(BACKOFF_MAX_MS, BACKOFF_BASE_MS * 2 ** attempt);
  return d / 2 + rand() * (d / 2);
}

export const FATAL_MESSAGES: Record<number, string> = {
  4401: "Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.",
  4403: "Tài khoản này đang bị tắt (inactive). Hãy bật lại trong Admin / API Keys.",
  4404: "Tài khoản không tồn tại hoặc đã bị xóa.",
  4502: "Binance từ chối API Key khi mở User Data Stream. Kiểm tra key, quyền Futures và IP whitelist.",
};

export class FuturesSocket {
  private ws: WebSocket | null = null;
  private stopped = false;
  private attempt = 0;
  private authRetries = 0;
  private symbols: string[] | null = null;
  private timers = new Set<ReturnType<typeof setTimeout>>();
  private pingTimer: ReturnType<typeof setInterval> | null = null;
  private lastPingAt = 0;
  private lastRx = 0;
  private reconnectTimer: ReturnType<typeof setTimeout> | null = null;
  private authTimer: ReturnType<typeof setTimeout> | null = null;

  constructor(
    private accountId: string,
    private h: SocketHandlers,
  ) {}

  start() {
    this.stopped = false;
    void this.connect(false);
  }

  stop() {
    this.stopped = true;
    this.clearTimers();
    const ws = this.ws;
    this.ws = null;
    if (ws) {
      ws.onopen = ws.onmessage = ws.onclose = ws.onerror = null;
      try {
        ws.close(1000, "client_stop");
      } catch {
        /* already closed */
      }
    }
  }

  setSymbols(symbols: string[] | null) {
    this.symbols = symbols;
    this.send({ op: "set_symbols", symbols });
  }

  resync() {
    this.send({ op: "resync" });
  }

  private send(obj: unknown) {
    if (this.ws?.readyState === WebSocket.OPEN) this.ws.send(JSON.stringify(obj));
  }

  private clearTimers() {
    if (this.reconnectTimer) clearTimeout(this.reconnectTimer);
    if (this.authTimer) clearTimeout(this.authTimer);
    if (this.pingTimer) clearInterval(this.pingTimer);
    this.reconnectTimer = this.authTimer = this.pingTimer = null;
  }

  private async connect(reconnecting: boolean) {
    if (this.stopped) return;
    this.h.onState(reconnecting ? "reconnecting" : "connecting");
    const token = await getAccessToken();
    if (this.stopped) return;
    if (!token) {
      this.h.onFatal(4401, FATAL_MESSAGES[4401]);
      return;
    }
    let ws: WebSocket;
    try {
      ws = new WebSocket(`${wsBaseUrl()}/ws/futures/${this.accountId}`, ["bearer", token]);
    } catch {
      this.scheduleReconnect();
      return;
    }
    this.ws = ws;
    ws.onopen = () => {
      this.lastRx = Date.now();
      if (this.symbols !== null) this.send({ op: "set_symbols", symbols: this.symbols });
      this.startHeartbeat();
      this.scheduleAuthRenewal();
    };
    ws.onmessage = (ev) => {
      this.lastRx = Date.now();
      let msg: WsMessage;
      try {
        msg = JSON.parse(String(ev.data));
      } catch {
        return;
      }
      if (msg.type === "snapshot") {
        this.attempt = 0;
        this.authRetries = 0;
        this.h.onState("live");
      } else if (msg.type === "pong") {
        if (this.lastPingAt) this.h.onPing(Date.now() - this.lastPingAt);
        return;
      } else if (msg.type === "auth_ok") {
        this.scheduleAuthRenewal();
        return;
      } else if (msg.type === "ping") {
        return;
      }
      this.h.onMessage(msg);
    };
    ws.onerror = () => {
      /* the close event that follows drives reconnection */
    };
    ws.onclose = (ev) => {
      if (this.ws !== ws) return;
      this.ws = null;
      if (this.pingTimer) clearInterval(this.pingTimer);
      if (this.authTimer) clearTimeout(this.authTimer);
      if (this.stopped) return;
      void this.handleClose(ev.code);
    };
  }

  private async handleClose(code: number) {
    if (NO_RETRY.has(code)) {
      this.h.onState("failed", FATAL_MESSAGES[code]);
      this.h.onFatal(code, FATAL_MESSAGES[code]);
      return;
    }
    if (code === 4401) {
      // token expired/invalid: refresh once and reconnect; give up when it keeps failing
      if (this.authRetries++ < 2 && (await forceRefreshToken())) {
        void this.connect(true);
        return;
      }
      this.h.onState("failed", FATAL_MESSAGES[4401]);
      this.h.onFatal(4401, FATAL_MESSAGES[4401]);
      return;
    }
    // 1013 (slow client), 1001 (server restart / credentials changed), 1006 (network) …
    this.scheduleReconnect();
  }

  private scheduleReconnect() {
    if (this.stopped) return;
    this.h.onState("reconnecting");
    const delay = backoffDelay(this.attempt++);
    this.reconnectTimer = setTimeout(() => void this.connect(true), delay);
  }

  private startHeartbeat() {
    if (this.pingTimer) clearInterval(this.pingTimer);
    this.pingTimer = setInterval(() => {
      if (Date.now() - this.lastRx > STALE_AFTER_MS) {
        this.ws?.close(4000, "stale"); // triggers the reconnect path
        return;
      }
      this.lastPingAt = Date.now();
      this.send({ op: "ping" });
    }, PING_EVERY_MS);
    this.lastPingAt = Date.now();
    this.send({ op: "ping" });
  }

  /** Renew the session shortly before the access token that opened it expires. */
  private scheduleAuthRenewal() {
    if (this.authTimer) clearTimeout(this.authTimer);
    const exp = accessTokenExpiresAt();
    const wait = Math.max(5_000, exp - Date.now() - 60_000);
    this.authTimer = setTimeout(async () => {
      const token = await forceRefreshToken();
      if (token) this.send({ op: "auth", token });
    }, wait);
  }
}
