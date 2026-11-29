"use client";

import { useEffect, useMemo, useRef, useState } from "react";
import { marketApi } from "@/lib/api";
import { useActiveAccount, useStore } from "@/store/useStore";
import { pnl } from "@/lib/calc";
import { buildOverlayLines, candleIndexAt, INTERVAL_MS, mergeLive, type LineKind } from "@/lib/chart";
import { fmt, sg } from "@/lib/utils";
import type { Candle } from "@/lib/types";

const INTERVAL: Record<string, string> = { "1m": "1m", "5m": "5m", "15m": "15m", "1H": "1h", "4H": "4h", "1D": "1d" };
const REFRESH_MS: Record<string, number> = { "1m": 8000, "5m": 15000, "15m": 20000, "1H": 30000, "4H": 60000, "1D": 60000 };
const POLL_FALLBACK_MS = 3000; // while the WebSocket is not live the chart polls REST faster

interface Hover {
  x: number;
  y: number;
}

const pad2 = (n: number) => String(n).padStart(2, "0");
const timeLabel = (t: number) => {
  const d = new Date(t);
  return `${pad2(d.getDate())}/${pad2(d.getMonth() + 1)} ${pad2(d.getHours())}:${pad2(d.getMinutes())}`;
};
const compact = (n: number) => (n >= 1e9 ? `${(n / 1e9).toFixed(2)}B` : n >= 1e6 ? `${(n / 1e6).toFixed(2)}M` : n >= 1e3 ? `${(n / 1e3).toFixed(2)}K` : n.toFixed(2));

