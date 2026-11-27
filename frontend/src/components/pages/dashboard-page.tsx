"use client";

import { useMemo } from "react";
import { useAcc, useStore } from "@/store/useStore";
import { acctMetrics, ratioCls } from "@/lib/calc";
import { clr, cn, fmt, rng, sg } from "@/lib/utils";
import { Seg } from "@/components/ui/field";
import { mask } from "@/components/layout/topbar";
import type { Account } from "@/lib/types";

function series(n: number) {
  const r = rng(n * 31 + 7);
  let v = 0;
  return Array.from({ length: n }, () => ((v += (r() - 0.36) * 420), v));
}

function LineChart({ d }: { d: number[] }) {
  const W = 640, H = 230, pl = 48, pb = 22;
  const mn = Math.min(0, ...d);
  const mx = Math.max(...d) * 1.08;
  const X = (i: number) => pl + (i / (d.length - 1)) * (W - pl - 8);
  const Y = (v: number) => 8 + ((mx - v) / (mx - mn)) * (H - pb - 8);
  const pts = d.map((v, i) => `${X(i)},${Y(v)}`).join(" ");
  const last = d[d.length - 1];
  const col = last >= 0 ? "var(--up)" : "var(--dn)";
  return (
    <svg viewBox={`0 0 ${W} ${H}`} width="100%" className="block" role="img" aria-label="PnL tích lũy">
      <defs>
        <linearGradient id="ga" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0" stopColor={col} stopOpacity=".32" />
          <stop offset="1" stopColor={col} stopOpacity="0" />
        </linearGradient>
      </defs>
      {[0, 1, 2, 3].map((i) => {
        const v = mn + ((mx - mn) * i) / 3;
        return (
          <g key={i}>
            <line x1={pl} x2={W - 8} y1={Y(v)} y2={Y(v)} stroke="var(--line)" />
            <text x={pl - 8} y={Y(v) + 4} textAnchor="end" fill="var(--mut)" fontSize="10">{fmt(v, 0)}</text>
          </g>
        );
      })}
      <line x1={pl} x2={W - 8} y1={Y(0)} y2={Y(0)} stroke="var(--mut)" strokeDasharray="3 3" />
      <polygon points={`${X(0)},${Y(0)} ${pts} ${X(d.length - 1)},${Y(0)}`} fill="url(#ga)" />
      <polyline points={pts} fill="none" stroke={col} strokeWidth="2" />
      <circle cx={X(d.length - 1)} cy={Y(last)} r="4" fill={col} />
    </svg>
  );
}

function useCalendar(a: Account, acct: string, hide: boolean) {
  return useMemo(() => {
    const r = rng(4242);
    const cells: React.ReactNode[] = [];
    let tot = 0, w = 0, l = 0;
    for (let d = 1; d <= 30; d++) {
      const today = d === 28;
      let v = today ? a.real : (r() - 0.42) * 900;
      if (d > 28) {
        cells.push(<div key={d} className="flex h-[62px] flex-col rounded-md p-1.5 text-[11px] text-mut"><span>{d}</span></div>);
        continue;
      }
      if (!a.positions.length && a.real === 0 && !today && acct !== "k1") v = 0;
      if (!v && !today) {
        cells.push(<div key={d} className="flex h-[62px] flex-col justify-between rounded-md bg-panel2 p-1.5 text-[11px] text-mut"><span>{d}</span><b className="text-xs text-mut">—</b></div>);
        continue;
      }
      tot += v;
      v >= 0 ? w++ : l++;
      cells.push(
        <div key={d} className={cn("flex h-[62px] flex-col justify-between rounded-md p-1.5 text-[11px] text-fg", v >= 0 ? "bg-up-bg" : "bg-dn-bg", today && "outline outline-1 outline-acc")}>
          <span className="text-mut">{d}{today ? " · hôm nay" : ""}</span>
          <b className={cn("num text-xs", v >= 0 ? "text-up" : "text-dn")}>{mask(hide, sg(v, 0))}</b>
        </div>,
      );
    }
    return { cells, tot, w, l };
  }, [a.real, a.positions.length, acct, hide]);
}

