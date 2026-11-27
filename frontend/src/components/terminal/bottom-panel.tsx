"use client";

import { useState } from "react";
import { Inbox, Plus, ShieldCheck } from "lucide-react";
import { useAcc, useStore } from "@/store/useStore";
import { condRows, dir, liqP, maint, markOf, pnl, ratioCls, roi } from "@/lib/calc";
import { clr, cn, fmt, sg } from "@/lib/utils";
import type { Order } from "@/lib/types";
import { SymCell } from "./sym-cell";
import { Badge } from "@/components/ui/badge";
import { Button, LinkBtn } from "@/components/ui/button";
import { ConfirmDialog } from "@/components/ui/confirm-dialog";
import { Empty } from "@/components/ui/field";
import { TpSlDialog } from "./tpsl-dialog";
import { MarginDialog, ModifyOrderDialog } from "./order-dialogs";
import { CloseLimitPopover } from "./close-limit-popover";

function PositionsTable({ onTpSl, onMargin }: { onTpSl: (id: number) => void; onMargin: (id: number) => void }) {
  const a = useAcc();
  const { prices, closeMarket } = useStore();
  if (!a.positions.length)
    return <Empty icon={<Inbox size={40} />} title="Chưa có vị thế đang mở" hint="Đặt lệnh Market ở panel bên phải để mở vị thế đầu tiên." />;
  return (
    <table>
      <thead>
        <tr>
          <th>Symbol</th>
          <th className="r">Size</th>
          <th className="r">Entry</th>
          <th className="r">Mark</th>
          <th className="r">Liq. Price</th>
          <th className="r">Margin Ratio</th>
          <th className="r">Margin</th>
          <th className="r">Unrealized PnL (ROI)</th>
          <th>TP / SL</th>
          <th className="r">Close</th>
        </tr>
      </thead>
      <tbody>
        {a.positions.map((p) => {
          const s = prices[p.sym];
          const pl = pnl(p, prices);
          const r = roi(p, prices);
          const mr = (maint(p, prices) / (p.margin + pl)) * 100;
          return (
            <tr key={p.id} data-od-id={`position-row-${p.sym.toLowerCase()}`}>
              <td><SymCell p={p} /></td>
              <td className="r num">
                <b className={clr(dir(p))}>{fmt(p.size * markOf(prices, p.sym))}</b>
                <span className="sub">{p.size} {s.base}</span>
              </td>
              <td className="r num">{fmt(p.entry, s.dp)}</td>
              <td className="r num">{fmt(markOf(prices, p.sym), s.dp)}</td>
              <td className="r num liq">{fmt(liqP(p), s.dp)}</td>
              <td className={cn("r num", ratioCls(mr * 10))}>{mr.toFixed(2)}%</td>
              <td className="r num">
                {fmt(p.margin)}
                {p.mode === "Isolated" && (
                  <button
                    onClick={() => onMargin(p.id)}
                    aria-label="Điều chỉnh ký quỹ"
                    className="ml-1.5 inline-grid size-[18px] place-items-center rounded bg-panel2 align-middle text-acc-text hover:bg-acc hover:text-acc-fg"
                  >
                    <Plus size={12} />
                  </button>
                )}
                <span className="sub">{p.mode}</span>
              </td>
              <td className="r num">
                <b className={clr(pl)}>{sg(pl)} USDT</b>
                <span className={cn("sub", clr(r))}>{sg(r)}%</span>
              </td>
              <td className="num">
                <span className="text-up">{p.tp ? fmt(p.tp, s.dp) : "—"}</span>
                <span className="sub !text-xs text-dn">{p.sl ? fmt(p.sl, s.dp) : "—"}</span>
              </td>
              <td>
                <div className="flex justify-end gap-0.5">
                  <LinkBtn onClick={() => onTpSl(p.id)}>Edit TP/SL</LinkBtn>
                  <LinkBtn tone="dn" onClick={() => closeMarket(p.id)}>Market</LinkBtn>
                  <CloseLimitPopover position={p} />
                </div>
              </td>
            </tr>
          );
        })}
      </tbody>
    </table>
  );
}

