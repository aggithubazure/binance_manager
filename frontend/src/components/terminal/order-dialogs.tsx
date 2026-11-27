"use client";

import { useState } from "react";
import { Loader2 } from "lucide-react";
import { useStore } from "@/store/useStore";
import { acctMetrics } from "@/lib/calc";
import { fmt, num } from "@/lib/utils";
import { checkQty, floorPrice, floorQty, getUnit, qtyText, setUnit, type AmountUnit } from "@/lib/qty";
import { Button } from "@/components/ui/button";
import { Dialog, DialogBody, DialogClose, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { Field, Kv, Seg } from "@/components/ui/field";

export function ModifyOrderDialog({ id, onClose }: { id: number; onClose: () => void }) {
  const o = useStore((s) => s.orders.find((x) => x.id === id));
  const base = useStore((s) => (o ? s.rules[o.sym]?.base_asset ?? o.sym.replace(/USDT$/, "") : ""));
  const rule = useStore((s) => (o ? s.rules[o.sym] : undefined));
  const modifyOrder = useStore((s) => s.modifyOrder);
  const busy = useStore((s) => !!s.busy["modify:" + id]);
  const [price, setPrice] = useState(String(o?.price ?? ""));
  // Until the amount is edited the order's own quantity is kept; afterwards `src` is the unit being driven
  // and the other field is derived from it and the current price.
  const [src, setSrc] = useState<AmountUnit>(() => getUnit());
  const [val, setVal] = useState("");
  const [dirty, setDirty] = useState(false);
  const [touched, setTouched] = useState(false);
  if (!o) return null;
  const canAmend = o.type === "LIMIT";
  const px = floorPrice(num(price), rule);
  const coin = !dirty ? o.amt : src === "USDT" ? (px > 0 ? floorQty(num(val) / px, rule) : 0) : floorQty(num(val), rule);
  const usdt = dirty && src === "USDT" ? num(val) : coin * px;
  const coinText = dirty && src === "COIN" ? val : qtyText(coin, rule);
  const usdtText = dirty && src === "USDT" ? val : coin ? usdt.toFixed(2) : "";
  const check = checkQty(coin, px, o.filled, rule);
  const err = touched && !check.ok ? check.error : undefined;
  const pickUnit = (u: AmountUnit) => {
    if (u === src) return;
    if (dirty) setVal(u === "USDT" ? (coin ? usdt.toFixed(2) : "") : qtyText(coin, rule));
    setSrc(u);
    setUnit(u);
  };
  const typeAmount = (u: AmountUnit, v: string) => {
    setDirty(true);
    setSrc(u);
    setUnit(u);
    setVal(v);
  };
  const submit = async () => {
    setTouched(true);
    if (!check.ok) return;
    if (await modifyOrder(o.id, px, coin)) onClose();
  };
  return (
    <Dialog open onOpenChange={(v) => !v && onClose()}>
      <DialogContent title={`Modify Order · ${o.sym}`}>
        <form onSubmit={(e) => (e.preventDefault(), void submit())}>
          <DialogBody>
            <Field lg label="Price" suffix="USDT" inputMode="decimal" value={price} onChange={(e) => setPrice(e.target.value)} autoFocus disabled={!canAmend} />
            <Seg value={src} onChange={pickUnit} options={[{ value: "USDT", label: "Nhập theo USDT" }, { value: "COIN", label: `Nhập theo ${base}` }]} />
            <Field lg label="Amount" suffix="USDT" inputMode="decimal" value={usdtText}             onChange={(e) => typeAmount("USDT", e.target.value)} disabled={!canAmend} />
                        <Field lg label="Amount" suffix={base} inputMode="decimal" value={coinText} onChange={(e) => typeAmount("COIN", e.target.value)} disabled={!canAmend} />
            <Kv k="Sẽ gửi lên sàn"><b className="num">{coin ? `${qtyText(coin, rule)} ${base} ≈ ${fmt(coin * px)} USDT` : "—"}</b></Kv>
            <Kv k="Đã khớp"><b className="num">{o.filled} {base} ≈ {fmt(o.filled * (px || o.price))} USDT</b></Kv>
            {err && <span role="alert" className="text-xs text-dn">{err}</span>}
            {!canAmend && <span className="text-xs text-warn">Binance chỉ cho phép sửa lệnh LIMIT. Hãy hủy và đặt lại lệnh này.</span>}
          </DialogBody>
          <DialogFooter>
            <DialogClose asChild><Button>Hủy</Button></DialogClose>
            <Button variant="primary" type="submit" disabled={busy || !canAmend}>
              {busy && <Loader2 size={14} className="animate-spin" />}
              Lưu
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}

export function MarginDialog({ id, onClose }: { id: string; onClose: () => void }) {
  const p = useStore((s) => s.positions.find((x) => x.id === id));
  const balance = useStore((s) => s.balance);
  const positions = useStore((s) => s.positions);
  const marks = useStore((s) => s.marks);
  const adjustMargin = useStore((s) => s.adjustMargin);
  const busy = useStore((s) => !!s.busy["margin:" + id]);
  const [mode, setMode] = useState<"add" | "rm">("add");
  const [v, setV] = useState("");
  if (!p) return null;
  const submit = async () => {
    if (await adjustMargin(p.id, num(v), mode === "add")) onClose();
  };
  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent title={`Điều chỉnh ký quỹ · ${p.sym}`}>
        <form onSubmit={(e) => (e.preventDefault(), void submit())}>
          <DialogBody>
            <Seg value={mode} onChange={setMode} options={[{ value: "add", label: "Thêm ký quỹ" }, { value: "rm", label: "Giảm ký quỹ" }]} />
            <Field lg label="Số tiền" suffix="USDT" inputMode="decimal" placeholder="0.00" value={v} onChange={(e) => setV(e.target.value)} autoFocus />
            <Kv k="Ký quỹ hiện tại"><b className="num">{fmt(p.isoMargin)} USDT</b></Kv>
            <Kv k="Khả dụng"><b className="num">{fmt(acctMetrics(balance, positions, marks).av)} USDT</b></Kv>
          </DialogBody>
          <DialogFooter>
            <DialogClose asChild><Button>Hủy</Button></DialogClose>
            <Button variant="primary" type="submit" disabled={busy}>
              {busy && <Loader2 size={14} className="animate-spin" />}
              Xác nhận
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
