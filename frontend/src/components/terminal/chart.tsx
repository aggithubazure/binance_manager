"use client";

import { useEffect, useRef } from "react";
import { useAcc, useStore } from "@/store/useStore";
import { liqP, pnl } from "@/lib/calc";
import { fmt, rng, sg } from "@/lib/utils";
import type { Sym } from "@/lib/types";

interface Candle {
  o: number;
  h: number;
  l: number;
  c: number;
}

function seedCandles(sym: Sym, last: number): Candle[] {
  const r = rng(sym.length * 7919);
  let p = last * 0.985;
  const arr: Candle[] = [];
  for (let i = 0; i < 90; i++) {
    const o = p;
    const c = o * (1 + (r() - 0.47) * 0.006);
    arr.push({ o, h: Math.max(o, c) * (1 + r() * 0.002), l: Math.min(o, c) * (1 - r() * 0.002), c });
    p = c;
  }
  const f = last / arr[arr.length - 1].c;
  return arr.map((c) => ({ o: c.o * f, h: c.h * f, l: c.l * f, c: c.c * f }));
}

export function TerminalChart() {
  const ref = useRef<HTMLCanvasElement>(null);
  const cache = useRef<Partial<Record<Sym, Candle[]>>>({});
  const { sym, prices, theme } = useStore();
  const pos = useAcc().positions.find((p) => p.sym === sym);

  useEffect(() => {
    const cv = ref.current;
    if (!cv) return;
    const draw = () => {
      const w = cv.clientWidth;
      const h = cv.clientHeight;
      if (!w) return;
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
      const info = prices[sym];
      const L = info.last;
      const arr = (cache.current[sym] ??= seedCandles(sym, L));
      const last = arr[arr.length - 1];
      last.c = L;
      last.h = Math.max(last.h, L);
      last.l = Math.min(last.l, L);
      let hi = Math.max(...arr.map((c) => c.h));
      let lo = Math.min(...arr.map((c) => c.l));
      if (pos) {
        hi = Math.max(hi, pos.entry);
        lo = Math.min(lo, liqP(pos));
      }
      const pad = (hi - lo) * 0.08;
      hi += pad;
      lo -= pad;
      const pr = 64;
      const Y = (x: number) => 4 + ((hi - x) / (hi - lo)) * (h - 8);
      const cw = (w - pr) / arr.length;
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
        g.fillText(fmt(val, info.dp), w - pr + 6, y);
      }
      arr.forEach((c, i) => {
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
        line(pos.entry, AC, fmt(pos.entry, info.dp));
        line(liqP(pos), WR, fmt(liqP(pos), info.dp));
        g.fillStyle = WR;
        g.fillText("LIQ", 8, Y(liqP(pos)) - 9);
        g.fillStyle = AC;
        g.fillText(`${pos.side === "long" ? "LONG" : "SHORT"} ${pos.lev}x  ${sg(pnl(pos, prices))} USDT`, 8, Y(pos.entry) - 9);
      }
      line(L, last.c >= last.o ? UP : DN, fmt(L, info.dp));
    };
    draw();
    const ro = new ResizeObserver(draw);
    ro.observe(cv);
    return () => ro.disconnect();
  }, [sym, prices, pos, theme]);

  return (
    <div className="relative min-h-0 flex-1">
      <canvas ref={ref} className="absolute inset-0 size-full" aria-label={`Biểu đồ nến ${sym}`} />
      <span className="absolute bottom-2.5 left-3 rounded border border-line bg-panel px-2 py-0.5 text-[11px] text-mut">
        TradingView chart · placeholder
      </span>
    </div>
  );
}
