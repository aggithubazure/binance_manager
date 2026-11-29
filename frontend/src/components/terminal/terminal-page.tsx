"use client";

import { useEffect, useMemo, useState } from "react";
import { ChevronDown } from "lucide-react";
import { useStore } from "@/store/useStore";
import { fundCount } from "@/lib/calc";
import { recentPairs, searchPairs } from "@/lib/symbols";
import { clr, cn, fmt, sg } from "@/lib/utils";
import { Badge } from "@/components/ui/badge";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import { TerminalChart } from "./chart";
import { BottomPanel } from "./bottom-panel";
import { OrderEntry } from "./order-entry";
import { Splitter, usePersistedSize } from "./splitter";
import { Seg } from "@/components/ui/field";

const ORDER_W = 336, ORDER_MIN = 280, ORDER_MAX = 560;
const BOTTOM_H = 300, BOTTOM_MIN = 120;

function Tk({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <div className="flex flex-col whitespace-nowrap leading-tight">
      <small className="text-[11px] text-mut">{label}</small>
      <b className="num text-[12.5px] font-semibold">{children}</b>
    </div>
  );
}

function PairMenu() {
  const [open, setOpen] = useState(false);
  const [q, setQ] = useState("");
  const sym = useStore((s) => s.sym);
  const setSym = useStore((s) => s.setSym);
  const rules = useStore((s) => s.rules);
  const recent = useStore((s) => s.recent);
  const list = useMemo(() => {
    const all = Object.keys(rules).filter((s) => rules[s].status === "TRADING" && rules[s].contract_type === "PERPETUAL");
    return q.trim() ? searchPairs(all, q) : recentPairs(all, recent);
  }, [rules, recent, q]);
  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <button data-od-id="pair-select" className="-ml-2 flex items-center gap-2 rounded-md px-2 py-1 hover:bg-hover">
          <div className="flex items-center gap-2 whitespace-nowrap text-base font-bold">
            {sym}
            <Badge>Perp</Badge>
            <ChevronDown size={14} />
          </div>
        </button>
      </PopoverTrigger>
      <PopoverContent align="start" className="w-[280px] gap-0.5 p-1.5">
        <input
          autoFocus
          value={q}
          onChange={(e) => setQ(e.target.value)}
          placeholder="Tìm symbol…"
          aria-label="Tìm symbol"
          className="mb-1 h-8 rounded-md bg-panel2 px-2.5 outline-0 placeholder:text-mut focus:ring-1 focus:ring-acc"
        />
        <div className="px-2 pb-0.5 text-[11px] text-mut">{q.trim() ? "Kết quả tìm kiếm" : "Xem gần đây"}</div>
        <div className="flex max-h-[320px] flex-col gap-0.5 overflow-y-auto">
          {list.length ? (
            list.map((s) => (
              <button
                key={s}
                onClick={() => {
                  setSym(s);
                  setOpen(false);
                  setQ("");
                }}
                className={cn("flex items-center justify-between rounded-md px-2.5 py-2 hover:bg-hover", s === sym && "bg-acc-bg")}
              >
                <b>{s}</b>
                <Badge>Perp</Badge>
              </button>
            ))
          ) : (
            <div className="p-4 text-center text-mut">{Object.keys(rules).length ? "Không tìm thấy symbol" : "Chưa tải được danh sách symbol"}</div>
          )}
        </div>
      </PopoverContent>
    </Popover>
  );
}

