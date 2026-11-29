"use client";

import { useState } from "react";
import { Loader2 } from "lucide-react";
import { useStore } from "@/store/useStore";
import { dir, initMargin } from "@/lib/calc";
import { cn, fmt, num, sg } from "@/lib/utils";
import { Button } from "@/components/ui/button";
import { Dialog, DialogBody, DialogClose, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { Field, Kv } from "@/components/ui/field";
import { SymCell } from "./sym-cell";

export function TpSlDialog({ id, onClose }: { id: string; onClose: () => void }) {
  const p = useStore((s) => s.positions.find((x) => x.id === id));
  const markData = useStore((s) => (p ? s.marks[p.sym] : undefined));
  const dp = useStore((s) => (p ? s.rules[p.sym]?.price_precision ?? 2 : 2));
  const editTpSl = useStore((s) => s.editTpSl);
  const busy = useStore((s) => !!s.busy["tpsl:" + id]);
  const [tp, setTp] = useState({ price: p?.tp ? String(p.tp.price) : "", roi: "" });
  const [sl, setSl] = useState({ price: p?.sl ? String(p.sl.price) : "", roi: "" });
  if (!p) return null;
  const d = dir(p);
  const mark = markData?.mark ?? p.mark;
  const margin = initMargin(p);
  const roiOf = (v: number) => (((v - p.entry) / p.entry) * p.lev * d * 100).toFixed(2);
  const priceOf = (r: number) => (p.entry * (1 + (d * r) / 100 / p.lev)).toFixed(dp);
  const pnlOf = (v: number) => (v - p.entry) * p.size * d;

  // ROI is derived from price on open; edits on either field keep the other in sync
  const tpROI = tp.roi || (num(tp.price) ? roiOf(num(tp.price)) : "");
  const slROI = sl.roi || (num(sl.price) ? roiOf(num(sl.price)) : "");
  const tpV = num(tp.price);
  const slV = num(sl.price);
  let err = "";
  if (tpV && (d > 0 ? tpV <= mark : tpV >= mark)) err = `TP phải ${d > 0 ? "cao" : "thấp"} hơn Mark Price.`;
  else if (slV && (d > 0 ? slV >= mark : slV <= mark)) err = `SL phải ${d > 0 ? "thấp" : "cao"} hơn Mark Price.`;
  else if (slV && p.liq > 0 && (d > 0 ? slV <= p.liq : slV >= p.liq)) err = "SL nằm sau giá thanh lý — sẽ bị thanh lý trước khi kích hoạt.";

  const est = (v: number) => (v ? `${sg(pnlOf(v))} USDT (${sg(margin ? (pnlOf(v) / margin) * 100 : 0)}%)` : "—");
  const onPrice = (set: typeof setTp) => (v: string) => set({ price: v, roi: num(v) ? roiOf(num(v)) : "" });
  // A TP is always a gain and an SL always a loss, whatever sign is typed in the ROI box
  const onRoi = (set: typeof setTp, kind: "tp" | "sl") => (v: string) => {
    const digits = v.replace(/^[-+−]+/, "");
    const r = !digits ? v : kind === "sl" ? `-${digits}` : digits;
    set({ roi: r, price: num(digits) ? priceOf(kind === "sl" ? -num(digits) : num(digits)) : "" });
  };

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent
        title={
          <div>
            Edit TP/SL
            <div className="mt-1 text-[13px] font-normal"><SymCell p={p} link={false} /></div>
          </div>
        }
      >
        <DialogBody>
          <div className="grid grid-cols-2 gap-2.5">
            <Kv k="Entry" col><b className="num">{fmt(p.entry, dp)}</b></Kv>
            <Kv k="Mark" col><b className="num">{fmt(mark, dp)}</b></Kv>
          </div>
          <div>
            <span className="mb-1.5 block text-xs font-medium text-up">Take Profit</span>
            <div className="grid grid-cols-2 gap-2.5">
              <Field label="Giá" inputMode="decimal" value={tp.price} onChange={(e) => onPrice(setTp)(e.target.value)} autoFocus />
              <Field label="ROI" suffix="%" inputMode="decimal" value={tpROI} onChange={(e) => onRoi(setTp, "tp")(e.target.value)} />
            </div>
            <div className="mt-1.5 flex justify-between text-[11.5px] text-mut"><span>Lãi dự kiến</span><b className="num text-up">{est(tpV)}</b></div>
          </div>
          <div>
            <span className="mb-1.5 block text-xs font-medium text-dn">Stop Loss</span>
            <div className="grid grid-cols-2 gap-2.5">
              <Field label="Giá" inputMode="decimal" value={sl.price} onChange={(e) => onPrice(setSl)(e.target.value)} />
              <Field label="ROI" suffix="%" inputMode="decimal" value={slROI} onChange={(e) => onRoi(setSl, "sl")(e.target.value)} />
            </div>
            <div className="mt-1.5 flex justify-between text-[11.5px] text-mut"><span>Lỗ dự kiến</span><b className="num text-dn">{est(slV)}</b></div>
          </div>
          <div className="flex justify-between text-[11.5px] text-mut"><span>Liq. Price</span><b className="num liq">{p.liq > 0 ? fmt(p.liq, dp) : "—"}</b></div>
          <div className="text-[11.5px] text-mut">Để trống giá TP/SL để hủy lệnh TP/SL tương ứng.</div>
          <div className={cn("text-xs text-dn", !err && "hidden")} role="alert">{err}</div>
        </DialogBody>
        <DialogFooter>
          <DialogClose asChild><Button>Hủy</Button></DialogClose>
          <Button
            variant="primary"
            disabled={!!err || busy}
            onClick={async () => {
              if (await editTpSl(p.id, tpV, slV)) onClose();
            }}
          >
            {busy && <Loader2 size={14} className="animate-spin" />}
            Xác nhận
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