export function TerminalChart({ tf }: { tf: string }) {
  const ref = useRef<HTMLCanvasElement>(null);
  const sym = useStore((s) => s.sym);
  const theme = useStore((s) => s.theme);
  const rules = useStore((s) => s.rules);
  const ticker = useStore((s) => s.tickers[s.sym]);
  const markData = useStore((s) => s.marks[s.sym]);
  const pos = useStore((s) => s.positions.find((p) => p.sym === s.sym));
  const orders = useStore((s) => s.orders);
  const pending = useStore((s) => s.pending);
  const acctId = useStore((s) => s.acct);
  const wsState = useStore((s) => s.wsState);
  const account = useActiveAccount();
  const testnet = account?.is_testnet ?? false;
  const hasAccount = !!account;
  const [candles, setCandles] = useState<{ key: string; data: Candle[] }>({ key: "", data: [] });
  const [error, setError] = useState("");
  const [hover, setHover] = useState<Hover | null>(null);
  const [now, setNow] = useState(() => Date.now());
  const key = `${sym}|${tf}|${testnet}`;
  const dp = rules[sym]?.price_precision ?? 2;
  const last = ticker?.last_price ?? markData?.mark ?? 0;
  const live = wsState === "live";
  const intervalMs = INTERVAL_MS[tf] ?? 900_000;

  useEffect(() => {
    if (!hasAccount) return;
    let alive = true;
    const load = async () => {
      try {
        const data = await marketApi.klines(sym, INTERVAL[tf] ?? "15m", testnet, 150);
        if (!alive) return;
        setCandles({ key, data });
        setError("");
      } catch {
        if (alive) setError("Không tải được dữ liệu nến");
      }
    };
    void load();
    const every = live ? (REFRESH_MS[tf] ?? 20000) : POLL_FALLBACK_MS;
    const id = setInterval(load, every);
    return () => {
      alive = false;
      clearInterval(id);
    };
  }, [sym, tf, testnet, hasAccount, key, live]);

  // lets the forming candle roll over to the next interval even if no new REST data has arrived yet
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, []);

  const base = candles.key === key ? candles.data : null;
  const arr = useMemo(() => (base ? mergeLive(base, last, now, intervalMs) : []), [base, last, now, intervalMs]);
  const lines = useMemo(() => buildOverlayLines(sym, acctId, orders, pos, pending), [sym, acctId, orders, pos, pending]);

  useEffect(() => {
    const cv = ref.current;
    if (!cv) return;
    const draw = () => {
      const w = cv.clientWidth;
      const h = cv.clientHeight;
      if (!w || !arr.length) {
        cv.getContext("2d")?.clearRect(0, 0, cv.width, cv.height);
        return;
      }
      const dpr = window.devicePixelRatio || 1;
      if (cv.width !== w * dpr || cv.height !== h * dpr) {
        cv.width = w * dpr;
        cv.height = h * dpr;
      }
      const g = cv.getContext("2d")!;
      g.setTransform(dpr, 0, 0, dpr, 0, 0);
      g.clearRect(0, 0, w, h);
      const cs = getComputedStyle(document.documentElement);
      const v = (n: string) => cs.getPropertyValue(n).trim();
      const [UP, DN, LN, MU, WR, AC] = ["--up", "--dn", "--line", "--mut", "--warn", "--acc"].map(v);
      const cs2 = arr;
      const lc = cs2[cs2.length - 1];
      const L = lc.c;
      let hi = Math.max(...cs2.map((c) => c.h));
      let lo = Math.min(...cs2.map((c) => c.l));
      const liq = pos && pos.liq > 0 ? pos.liq : 0;
      if (pos) {
        hi = Math.max(hi, pos.entry);
        lo = Math.min(lo, pos.entry);
        if (liq && liq > lo * 0.5 && liq < hi * 1.5) {
          hi = Math.max(hi, liq);
          lo = Math.min(lo, liq);
        }
      }
      // order lines widen the range when they are within 10% of the last price (typical TP/SL distances)
      for (const l of lines) {
        if (Math.abs(l.price - L) / L <= 0.1) {
          hi = Math.max(hi, l.price);
          lo = Math.min(lo, l.price);
        }
      }
      const pad = (hi - lo) * 0.08 || hi * 0.01;
      hi += pad;
      lo -= pad;
      const pr = 72;
      const Y = (x: number) => 4 + ((hi - x) / (hi - lo)) * (h - 8);
      const priceAt = (y: number) => hi - ((y - 4) / (h - 8)) * (hi - lo);
      const cw = (w - pr) / cs2.length;
      g.font = "11px ui-monospace,Consolas,monospace";
      g.textBaseline = "middle";
      for (let i = 0; i <= 5; i++) {
        const val = lo + ((hi - lo) * i) / 5;
        const y = Y(val);
        g.strokeStyle = LN;
        g.globalAlpha = 0.55;
        g.beginPath();
        g.moveTo(0, y);
        g.lineTo(w - pr, y);
        g.stroke();
        g.globalAlpha = 1;
        g.fillStyle = MU;
        g.fillText(fmt(val, dp), w - pr + 6, y);
      }
      cs2.forEach((c, i) => {
        const x = i * cw + cw / 2;
        g.strokeStyle = g.fillStyle = c.c >= c.o ? UP : DN;
        g.beginPath();
        g.moveTo(x, Y(c.h));
        g.lineTo(x, Y(c.l));
        g.stroke();
        g.fillRect(x - cw * 0.35, Math.min(Y(c.o), Y(c.c)), cw * 0.7, Math.max(1, Math.abs(Y(c.o) - Y(c.c))));
      });
      const line = (val: number, col: string, label: string, dash: number[] = [5, 4]) => {
        const y = Y(val);
        g.strokeStyle = col;
        g.setLineDash(dash);
        g.beginPath();
        g.moveTo(0, y);
        g.lineTo(w - pr, y);
        g.stroke();
        g.setLineDash([]);
        g.fillStyle = col;
        g.fillRect(w - pr, y - 9, pr, 18);
        g.fillStyle = "#0B0E11";
        g.fillText(label, w - pr + 5, y);
      };
      if (pos) {
        line(pos.entry, AC, fmt(pos.entry, dp));
        g.fillStyle = AC;
        const m = markData?.mark ?? pos.mark;
        g.fillText(`${pos.side === "long" ? "LONG" : "SHORT"} ${pos.lev}x  ${sg(pnl(pos, m))} USDT`, 8, Y(pos.entry) - 9);
        if (liq && liq >= lo && liq <= hi) {
          line(liq, WR, fmt(liq, dp));
          g.fillStyle = WR;
          g.fillText("LIQ", 8, Y(liq) - 9);
        }
      }
      const colour: Record<LineKind, string> = { tp: UP, sl: DN, buy: UP, sell: DN, trail: WR, pending: MU };
      const dash: Record<LineKind, number[]> = { tp: [2, 3], sl: [2, 3], buy: [8, 4], sell: [8, 4], trail: [8, 4], pending: [1, 4] };
      for (const l of lines) {
        if (l.price < lo || l.price > hi) continue;
        line(l.price, colour[l.kind], fmt(l.price, dp), dash[l.kind]);
        const est = pos && (l.kind === "tp" || l.kind === "sl") ? `  ${sg(pnl(pos, l.price))} USDT` : "";
        g.fillStyle = colour[l.kind];
        g.fillText(`${l.label}${est}`, 8, Y(l.price) - 9);
      }
      line(L, lc.c >= lc.o ? UP : DN, fmt(L, dp));

      if (hover) {
        const idx = candleIndexAt(hover.x, w - pr, cs2.length);
        if (idx >= 0 && hover.y >= 0 && hover.y <= h) {
          const c = cs2[idx];
          const cx = idx * cw + cw / 2;
          g.strokeStyle = MU;
          g.setLineDash([3, 3]);
          g.beginPath();
          g.moveTo(cx, 0);
          g.lineTo(cx, h);
          g.moveTo(0, hover.y);
          g.lineTo(w - pr, hover.y);
          g.stroke();
          g.setLineDash([]);
          g.fillStyle = MU;
          g.fillRect(w - pr, hover.y - 9, pr, 18);
          g.fillStyle = "#0B0E11";
          g.fillText(fmt(priceAt(hover.y), dp), w - pr + 5, hover.y);
          const prev = idx > 0 ? cs2[idx - 1].c : c.o;
          const chg = prev ? ((c.c - prev) / prev) * 100 : 0;
          const parts: [string, string, string?][] = [
            ["", timeLabel(c.t)],
            ["O ", fmt(c.o, dp)],
            ["H ", fmt(c.h, dp)],
            ["L ", fmt(c.l, dp)],
            ["C ", fmt(c.c, dp), c.c >= c.o ? UP : DN],
            ["", `${chg >= 0 ? "+" : "−"}${Math.abs(chg).toFixed(2)}%`, chg >= 0 ? UP : DN],
            ["Vol ", compact(c.v)],
          ];
          const widths = parts.map(([a, b]) => g.measureText(a + b).width + 12);
          const total = widths.reduce((a, b) => a + b, 0) + 8;
          g.fillStyle = v("--panel") || "#12161c";
          g.globalAlpha = 0.9;
          g.fillRect(4, 4, Math.min(total, w - pr - 8), 20);
          g.globalAlpha = 1;
          let x = 10;
          parts.forEach(([a, b, col], i) => {
            g.fillStyle = col ?? MU;
            g.fillText(a + b, x, 14);
            x += widths[i];
          });
        }
      }
    };
    draw();
    const ro = new ResizeObserver(draw);
    ro.observe(cv);
    return () => ro.disconnect();
  }, [arr, lines, pos, theme, dp, sym, markData, hover]);

  const point = (e: React.PointerEvent<HTMLCanvasElement>) => {
    const r = e.currentTarget.getBoundingClientRect();
    return { x: e.clientX - r.left, y: e.clientY - r.top };
  };

  return (
    <div className="relative min-h-0 flex-1">
      <canvas
        ref={ref}
        className="absolute inset-0 size-full cursor-crosshair"
        style={{ touchAction: "pan-y" }}
        aria-label={`Biểu đồ nến ${sym}`}
        onPointerMove={(e) => setHover(point(e))}
        onPointerDown={(e) => setHover(point(e))}
        onPointerLeave={() => setHover(null)}
        onPointerCancel={() => setHover(null)}
      />
      {!arr.length && (
        <span className="absolute inset-0 grid place-items-center text-mut">
          {!hasAccount ? "Chọn tài khoản để xem biểu đồ" : error || "Đang tải biểu đồ…"}
        </span>
      )}
    </div>
  );
}
