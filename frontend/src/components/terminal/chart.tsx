"use client";

import { useEffect, useRef, useState } from "react";
import { marketApi } from "@/lib/api";
import { useActiveAccount, useStore } from "@/store/useStore";
import { pnl } from "@/lib/calc";
import { fmt, sg } from "@/lib/utils";
import type { Candle } from "@/lib/types";

const INTERVAL: Record<string, string> = { "1m": "1m", "5m": "5m", "15m": "15m", "1H": "1h", "4H": "4h", "1D": "1d" };
const REFRESH_MS: Record<string, number> = { "1m": 8000, "5m": 15000, "15m": 20000, "1H": 30000, "4H": 60000, "1D": 60000 };

export function TerminalChart({ tf }: { tf: string }) {
  const ref = useRef<HTMLCanvasElement>(null);
  const sym = useStore((s) => s.sym);
  const theme = useStore((s) => s.theme);
  const rules = useStore((s) => s.rules);
  const ticker = useStore((s) => s.tickers[s.sym]);
  const markData = useStore((s) => s.marks[s.sym]);
  const pos = useStore((s) => s.positions.find((p) => p.sym === s.sym));
  const account = useActiveAccount();
  const testnet = account?.is_testnet ?? false;
  const hasAccount = !!account;
  const [candles, setCandles] = useState<{ key: string; data: Candle[] }>({ key: "", data: [] });
  const [error, setError] = useState("");
  const key = `${sym}|${tf}|${testnet}`;
  const dp = rules[sym]?.price_precision ?? 2;
  const last = ticker?.last_price ?? markData?.mark ?? 0;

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
    const id = setInterval(load, REFRESH_MS[tf] ?? 20000);
    return () => {
      alive = false;
      clearInterval(id);
    };
  }, [sym, tf, testnet, hasAccount, key]);

  const arr = candles.key === key ? candles.data : [];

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
      const L = last || arr[arr.length - 1].c;
      const cs2 = arr.map((c) => ({ ...c }));
      const lc = cs2[cs2.length - 1];
      lc.c = L;
      lc.h = Math.max(lc.h, L);
      lc.l = Math.min(lc.l, L);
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
      const pad = (hi - lo) * 0.08 || hi * 0.01;
      hi += pad;
      lo -= pad;
      const pr = 72;
      const Y = (x: number) => 4 + ((hi - x) / (hi - lo)) * (h - 8);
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
      const line = (val: number, col: string, label: string) => {
        const y = Y(val);
        g.strokeStyle = col;
        g.setLineDash([5, 4]);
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
      line(L, lc.c >= lc.o ? UP : DN, fmt(L, dp));
    };
    draw();
    const ro = new ResizeObserver(draw);
    ro.observe(cv);
    return () => ro.disconnect();
  }, [arr, last, pos, theme, dp, sym, markData]);

  return (
    <div className="relative min-h-0 flex-1">
      <canvas ref={ref} className="absolute inset-0 size-full" aria-label={`Biểu đồ nến ${sym}`} />
      {!arr.length && (
        <span className="absolute inset-0 grid place-items-center text-mut">
          {!hasAccount ? "Chọn tài khoản để xem biểu đồ" : error || "Đang tải biểu đồ…"}
        </span>
      )}
    </div>
  );
}
