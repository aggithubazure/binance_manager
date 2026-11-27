"use client";

import { useState } from "react";
import { useAcc, useStore } from "@/store/useStore";
import { acctMetrics } from "@/lib/calc";
import { fmt, num } from "@/lib/utils";
import { Button } from "@/components/ui/button";
import { Dialog, DialogBody, DialogClose, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { Field, Kv, Seg } from "@/components/ui/field";

export function ModifyOrderDialog({ id, onClose }: { id: number; onClose: () => void }) {
  const o = useAcc().orders.find((x) => x.id === id);
  const { prices, modifyOrder } = useStore();
  const [price, setPrice] = useState(String(o?.price ?? ""));
  const [amt, setAmt] = useState(String(o?.amt ?? ""));
  if (!o) return null;
  const base = prices[o.sym].base;
  const submit = () => modifyOrder(o.id, num(price), num(amt)) && onClose();
  return (
    <Dialog open onOpenChange={(v) => !v && onClose()}>
      <DialogContent title={`Modify Order · ${o.sym}`}>
        <form onSubmit={(e) => (e.preventDefault(), submit())}>
          <DialogBody>
            <Field lg label="Price" suffix="USDT" inputMode="decimal" value={price} onChange={(e) => setPrice(e.target.value)} autoFocus />
            <Field lg label="Amount" suffix={base} inputMode="decimal" value={amt} onChange={(e) => setAmt(e.target.value)} />
            <Kv k="Đã khớp"><b className="num">{o.filled} {base}</b></Kv>
          </DialogBody>
          <DialogFooter>
            <DialogClose asChild><Button>Hủy</Button></DialogClose>
            <Button variant="primary" type="submit">Lưu</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}

export function MarginDialog({ id, onClose }: { id: number; onClose: () => void }) {
  const a = useAcc();
  const p = a.positions.find((x) => x.id === id);
  const { prices, lev, adjustMargin } = useStore();
  const [mode, setMode] = useState<"add" | "rm">("add");
  const [v, setV] = useState("");
  if (!p) return null;
  const submit = () => adjustMargin(p.id, num(v), mode === "add") && onClose();
  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent title={`Điều chỉnh ký quỹ · ${p.sym}`}>
        <form onSubmit={(e) => (e.preventDefault(), submit())}>
          <DialogBody>
            <Seg value={mode} onChange={setMode} options={[{ value: "add", label: "Thêm ký quỹ" }, { value: "rm", label: "Giảm ký quỹ" }]} />
            <Field lg label="Số tiền" suffix="USDT" inputMode="decimal" placeholder="0.00" value={v} onChange={(e) => setV(e.target.value)} autoFocus />
            <Kv k="Ký quỹ hiện tại"><b className="num">{fmt(p.margin)} USDT</b></Kv>
            <Kv k="Khả dụng"><b className="num">{fmt(acctMetrics(a, prices, lev).av)} USDT</b></Kv>
          </DialogBody>
          <DialogFooter>
            <DialogClose asChild><Button>Hủy</Button></DialogClose>
            <Button variant="primary" type="submit">Xác nhận</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
