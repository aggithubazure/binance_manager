"use client";

import { useEffect, useMemo, useState } from "react";
import { futuresApi } from "@/lib/api";
import { useActiveAccount, useStore } from "@/store/useStore";
import { clr, cn, fmt, sg } from "@/lib/utils";
import { Badge } from "@/components/ui/badge";
import { SymLink } from "@/components/terminal/sym-link";
import { mask } from "@/components/layout/topbar";

type Row = Record<string, unknown>;
type Cell = React.ReactNode;
interface Table {
  h: string[];
  rows: Cell[][];
}

const num = (v: unknown) => {
  const n = Number(v);
  return Number.isFinite(n) ? n : 0;
};
const when = (v: unknown) => new Date(num(v)).toLocaleString("en-GB");
const side = (s: unknown) => <Badge tone={s === "BUY" ? "up" : "dn"}>{s === "BUY" ? "Buy" : "Sell"}</Badge>;
const TYPE: Record<string, string> = {
  LIMIT: "Limit", MARKET: "Market", STOP: "Stop Limit", STOP_MARKET: "Stop Market",
  TAKE_PROFIT: "TP Limit", TAKE_PROFIT_MARKET: "TP Market", TRAILING_STOP_MARKET: "Trailing Stop",
};
const STATUS: Record<string, string> = { FILLED: "Filled", CANCELED: "Canceled", EXPIRED: "Expired", REJECTED: "Rejected", NEW: "New", PARTIALLY_FILLED: "Partial" };

const tabs = [["orders", "Order History"], ["trades", "Trade History"], ["funding", "Funding Fee History"]] as const;
const sel = "h-8 rounded-md border border-line bg-panel2 px-2 text-xs text-fg outline-none focus:border-acc";

