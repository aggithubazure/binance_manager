"use client";

import { useState } from "react";
import { Loader2 } from "lucide-react";
import { useStore } from "@/store/useStore";
import { dir, markOf } from "@/lib/calc";
import { clr, fmt, num, sg } from "@/lib/utils";
import { getUnit, qtyText, setUnit, type AmountUnit } from "@/lib/qty";
import { closeQty } from "@/lib/pnl";
import type { Position } from "@/lib/types";
import { Button, LinkBtn } from "@/components/ui/button";
import { Field, Seg } from "@/components/ui/field";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";

/** Close part/all of a position at Market or Limit (reduce-only) by percentage, Max or a custom USDT/coin amount. */
export function ClosePopover({ position: p, mode }: { position: Position; mode: "MARKET" | "LIMIT" }) {
  const limit = mode === "LIMIT";
  const [open, setOpen] = useState(false);
  const [price, setPrice] = useState("");
  const [src, setSrc] = useState<AmountUnit>("USDT");
  const [val, setVal] = useState("");
  // Set by the % / Max buttons: an exact coin amount that the two fields are derived from
  const [fixed, setFixed] = useState<number | null>(null);
  const closeLimit = useStore((s) => s.closeLimit);
  const closeMarket = useStore((s) => s.closeMarket);
  const mark = useStore((s) => s.marks[p.sym]);
  const rule = useStore((s) => s.rules[p.sym]);
  const dp = rule?.price_precision ?? 2;
  const base = rule?.base_asset ?? p.sym.replace(/USDT$/, "");
  const busy = useStore((s) => !!s.busy["close:" + p.id]);
  const markPx = markOf({ [p.sym]: mark }, p);
  const ref = limit ? num(price) : markPx;
  const res = fixed != null ? closeQty("COIN", fixed, ref, p.size, rule) : closeQty(src, num(val), ref, p.size, rule);
  const pnl = (ref - p.entry) * res.coin * dir(p);
  const coinText = fixed == null && src === "COIN" ? val : qtyText(res.coin, rule);
  const usdtText = fixed == null && src === "USDT" ? val : res.coin ? res.usdt.toFixed(2) : "";
  const pctOf = p.size > 0 ? (res.coin / p.size) * 100 : 0;

  const reset = () => {
    const u = getUnit();
    setSrc(u);
    setVal("");
    setFixed(limit ? p.size / 2 : p.size);
    setPrice(markPx.toFixed(dp));
  };
  const pickUnit = (u: AmountUnit) => {
    if (u === src) return;
    if (fixed == null) setVal(u === "USDT" ? (res.coin ? res.usdt.toFixed(2) : "") : qtyText(res.coin, rule));
    setSrc(u);
    setUnit(u);
  };
  const type = (u: AmountUnit, v: string) => {
    setFixed(null);
    setSrc(u);
    setUnit(u);
    setVal(v);
  };
  const submit = async () => {
    if (res.error || !(res.coin > 0)) return;
    const ok = limit ? await closeLimit(p.id, num(price), res.coin) : await closeMarket(p.id, res.coin);
    if (ok) setOpen(false);
  };

  return (
    <Popover
      open={open}
      onOpenChange={(o) => {
        if (o) reset();
        setOpen(o);
      }}
    >
      <PopoverTrigger asChild>
        {limit ? <LinkBtn tone="mut">Limit</LinkBtn> : <LinkBtn tone="dn">Market</LinkBtn>}
      </PopoverTrigger>
      <PopoverContent>
        <b>Close {limit ? "Limit" : "Market"} · {p.sym}</b>
        {limit && <Field label="Price" suffix="USDT" inputMode="decimal" value={price} onChange={(ev) => setPrice(ev.target.value)} autoFocus />}
        <Seg value={src} onChange={pickUnit} options={[{ value: "USDT", label: "Nhập theo USDT" }, { value: "COIN", label: `Nhập theo ${base}` }]} />
        <Field label="Amount" suffix="USDT" inputMode="decimal" value={usdtText} onChange={(ev) => type("USDT", ev.target.value)} autoFocus={!limit} data-od-id="close-usdt" />
        <Field label="Amount" suffix={base} inputMode="decimal" value={coinText} onChange={(ev) => type("COIN", ev.target.value)} data-od-id="close-coin" />
        <div className="grid grid-cols-5 gap-1.5">
          {[25, 50, 75, 100].map((x) => (
            <button key={x} type="button" onClick={() => setFixed((p.size * x) / 100)} className="h-[26px] rounded-[5px] bg-panel2 text-xs font-semibold text-mut hover:bg-line hover:text-fg">
              {x}%
            </button>
          ))}
          <button type="button" onClick={() => setFixed(p.size)} className="h-[26px] rounded-[5px] bg-panel2 text-xs font-semibold text-mut hover:bg-line hover:text-fg">
            Max
          </button>
        </div>
        <div className="flex justify-between text-[11.5px] text-mut">
          <span>Số lượng đóng</span>
          <b className="num text-fg">{res.coin ? `${qtyText(res.coin, rule)} ${base} ≈ ${fmt(res.usdt)} USDT (${fmt(pctOf, 1)}%)` : "—"}</b>
        </div>
        <div className="flex justify-between text-[11.5px] text-mut">
          <span>PnL dự kiến (chưa gồm phí)</span>
          <b className={`num ${clr(pnl)}`}>{res.coin && ref > 0 ? `${sg(pnl)} USDT` : "—"}</b>
        </div>
        <div className="text-[11px] text-mut">Reduce-only · vị thế {fmt(p.size, rule?.quantity_precision ?? 4)} {base}</div>
        {res.error && <span role="alert" className="text-xs text-dn">{res.error}</span>}
        <div className="flex justify-end gap-2">
          <Button size="sm" onClick={() => setOpen(false)}>Hủy</Button>
          <Button size="sm" variant="primary" disabled={busy || !!res.error || !(res.coin > 0) || (limit && !(num(price) > 0))} onClick={() => void submit()}>
            {busy && <Loader2 size={12} className="animate-spin" />}
            {limit ? "Đặt lệnh đóng" : "Đóng Market"}
          </Button>
        </div>
      </PopoverContent>
    </Popover>
  );
}
