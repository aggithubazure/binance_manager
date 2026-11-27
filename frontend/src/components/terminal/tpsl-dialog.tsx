"use client";

import { useState } from "react";
import { useAcc, useStore } from "@/store/useStore";
import { dir, liqP, markOf } from "@/lib/calc";
import { cn, fmt, num, sg } from "@/lib/utils";
import { Button } from "@/components/ui/button";
import { Dialog, DialogBody, DialogClose, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { Field, Kv } from "@/components/ui/field";
import { SymCell } from "./sym-cell";

export function TpSlDialog({ id, onClose }: { id: number; onClose: () => void }) {
  const p = useAcc().positions.find((x) => x.id === id);
  const { prices, editTpSl } = useStore();
  const [tp, setTp] = useState({ price: p?.tp ? String(p.tp) : "", roi: "" });
  const [sl, setSl] = useState({ price: p?.sl ? String(p.sl) : "", roi: "" });
  if (!p) return null;
  const s = prices[p.sym];
  const d = dir(p);
  const mark = markOf(prices, p.sym);
  const roiOf = (v: number) => (((v - p.entry) / p.entry) * p.lev * d * 100).toFixed(2);
  const priceOf = (r: number) => (p.entry * (1 + (d * r) / 100 / p.lev)).toFixed(s.dp);
  const pnlOf = (v: number) => (v - p.entry) * p.size * d;

  // ROI is derived from price on open; edits on either field keep the other in sync
  const tpROI = tp.roi || (num(tp.price) ? roiOf(num(tp.price)) : "");
  const slROI = sl.roi || (num(sl.price) ? roiOf(num(sl.price)) : "");
  const tpV = num(tp.price);
  const slV = num(sl.price);
  let err = "";
  if (tpV && (d > 0 ? tpV <= mark : tpV >= mark)) err = `TP phải ${d > 0 ? "cao" : "thấp"} hơn Mark Price.`;
  else if (slV && (d > 0 ? slV >= mark : slV <= mark)) err = `SL phải ${d > 0 ? "thấp" : "cao"} hơn Mark Price.`;
  else if (slV && (d > 0 ? slV <= liqP(p) : slV >= liqP(p))) err = "SL nằm sau giá thanh lý — sẽ bị thanh lý trước khi kích hoạt.";

  const est = (v: number) => (v ? `${sg(pnlOf(v))} USDT (${sg((pnlOf(v) / p.margin) * 100)}%)` : "—");
  const onPrice = (set: typeof setTp) => (v: string) => set({ price: v, roi: num(v) ? roiOf(num(v)) : "" });
  const onRoi = (set: typeof setTp) => (v: string) => set({ roi: v, price: v ? priceOf(num(v)) : "" });

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent
        title={
          <div>
            Edit TP/SL
            <div className="mt-1 text-[13px] font-normal"><SymCell p={p} /></div>
          </div>
        }
      >
        <DialogBody>
          <div className="grid grid-cols-2 gap-2.5">
            <Kv k="Entry" col><b className="num">{fmt(p.entry, s.dp)}</b></Kv>
            <Kv k="Mark" col><b className="num">{fmt(mark, s.dp)}</b></Kv>
          </div>
          <div>
            <span className="mb-1.5 block text-xs font-medium text-up">Take Profit</span>
            <div className="grid grid-cols-2 gap-2.5">
              <Field label="Giá" inputMode="decimal" value={tp.price} onChange={(e) => onPrice(setTp)(e.target.value)} autoFocus />
              <Field label="ROI" suffix="%" inputMode="decimal" value={tpROI} onChange={(e) => onRoi(setTp)(e.target.value)} />
            </div>
            <div className="mt-1.5 flex justify-between text-[11.5px] text-mut"><span>Lãi dự kiến</span><b className="num text-up">{est(tpV)}</b></div>
          </div>
          <div>
            <span className="mb-1.5 block text-xs font-medium text-dn">Stop Loss</span>
            <div className="grid grid-cols-2 gap-2.5">
              <Field label="Giá" inputMode="decimal" value={sl.price} onChange={(e) => onPrice(setSl)(e.target.value)} />
              <Field label="ROI" suffix="%" inputMode="decimal" value={slROI} onChange={(e) => onRoi(setSl)(e.target.value)} />
            </div>
            <div className="mt-1.5 flex justify-between text-[11.5px] text-mut"><span>Lỗ dự kiến</span><b className="num text-dn">{est(slV)}</b></div>
          </div>
          <div className="flex justify-between text-[11.5px] text-mut"><span>Liq. Price</span><b className="num liq">{fmt(liqP(p), s.dp)}</b></div>
          <div className={cn("text-xs text-dn", !err && "hidden")} role="alert">{err}</div>
        </DialogBody>
        <DialogFooter>
          <DialogClose asChild><Button>Hủy</Button></DialogClose>
          <Button
            variant="primary"
            disabled={!!err}
            onClick={() => {
              editTpSl(p.id, tpV, slV);
              onClose();
            }}
          >
            Xác nhận
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