export function HistoryPage() {
  const hist = useStore((s) => s.hist);
  const setHist = useStore((s) => s.setHist);
  const hide = useStore((s) => s.hide);
  const rules = useStore((s) => s.rules);
  const storeSym = useStore((s) => s.sym);
  const fail = useStore((s) => s.fail);
  const acct = useActiveAccount();
  const acctId = acct?.id;
  const [sym, setSym] = useState(storeSym);
  const [days, setDays] = useState(30);
  const [data, setData] = useState<{ key: string; rows: Row[] } | null>(null);
  const [loading, setLoading] = useState(false);
  const symbols = useMemo(() => Object.keys(rules).sort(), [rules]);
  const key = `${acctId}|${hist}|${sym}|${days}`;

  useEffect(() => {
    if (!acctId) return;
    let alive = true;
    setLoading(true);
    const p =
      hist === "orders" ? futuresApi.historyOrders(acctId, sym)
      : hist === "trades" ? futuresApi.historyTrades(acctId, sym, 7)
      : futuresApi.historyFunding(acctId, days);
    p.then((rows) => alive && setData({ key, rows }))
      .catch((e) => alive && (setData({ key, rows: [] }), fail("Không tải được lịch sử", e)))
      .finally(() => alive && setLoading(false));
    return () => {
      alive = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [acctId, hist, sym, days]);

  const rows = data?.key === key ? data.rows : null;
  const table: Table = useMemo(() => {
    const r = rows ?? [];
    if (hist === "orders")
      return {
        h: ["Thời gian", "Symbol", "Loại", "Side", "Price", "Amount", "Trạng thái"],
        rows: r.map((o) => {
          const px = num(o.avgPrice) || num(o.price) || num(o.stopPrice);
          const st = String(o.status);
          const qty = num(o.executedQty) || num(o.origQty);
          return [when(o.time), <SymLink key="s" sym={String(o.symbol)} />, TYPE[String(o.type)] ?? String(o.type), side(o.side), px ? fmt(px, rules[String(o.symbol)]?.price_precision ?? 2) : "—", <span key="a">{fmt(qty, 3)}<span className="sub">{px ? `≈ ${fmt(qty * px)} USDT` : "—"}</span></span>, <Badge key="b" tone={st === "FILLED" ? "up" : "default"}>{STATUS[st] ?? st}</Badge>];
        }),
      };
    if (hist === "trades")
      return {
        h: ["Thời gian", "Symbol", "Side", "Price", "Qty", "Fee", "Realized PnL"],
        rows: r.map((t) => [when(t.time), <SymLink key="s" sym={String(t.symbol)} />, side(t.side), fmt(num(t.price), rules[String(t.symbol)]?.price_precision ?? 2), fmt(num(t.qty), 3), `${fmt(num(t.commission), 4)} ${String(t.commissionAsset ?? "")}`, <b key="p" className={clr(num(t.realizedPnl))}>{mask(hide, sg(num(t.realizedPnl)))}</b>]),
      };
    return {
      h: ["Thời gian", "Symbol", "Asset", "Funding Fee"],
      rows: r.map((f) => [when(f.time), f.symbol ? <SymLink key="s" sym={String(f.symbol)} /> : "—", String(f.asset ?? "USDT"), <b key="x" className={clr(num(f.income))}>{mask(hide, sg(num(f.income), 4))}</b>]),
    };
  }, [rows, hist, hide, rules]);

  const note =
    hist === "orders" ? "Tối đa 100 lệnh gần nhất của symbol đã chọn."
    : hist === "trades" ? "Binance chỉ trả khớp lệnh trong 7 ngày gần nhất theo từng symbol."
    : "Funding fee của mọi symbol trong khoảng đã chọn.";

  return (
    <div className="mx-auto max-w-[1500px] px-6 pb-10 pt-5" data-od-id="history">
      <div className="mb-[18px]">
        <h1 className="m-0 text-[22px] font-bold tracking-tight">History</h1>
        <p className="mt-1 text-mut">Lịch sử lệnh, khớp lệnh và phí Funding · {acct?.label ?? "Chưa chọn tài khoản"}</p>
      </div>
      <div className="rounded-[10px] border border-line bg-panel">
        <div className="flex min-h-10 flex-wrap items-center gap-1 border-b border-line px-3" role="tablist">
          {tabs.map(([id, l]) => (
            <button key={id} role="tab" aria-selected={hist === id} onClick={() => setHist(id)} className={cn("relative flex h-10 items-center whitespace-nowrap px-2.5 font-semibold", hist === id ? "text-fg after:absolute after:inset-x-2 after:-bottom-px after:h-0.5 after:bg-acc" : "text-mut hover:text-fg")}>
              {l}
            </button>
          ))}
          <div className="ml-auto flex items-center gap-2 py-1">
            {hist === "funding" ? (
              <select className={sel} value={days} onChange={(e) => setDays(+e.target.value)} aria-label="Khoảng thời gian">
                {[7, 30, 90].map((d) => <option key={d} value={d}>{d} ngày</option>)}
              </select>
            ) : (
              <select className={sel} value={sym} onChange={(e) => setSym(e.target.value)} aria-label="Symbol">
                {(symbols.includes(sym) ? symbols : [sym, ...symbols]).map((s) => <option key={s} value={s}>{s}</option>)}
              </select>
            )}
          </div>
        </div>
        <div className="tw">
          <table>
            <thead><tr>{table.h.map((x, i) => <th key={x} className={i > 3 ? "r" : ""}>{x}</th>)}</tr></thead>
            <tbody>
              {rows === null || loading ? (
                <tr><td colSpan={table.h.length} className="text-center text-mut">{acctId ? "Đang tải…" : "Chọn tài khoản để xem lịch sử"}</td></tr>
              ) : table.rows.length ? (
                table.rows.map((row, ri) => <tr key={ri}>{row.map((c, i) => <td key={i} className={cn("num", i > 3 && "r")}>{c}</td>)}</tr>)
              ) : (
                <tr><td colSpan={table.h.length} className="text-center text-mut">Không có dữ liệu</td></tr>
              )}
            </tbody>
          </table>
        </div>
        <div className="border-t border-line px-4 py-2 text-[11.5px] text-mut">{note}</div>
      </div>
    </div>
  );
}
