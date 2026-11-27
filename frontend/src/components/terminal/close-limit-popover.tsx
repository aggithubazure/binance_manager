"use client";

import { useState } from "react";
import { Loader2 } from "lucide-react";
import { useStore } from "@/store/useStore";
import { dir, markOf } from "@/lib/calc";
import { clamp, clr, fmt, num, sg } from "@/lib/utils";
import type { Position } from "@/lib/types";
import { Button, LinkBtn } from "@/components/ui/button";
import { Field } from "@/components/ui/field";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";

export function CloseLimitPopover({ position: p }: { position: Position }) {
  const [open, setOpen] = useState(false);
  const [price, setPrice] = useState("");
  const [pct, setPct] = useState("50");
  const closeLimit = useStore((s) => s.closeLimit);
  const mark = useStore((s) => s.marks[p.sym]);
  const dp = useStore((s) => s.rules[p.sym]?.price_precision ?? 2);
  const base = useStore((s) => s.rules[p.sym]?.base_asset ?? p.sym.replace(/USDT$/, ""));
  const busy = useStore((s) => !!s.busy["close:" + p.id]);
  const q = (p.size * clamp(num(pct), 0, 100)) / 100;
  const e = (num(price) - p.entry) * q * dir(p);

  return (
    <Popover
      open={open}
      onOpenChange={(o) => {
        if (o) {
          setPrice(markOf({ [p.sym]: mark }, p).toFixed(dp));
          setPct("50");
        }
        setOpen(o);
      }}
    >
      <PopoverTrigger asChild>
        <LinkBtn tone="mut">Limit</LinkBtn>
      </PopoverTrigger>
      <PopoverContent>
        <b>Close Limit · {p.sym}</b>
        <Field label="Price" suffix="USDT" inputMode="decimal" value={price} onChange={(ev) => setPrice(ev.target.value)} autoFocus />
        <Field label="Qty" suffix="%" inputMode="decimal" value={pct} onChange={(ev) => setPct(ev.target.value)} />
        <div className="grid grid-cols-4 gap-1.5">
          {[25, 50, 75, 100].map((x) => (
            <button key={x} onClick={() => setPct(String(x))} className="h-[26px] rounded-[5px] bg-panel2 text-xs font-semibold text-mut hover:bg-line hover:text-fg">
              {x}%
            </button>
          ))}
        </div>
        <div className="flex justify-between text-[11.5px] text-mut"><span>Số lượng</span><b className="num text-fg">{q.toFixed(4)} {base} ≈ {fmt(q * num(price))} USDT</b></div>
        <div className="flex justify-between text-[11.5px] text-mut"><span>PnL dự kiến</span><b className={`num ${clr(e)}`}>{sg(e)} USDT</b></div>
        <div className="flex justify-end gap-2">
          <Button size="sm" onClick={() => setOpen(false)}>Hủy</Button>
          <Button
            size="sm"
            variant="primary"
            disabled={busy}
            onClick={async () => {
              if (await closeLimit(p.id, num(pct), num(price))) setOpen(false);
            }}
          >
            {busy && <Loader2 size={12} className="animate-spin" />}
            Đặt lệnh đóng
          </Button>
        </div>
      </PopoverContent>
    </Popover>
  );
}