export function DashboardPage() {
  const a = useAcc();
  const { prices, lev, hide, range, setRange, keys, acct } = useStore();
  const m = acctMetrics(a, prices, lev);
  const d = useMemo(() => series(range), [range]);
  const cal = useCalendar(a, acct, hide);
  const dayEnd = d[d.length - 1];
  const rows = [["USDT", 0.88], ["USDC", 0.07], ["BNB", 0.05]].map(([n, k]) => {
    const t = a.wallet ? a.wallet * (k as number) : 0;
    return { n: n as string, t, lock: n === "USDT" ? m.used + m.ordM : 0, av: n === "USDT" ? m.av : t };
  });
  const label = keys.find((k) => k.id === acct)?.label ?? "—";
  const kpi = "rounded-[10px] border border-line bg-panel p-4";

  return (
    <div className="mx-auto max-w-[1500px] px-6 pb-10 pt-5" data-od-id="dashboard">
      <div className="mb-[18px]">
        <h1 className="m-0 text-[22px] font-bold tracking-tight">Dashboard &amp; PnL Analytics</h1>
        <p className="mt-1 text-mut">Tổng quan tài khoản Futures USDⓈ-M · {label}</p>
      </div>
      <div className="mb-3 grid grid-cols-4 gap-3 max-[1180px]:grid-cols-2 max-md:grid-cols-1">
        <div className={kpi} data-od-id="kpi-wallet"><small className="text-mut">Total Wallet Balance</small><b className="num mt-1.5 block text-2xl">{mask(hide, fmt(m.wallet))} <span className="text-[13px] text-mut">USDT</span></b><div className="mt-1 text-xs text-mut">≈ ${mask(hide, fmt(m.wallet))}</div></div>
        <div className={kpi} data-od-id="kpi-margin"><small className="text-mut">Total Margin Balance</small><b className="num mt-1.5 block text-2xl">{mask(hide, fmt(m.mb))}</b><div className="mt-1 text-xs text-mut">Margin Ratio <b className={ratioCls(m.ratio)}>{m.ratio.toFixed(2)}%</b></div></div>
        <div className={kpi} data-od-id="kpi-upnl"><small className="text-mut">Unrealized PnL</small><b className={cn("num mt-1.5 block text-2xl", clr(m.up))}>{mask(hide, sg(m.up))}</b><div className="mt-1 text-xs text-mut">{a.positions.length} vị thế đang mở</div></div>
        <div className={kpi} data-od-id="kpi-realized"><small className="text-mut">Realized PnL hôm nay</small><b className={cn("num mt-1.5 block text-2xl", clr(a.real))}>{mask(hide, sg(a.real))}</b><div className="mt-1 text-xs text-mut">Win Rate <b className="text-fg">{a.positions.length || a.real ? "68.4" : "0.0"}%</b> · 30 ngày</div></div>
      </div>
      <div className="mb-3 grid grid-cols-[1.35fr_1fr] gap-3 max-[1180px]:grid-cols-1">
        <div className="rounded-[10px] border border-line bg-panel" data-od-id="pnl-chart">
          <div className="flex items-center justify-between px-4 pb-1.5 pt-3.5">
            <h3 className="m-0 text-sm font-bold">PnL tích lũy <span className={cn("num ml-2", clr(dayEnd))}>{mask(hide, sg(dayEnd))} USDT</span></h3>
            <Seg value={String(range) as "30"} onChange={(v) => setRange(+v as 7 | 30 | 90)} options={["7", "30", "90"].map((r) => ({ value: r as "30", label: r + "D" }))} />
          </div>
          <div className="px-3 pb-3"><LineChart d={d} /></div>
        </div>
        <div className="rounded-[10px] border border-line bg-panel" data-od-id="pnl-calendar">
          <div className="flex items-center justify-between px-4 pb-1.5 pt-3.5">
            <h3 className="m-0 text-sm font-bold">PnL Calendar · 11/2026</h3>
            <span className={cn("num font-bold", clr(cal.tot))}>{mask(hide, sg(cal.tot, 0))} USDT</span>
          </div>
          <div className="grid grid-cols-7 gap-1.5 px-4 pb-4 pt-2">
            {["CN", "T2", "T3", "T4", "T5", "T6", "T7"].map((x) => <div key={x} className="text-center text-[11px] text-mut">{x}</div>)}
            {cal.cells}
          </div>
        </div>
      </div>
      <div className="rounded-[10px] border border-line bg-panel" data-od-id="wallet-table">
        <div className="px-4 pb-1.5 pt-3.5"><h3 className="m-0 text-sm font-bold">Futures Wallet — Tài sản ký quỹ</h3></div>
        <div className="tw">
          <table>
            <thead><tr><th>Asset</th><th className="r">Tổng số dư</th><th className="r">Khả dụng</th><th className="r">Đang khóa trong vị thế</th><th className="r">Tỷ trọng</th></tr></thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.n}>
                  <td><b>{r.n}</b></td>
                  <td className="r num">{mask(hide, fmt(r.t))}</td>
                  <td className="r num">{mask(hide, fmt(Math.max(0, r.av)))}</td>
                  <td className="r num">{mask(hide, fmt(r.lock))}</td>
                  <td className="r num">{a.wallet ? fmt((r.t / a.wallet) * 100, 1) : "0.0"}%</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}
