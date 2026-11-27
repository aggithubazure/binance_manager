"use client";

import { useState } from "react";
import { ChevronDown } from "lucide-react";
import { useStore } from "@/store/useStore";
import { fundCount, indexOf, markOf } from "@/lib/calc";
import { clr, cn, fmt, sg } from "@/lib/utils";
import { SYM_LIST } from "@/lib/types";
import { Badge } from "@/components/ui/badge";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import { TerminalChart } from "./chart";
import { BottomPanel } from "./bottom-panel";
import { OrderEntry } from "./order-entry";
import { Seg } from "@/components/ui/field";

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
  const { sym, setSym, prices } = useStore();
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
        {SYM_LIST.map((s) => {
          const c = (prices[s].last / prices[s].open - 1) * 100;
          return (
            <button
              key={s}
              onClick={() => {
                setSym(s);
                setOpen(false);
              }}
              className={cn("flex items-center justify-between rounded-md px-2.5 py-2 hover:bg-hover", s === sym && "bg-acc-bg")}
            >
              <b>
                {s} <Badge>Perp</Badge>
              </b>
              <span className={cn("num", clr(c))}>
                {fmt(prices[s].last, prices[s].dp)} · {sg(c)}%
              </span>
            </button>
          );
        })}
      </PopoverContent>
    </Popover>
  );
}

function Ticker() {
  const { sym, prices } = useStore();
  const s = prices[sym];
  const ch = (s.last / s.open - 1) * 100;
  const f = s.fund * 100;
  return (
    <div className="flex items-center gap-[22px] overflow-hidden px-3.5 py-2" data-od-id="contract-bar">
      <PairMenu />
      <div className={cn("num whitespace-nowrap text-[22px] font-bold", clr(ch))}>{fmt(s.last, s.dp)}</div>
      <Tk label="Mark">{fmt(markOf(prices, sym), s.dp)}</Tk>
      <Tk label="Index">{fmt(indexOf(prices, sym), s.dp)}</Tk>
      <Tk label="24h Change">
        <span className={clr(ch)}>
          {sg(s.last - s.open, s.dp)} {sg(ch)}%
        </span>
      </Tk>
      <Tk label="24h High / Low">
        {fmt(s.hi, s.dp)} / {fmt(s.lo, s.dp)}
      </Tk>
      <Tk label="Funding / Countdown">
        <span className={f >= 0 ? "text-warn" : "text-up"}>{f.toFixed(4)}%</span> / {fundCount()}
      </Tk>
    </div>
  );
}

export function TerminalPage() {
  const [tf, setTf] = useState("15m");
  return (
    <div className="grid h-full grid-cols-[minmax(0,1fr)_336px] gap-px bg-line max-[1180px]:h-auto max-[1180px]:grid-cols-1" data-od-id="terminal">
      <div className="grid min-w-0 grid-rows-[auto_minmax(220px,1fr)_300px] gap-px bg-line max-[1180px]:grid-rows-[auto_340px_320px] [&>*]:min-h-0 [&>*]:min-w-0 [&>*]:bg-panel">
        <Ticker />
        <div className="flex flex-col" data-od-id="chart-area">
          <div className="flex items-center gap-1.5 border-b border-line px-3 py-1.5">
            <Seg value={tf} onChange={setTf} options={["1m", "5m", "15m", "1H", "4H", "1D"].map((t) => ({ value: t, label: t }))} />
            <span className="ml-2 text-mut">Giá thanh lý &amp; đường vào lệnh hiển thị trên biểu đồ</span>
          </div>
          <TerminalChart key={tf} />
        </div>
        <BottomPanel />
      </div>
      <OrderEntry />
    </div>
  );
}