function OrdersTable({ onModify }: { onModify: (id: number) => void }) {
  const a = useAcc();
  const { prices, cancelOrder } = useStore();
  if (!a.orders.length)
    return <Empty icon={<Inbox size={40} />} title="Không có lệnh chờ" hint="Lệnh Limit / Stop đang chờ khớp sẽ hiển thị tại đây." />;
  const time = (o: Order) =>
    new Date(o.t).toLocaleString("en-GB", { hour: "2-digit", minute: "2-digit", second: "2-digit", day: "2-digit", month: "2-digit" });
  return (
    <table>
      <thead>
        <tr>
          <th>Thời gian</th><th>Symbol</th><th>Loại</th><th>Side</th>
          <th className="r">Price</th><th className="r">Amount (Filled/Total)</th><th>Trigger</th><th></th><th className="r">Thao tác</th>
        </tr>
      </thead>
      <tbody>
        {a.orders.map((o) => (
          <tr key={o.id} data-od-id={`order-row-${o.id}`}>
            <td className="num text-mut">{time(o)}</td>
            <td><b>{o.sym}</b></td>
            <td>{o.type}</td>
            <td><Badge tone={o.side === "buy" ? "up" : "dn"}>{o.side === "buy" ? "Buy" : "Sell"}</Badge></td>
            <td className="r num">{fmt(o.price, prices[o.sym].dp)}</td>
            <td className="r num">{o.filled} / {o.amt} {prices[o.sym].base}</td>
            <td className="num text-mut">{o.trig}</td>
            <td>{o.reduce && <Badge tone="warn">Reduce-Only</Badge>}</td>
            <td>
              <div className="flex justify-end gap-0.5">
                <LinkBtn onClick={() => onModify(o.id)}>Modify</LinkBtn>
                <LinkBtn tone="dn" onClick={() => cancelOrder(o.id)}>Cancel</LinkBtn>
              </div>
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

function CondTable({ onTpSl }: { onTpSl: (id: number) => void }) {
  const a = useAcc();
  const { prices, removeCond } = useStore();
  const rows = condRows(a, prices);
  if (!rows.length)
    return <Empty icon={<ShieldCheck size={40} />} title="Chưa có lệnh TP/SL" hint="Đặt TP/SL cho vị thế để bảo vệ lợi nhuận và giới hạn rủi ro." />;
  return (
    <table>
      <thead>
        <tr><th>Symbol</th><th>Loại</th><th>Trigger</th><th className="r">Ước tính PnL</th><th>Phạm vi</th><th className="r">Thao tác</th></tr>
      </thead>
      <tbody>
        {rows.map(({ p, kind, type, trig, val }) => {
          const est = (val - p.entry) * p.size * dir(p);
          return (
            <tr key={p.id + kind}>
              <td><b>{p.sym}</b> <Badge tone={p.side === "long" ? "up" : "dn"}>{p.side === "long" ? "Long" : "Short"} {p.lev}x</Badge></td>
              <td><Badge tone={kind === "tp" ? "up" : "dn"}>{kind === "tp" ? "TP" : "SL"}</Badge> {type}</td>
              <td className="num">{trig}</td>
              <td className={cn("r num", clr(est))}>{sg(est)} USDT</td>
              <td className="text-mut">Close All (Position)</td>
              <td>
                <div className="flex justify-end gap-0.5">
                  <LinkBtn onClick={() => onTpSl(p.id)}>Edit</LinkBtn>
                  <LinkBtn tone="dn" onClick={() => removeCond(p.id, kind)}>Cancel</LinkBtn>
                </div>
              </td>
            </tr>
          );
        })}
      </tbody>
    </table>
  );
}

export function BottomPanel() {
  const a = useAcc();
  const { tab, setTab, prices, closeAll, cancelAll } = useStore();
  const [tpslId, setTpslId] = useState<number | null>(null);
  const [marginId, setMarginId] = useState<number | null>(null);
  const [modId, setModId] = useState<number | null>(null);
  const [confirm, setConfirm] = useState<"close" | "cancel" | null>(null);
  const tabs = [
    { id: "positions", label: "Positions", n: a.positions.length },
    { id: "orders", label: "Open Orders", n: a.orders.length },
    { id: "cond", label: "TP/SL & Conditional", n: condRows(a, prices).length },
  ] as const;
  const up = a.positions.reduce((s, p) => s + pnl(p, prices), 0);

  return (
    <div className="flex flex-col" data-od-id="positions-orders">
      <div className="flex h-10 items-center gap-1 border-b border-line px-3" role="tablist">
        {tabs.map((t) => (
          <button
            key={t.id}
            role="tab"
            aria-selected={tab === t.id}
            onClick={() => setTab(t.id)}
            className={cn(
              "relative flex h-10 items-center gap-1.5 whitespace-nowrap px-2.5 font-semibold",
              tab === t.id ? "text-fg after:absolute after:inset-x-2 after:-bottom-px after:h-0.5 after:bg-acc" : "text-mut hover:text-fg",
            )}
          >
            {t.label}
            <span className={cn("rounded-[10px] px-1.5 text-[11px]", tab === t.id ? "bg-acc text-acc-fg" : "bg-panel2 text-mut")}>{t.n}</span>
          </button>
        ))}
        <div className="ml-auto flex items-center gap-1.5">
          {tab === "positions" && a.positions.length > 0 && (
            <Button size="sm" variant="destructive" onClick={() => setConfirm("close")} data-od-id="close-all">Close All Positions</Button>
          )}
          {tab === "orders" && a.orders.length > 0 && (
            <Button size="sm" onClick={() => setConfirm("cancel")} data-od-id="cancel-all">Cancel All</Button>
          )}
        </div>
      </div>
      <div className="tw flex-1">
        {tab === "positions" && <PositionsTable onTpSl={setTpslId} onMargin={setMarginId} />}
        {tab === "orders" && <OrdersTable onModify={setModId} />}
        {tab === "cond" && <CondTable onTpSl={setTpslId} />}
      </div>

      {tpslId !== null && <TpSlDialog id={tpslId} onClose={() => setTpslId(null)} />}
      {marginId !== null && <MarginDialog id={marginId} onClose={() => setMarginId(null)} />}
      {modId !== null && <ModifyOrderDialog id={modId} onClose={() => setModId(null)} />}

      <ConfirmDialog open={confirm === "close"} onOpenChange={(o) => !o && setConfirm(null)} title="Close All Positions" label="Đóng tất cả vị thế" onConfirm={closeAll}>
        Đóng <b>{a.positions.length}</b> vị thế theo giá Market.
        <br />
        PnL dự kiến: <b className={cn("num", clr(up))}>{sg(up)} USDT</b>. Thao tác không thể hoàn tác.
      </ConfirmDialog>
      <ConfirmDialog open={confirm === "cancel"} onOpenChange={(o) => !o && setConfirm(null)} title="Cancel All Orders" label="Hủy tất cả lệnh" onConfirm={cancelAll}>
        Hủy <b>{a.orders.length}</b> lệnh đang chờ trên mọi hợp đồng. Margin đang giữ sẽ được hoàn lại.
      </ConfirmDialog>
    </div>
  );
}
