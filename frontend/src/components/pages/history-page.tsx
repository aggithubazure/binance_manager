"use client";

import { useMemo } from "react";
import { useStore } from "@/store/useStore";
import { clr, cn, fmt, rng, sg } from "@/lib/utils";
import { SYM_LIST, type Sym } from "@/lib/types";
import { Badge } from "@/components/ui/badge";
import { mask } from "@/components/layout/topbar";

type Cell = React.ReactNode;
interface Table {
  h: string[];
  rows: Cell[][];
}

const side = (buy: boolean) => <Badge tone={buy ? "up" : "dn"}>{buy ? "Buy" : "Sell"}</Badge>;

export function HistoryPage() {
  const { hist, setHist, hide, prices } = useStore();

  const tables = useMemo(() => {
    const r = rng(99);
    const now = Date.now();
    const ago = (m: number) => new Date(now - m * 60000).toLocaleString("en-GB");
    const px = (s: Sym) => fmt(prices[s].last * (1 + (r() - 0.5) * 0.03), prices[s].dp);
    const orders: Table = {
      h: ["Thời gian", "Symbol", "Loại", "Side", "Price", "Amount", "Trạng thái"],
      rows: Array.from({ length: 14 }, (_, i) => {
        const s = SYM_LIST[i % 3];
        const st = ["Filled", "Filled", "Canceled", "Filled"][i % 4];
        return [ago(40 + i * 95), <b key="s">{s}</b>, ["Limit", "Market", "Stop Market"][i % 3], side(r() > 0.5), px(s), fmt(0.1 + r() * 2, 3) + " " + prices[s].base, <Badge key="b" tone={st === "Filled" ? "up" : "default"}>{st}</Badge>];
      }),
    };
    const trades = (hide: boolean): Table => {
      const r2 = rng(99);
      return {
        h: ["Thời gian", "Symbol", "Side", "Price", "Qty", "Fee (USDT)", "Realized PnL"],
        rows: Array.from({ length: 14 }, (_, i) => {
          const s = SYM_LIST[i % 3];
          const buy = r2() > 0.5;
          const p = (r2() - 0.42) * 380;
          return [ago(30 + i * 88), <b key="s">{s}</b>, side(buy), fmt(prices[s].last * (1 + (r2() - 0.5) * 0.03), prices[s].dp), fmt(0.05 + r2() * 1.4, 3), fmt(0.4 + r2() * 3, 4), <b key="p" className={clr(p)}>{mask(hide, sg(p))}</b>];
        }),
      };
    };
    const funding = (hide: boolean): Table => {
      const r3 = rng(99);
      return {
        h: ["Thời gian", "Symbol", "Funding Rate", "Vị thế", "Funding Fee (USDT)"],
        rows: Array.from({ length: 12 }, (_, i) => {
          const s = SYM_LIST[i % 3];
          const f = (r3() - 0.35) * 0.0004;
          const fee = -f * (8000 + r3() * 20000) * (i % 2 ? 1 : -1);
          const t = new Date(Date.UTC(2026, 10, 28, 16 - 8 * (i % 3) - 24 * Math.floor(i / 3), 0)).toLocaleString("en-GB", { timeZone: "UTC" }) + " UTC";
          return [t, <b key="s">{s}</b>, <span key="f" className={f >= 0 ? "text-warn" : "text-up"}>{(f * 100).toFixed(4)}%</span>, ["Long", "Short", "Long"][i % 3], <b key="x" className={clr(fee)}>{mask(hide, sg(fee, 4))}</b>];
        }),
      };
    };
    return { orders, trades: trades(hide), funding: funding(hide) };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [hide]);

  const t = tables[hist];
  const tabs = [["orders", "Order History"], ["trades", "Trade History"], ["funding", "Funding Fee History"]] as const;
  return (
    <div className="mx-auto max-w-[1500px] px-6 pb-10 pt-5" data-od-id="history">
      <div className="mb-[18px]">
        <h1 className="m-0 text-[22px] font-bold tracking-tight">History</h1>
        <p className="mt-1 text-mut">Lịch sử lệnh, khớp lệnh và phí Funding · 7 ngày gần nhất</p>
      </div>
      <div className="rounded-[10px] border border-line bg-panel">
        <div className="flex h-10 items-center gap-1 border-b border-line px-3" role="tablist">
          {tabs.map(([id, l]) => (
            <button key={id} role="tab" aria-selected={hist === id} onClick={() => setHist(id)} className={cn("relative flex h-10 items-center whitespace-nowrap px-2.5 font-semibold", hist === id ? "text-fg after:absolute after:inset-x-2 after:-bottom-px after:h-0.5 after:bg-acc" : "text-mut hover:text-fg")}>
              {l}
            </button>
          ))}
        </div>
        <div className="tw">
          <table>
            <thead><tr>{t.h.map((x, i) => <th key={x} className={i > 3 ? "r" : ""}>{x}</th>)}</tr></thead>
            <tbody>
              {t.rows.map((row, ri) => (
                <tr key={ri}>{row.map((c, i) => <td key={i} className={cn("num", i > 3 && "r")}>{c}</td>)}</tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}