function Ticker() {
  const sym = useStore((s) => s.sym);
  const t = useStore((s) => s.tickers[s.sym]);
  const m = useStore((s) => s.marks[s.sym]);
  const dp = useStore((s) => s.rules[s.sym]?.price_precision ?? 2);
  const last = t?.last_price ?? m?.mark ?? 0;
  const ch = t?.price_change_percent ?? 0;
  const f = (m?.fund ?? 0) * 100;
  const dash = <span className="text-mut">—</span>;
  return (
    <div className="flex items-center gap-[22px] overflow-hidden px-3.5 py-2" data-od-id="contract-bar" data-sym={sym}>
      <PairMenu />
      <div className={cn("num whitespace-nowrap text-[22px] font-bold", t ? clr(ch) : "text-mut")}>{last ? fmt(last, dp) : "—"}</div>
      <Tk label="Mark">{m ? fmt(m.mark, dp) : dash}</Tk>
      <Tk label="Index">{m ? fmt(m.index, dp) : dash}</Tk>
      <Tk label="24h Change">
        {t ? (
          <span className={clr(ch)}>
            {sg(t.last_price - t.open_price, dp)} {sg(ch)}%
          </span>
        ) : (
          dash
        )}
      </Tk>
      <Tk label="24h High / Low">{t ? `${fmt(t.high_price, dp)} / ${fmt(t.low_price, dp)}` : dash}</Tk>
      <Tk label="Funding / Countdown">
        {m ? (
          <>
            <span className={f >= 0 ? "text-warn" : "text-up"}>{f.toFixed(4)}%</span> / <Countdown next={m.next} />
          </>
        ) : (
          dash
        )}
      </Tk>
    </div>
  );
}

function Countdown({ next }: { next: number }) {
  const [, force] = useState(0);
  useEffect(() => {
    const id = setInterval(() => force((x) => x + 1), 1000);
    return () => clearInterval(id);
  }, []);
  return <>{fundCount(next)}</>;
}

export function TerminalPage() {
  const [tf, setTf] = useState("15m");
  const [ow, setOw, saveOw] = usePersistedSize("term.orderW", ORDER_W);
  const [bh, setBh, saveBh] = usePersistedSize("term.bottomH", BOTTOM_H);
  return (
    <div
      className="relative grid h-full grid-cols-[minmax(0,1fr)_var(--ow)] gap-px bg-line max-[1180px]:h-auto max-[1180px]:grid-cols-1"
      style={{ "--ow": `${ow}px` } as React.CSSProperties}
      data-od-id="terminal"
    >
      <div
        className="relative grid min-w-0 grid-rows-[auto_minmax(220px,1fr)_var(--bh)] gap-px bg-line max-[1180px]:grid-rows-[auto_340px_320px] [&>*]:min-h-0 [&>*]:min-w-0 [&>*]:bg-panel"
        style={{ "--bh": `${bh}px` } as React.CSSProperties}
      >
        <Ticker />
        <div className="flex flex-col" data-od-id="chart-area">
          <div className="flex items-center gap-1.5 border-b border-line px-3 py-1.5">
            <Seg value={tf} onChange={setTf} options={["1m", "5m", "15m", "1H", "4H", "1D"].map((t) => ({ value: t, label: t }))} />
            <span className="ml-2 text-mut">Giá thanh lý &amp; đường vào lệnh hiển thị trên biểu đồ</span>
          </div>
          <TerminalChart tf={tf} />
        </div>
        <BottomPanel />
        <Splitter
          orientation="horizontal"
          label="Đổi chiều cao panel Positions / Orders"
          value={bh}
          onChange={setBh}
          onCommit={saveBh}
          min={BOTTOM_MIN}
          max={(h) => Math.floor(h * 0.7)}
          def={BOTTOM_H}
          className="inset-x-0"
          style={{ bottom: `${bh - 4}px` }}
        />
      </div>
      <OrderEntry />
      <Splitter
        orientation="vertical"
        label="Đổi độ rộng cột Order Entry"
        value={ow}
        onChange={setOw}
        onCommit={saveOw}
        min={ORDER_MIN}
        max={(w) => Math.min(ORDER_MAX, Math.floor(w * 0.6))}
        def={ORDER_W}
        className="inset-y-0"
        style={{ right: `${ow - 4}px` }}
      />
    </div>
  );
}

