"use client";

import { useEffect, useMemo, useState } from "react";
import { futuresApi } from "@/lib/api";
import { useActiveAccount, useStore } from "@/store/useStore";
import { acctMetrics, ratioCls } from "@/lib/calc";
import { clr, cn, fmt, sg } from "@/lib/utils";
import type { PnlDay, PnlHistory } from "@/lib/types";
import { Seg } from "@/components/ui/field";
import { mask } from "@/components/layout/topbar";

const MAX_DAYS = 90;
const pad = (x: number) => String(x).padStart(2, "0");
const dayKey = (d: Date) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;

function LineChart({ d }: { d: number[] }) {
  if (d.length < 2) return <div className="grid h-[230px] place-items-center text-mut">Chưa đủ dữ liệu PnL</div>;
  const W = 640, H = 230, pl = 48, pb = 22;
  const mn = Math.min(0, ...d);
  const mx = Math.max(0, ...d) * 1.08 || 1;
  const X = (i: number) => pl + (i / (d.length - 1)) * (W - pl - 8);
  const Y = (v: number) => 8 + ((mx - v) / (mx - mn || 1)) * (H - pb - 8);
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

function Calendar({ byDate, hide }: { byDate: Map<string, PnlDay>; hide: boolean }) {
  const now = new Date();
  const first = new Date(now.getFullYear(), now.getMonth(), 1);
  const dim = new Date(now.getFullYear(), now.getMonth() + 1, 0).getDate();
  const cells: React.ReactNode[] = [];
  for (let i = 0; i < first.getDay(); i++) cells.push(<div key={"b" + i} />);
  let tot = 0;
  for (let d = 1; d <= dim; d++) {
    const key = `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(d)}`;
    const today = d === now.getDate();
    const row = byDate.get(key);
    if (d > now.getDate()) {
      cells.push(<div key={d} className="flex h-[62px] flex-col rounded-md p-1.5 text-[11px] text-mut"><span>{d}</span></div>);
    } else if (!row || (!row.net && !row.trades)) {
      cells.push(<div key={d} className={cn("flex h-[62px] flex-col justify-between rounded-md bg-panel2 p-1.5 text-[11px] text-mut", today && "outline outline-1 outline-acc")}><span>{d}</span><b className="text-xs text-mut">—</b></div>);
    } else {
      tot += row.net;
      cells.push(
        <div key={d} title={`Realized ${sg(row.realized_pnl)} · Funding ${sg(row.funding_fee)} · Phí ${sg(row.commission)}`} className={cn("flex h-[62px] flex-col justify-between rounded-md p-1.5 text-[11px] text-fg", row.net >= 0 ? "bg-up-bg" : "bg-dn-bg", today && "outline outline-1 outline-acc")}>
          <span className="text-mut">{d}{today ? " · hôm nay" : ""}</span>
          <b className={cn("num text-xs", row.net >= 0 ? "text-up" : "text-dn")}>{mask(hide, sg(row.net, 0))}</b>
        </div>,
      );
    }
  }
  return (
    <div className="rounded-[10px] border border-line bg-panel" data-od-id="pnl-calendar">
      <div className="flex items-center justify-between px-4 pb-1.5 pt-3.5">
        <h3 className="m-0 text-sm font-bold">PnL Calendar · {pad(now.getMonth() + 1)}/{now.getFullYear()}</h3>
        <span className={cn("num font-bold", clr(tot))}>{mask(hide, sg(tot, 0))} USDT</span>
      </div>
      <div className="grid grid-cols-7 gap-1.5 px-4 pb-4 pt-2">
        {["CN", "T2", "T3", "T4", "T5", "T6", "T7"].map((x) => <div key={x} className="text-center text-[11px] text-mut">{x}</div>)}
        {cells}
      </div>
    </div>
  );
}

export function DashboardPage() {
  const balance = useStore((s) => s.balance);
  const positions = useStore((s) => s.positions);
  const marks = useStore((s) => s.marks);
  const hide = useStore((s) => s.hide);
  const range = useStore((s) => s.range);
  const setRange = useStore((s) => s.setRange);
  const fail = useStore((s) => s.fail);
  const acct = useActiveAccount();
  const acctId = acct?.id;
  const [pnl, setPnl] = useState<{ id: string; data: PnlHistory } | null>(null);
  const [loading, setLoading] = useState(false);
  const m = acctMetrics(balance, positions, marks);

  useEffect(() => {
    if (!acctId) return;
    let alive = true;
    setLoading(true);
    futuresApi
      .pnlHistory(acctId, MAX_DAYS)
      .then((data) => alive && setPnl({ id: acctId, data }))
      .catch((e) => alive && fail("Không tải được PnL history", e))
      .finally(() => alive && setLoading(false));
    return () => {
      alive = false;
    };
  }, [acctId, fail]);

  const data = pnl && pnl.id === acctId ? pnl.data : null;
  const byDate = useMemo(() => new Map((data?.days ?? []).map((d) => [d.date, d])), [data]);
  const series = useMemo(() => {
    const days = (data?.days ?? []).slice(-range);
    let c = 0;
    return days.map((d) => (c += d.net));
  }, [data, range]);
  const today = byDate.get(dayKey(new Date()));
  const rangeDays = (data?.days ?? []).slice(-range);
  const win = rangeDays.filter((d) => d.net > 0).length;
  const lose = rangeDays.filter((d) => d.net < 0).length;
  const dayEnd = series[series.length - 1] ?? 0;
  const rows = balance?.assets ?? [];
  const kpi = "rounded-[10px] border border-line bg-panel p-4";

  return (
    <div className="mx-auto max-w-[1500px] px-6 pb-10 pt-5" data-od-id="dashboard">
      <div className="mb-[18px]">
        <h1 className="m-0 text-[22px] font-bold tracking-tight">Dashboard &amp; PnL Analytics</h1>
        <p className="mt-1 text-mut">Tổng quan tài khoản Futures USDⓈ-M · {acct?.label ?? "Chưa chọn tài khoản"}</p>
      </div>
      <div className="mb-3 grid grid-cols-4 gap-3 max-[1180px]:grid-cols-2 max-md:grid-cols-1">
        <div className={kpi} data-od-id="kpi-wallet"><small className="text-mut">Total Wallet Balance</small><b className="num mt-1.5 block text-2xl">{mask(hide, fmt(m.wallet))} <span className="text-[13px] text-mut">USDT</span></b><div className="mt-1 text-xs text-mut">Khả dụng {mask(hide, fmt(m.av))}</div></div>
        <div className={kpi} data-od-id="kpi-margin"><small className="text-mut">Total Margin Balance</small><b className="num mt-1.5 block text-2xl">{mask(hide, fmt(m.mb))}</b><div className="mt-1 text-xs text-mut">Margin Ratio <b className={ratioCls(m.ratio)}>{m.ratio.toFixed(2)}%</b></div></div>
        <div className={kpi} data-od-id="kpi-upnl"><small className="text-mut">Unrealized PnL</small><b className={cn("num mt-1.5 block text-2xl", clr(m.up))}>{mask(hide, sg(m.up))}</b><div className="mt-1 text-xs text-mut">{positions.length} vị thế đang mở</div></div>
        <div className={kpi} data-od-id="kpi-realized"><small className="text-mut">Realized PnL hôm nay</small><b className={cn("num mt-1.5 block text-2xl", clr(today?.realized_pnl ?? 0))}>{mask(hide, sg(today?.realized_pnl ?? 0))}</b><div className="mt-1 text-xs text-mut">Ngày lãi / lỗ <b className="text-fg">{win} / {lose}</b> · {range} ngày</div></div>
      </div>
      <div className="mb-3 grid grid-cols-[1.35fr_1fr] gap-3 max-[1180px]:grid-cols-1">
        <div className="rounded-[10px] border border-line bg-panel" data-od-id="pnl-chart">
          <div className="flex items-center justify-between px-4 pb-1.5 pt-3.5">
            <h3 className="m-0 text-sm font-bold">PnL tích lũy (ròng) <span className={cn("num ml-2", clr(dayEnd))}>{mask(hide, sg(dayEnd))} USDT</span></h3>
            <Seg value={String(range) as "30"} onChange={(v) => setRange(+v as 7 | 30 | 90)} options={["7", "30", "90"].map((r) => ({ value: r as "30", label: r + "D" }))} />
          </div>
          <div className="px-3 pb-3">
            {loading && !data ? <div className="grid h-[230px] place-items-center text-mut">Đang tải…</div> : <LineChart d={series} />}
          </div>
          {data && (
            <div className="flex flex-wrap gap-x-4 gap-y-1 px-4 pb-3 text-[11.5px] text-mut">
              <span>Realized <b className={clr(data.totals.realized_pnl)}>{mask(hide, sg(data.totals.realized_pnl))}</b></span>
              <span>Funding <b className={clr(data.totals.funding_fee)}>{mask(hide, sg(data.totals.funding_fee))}</b></span>
              <span>Phí <b className={clr(data.totals.commission)}>{mask(hide, sg(data.totals.commission))}</b></span>
              <span>(tổng 90 ngày)</span>
            </div>
          )}
        </div>
        <Calendar byDate={byDate} hide={hide} />
      </div>
      <div className="rounded-[10px] border border-line bg-panel" data-od-id="wallet-table">
        <div className="px-4 pb-1.5 pt-3.5"><h3 className="m-0 text-sm font-bold">Futures Wallet — Tài sản ký quỹ</h3></div>
        <div className="tw">
          <table>
            <thead><tr><th>Asset</th><th className="r">Tổng số dư</th><th className="r">Khả dụng</th><th className="r">Đang khóa</th><th className="r">Unrealized PnL</th></tr></thead>
            <tbody>
              {rows.length ? (
                rows.map((r) => (
                  <tr key={r.asset}>
                    <td><b>{r.asset}</b></td>
                    <td className="r num">{mask(hide, fmt(r.wallet_balance, 4))}</td>
                    <td className="r num">{mask(hide, fmt(Math.max(0, r.available_balance), 4))}</td>
                    <td className="r num">{mask(hide, fmt(Math.max(0, r.wallet_balance - r.available_balance), 4))}</td>
                    <td className={cn("r num", clr(r.unrealized_pnl))}>{mask(hide, sg(r.unrealized_pnl, 4))}</td>
                  </tr>
                ))
              ) : (
                <tr><td colSpan={5} className="text-center text-mut">{acct ? "Chưa có tài sản" : "Chọn tài khoản để xem số dư"}</td></tr>
              )}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}
