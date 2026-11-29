"use client";

import { useState } from "react";
import { Inbox, Plus, ShieldCheck } from "lucide-react";
import { useStore } from "@/store/useStore";
import { condRows, dir, initMargin, markOf, orderRefPrice, orderTrig, pnl, roi } from "@/lib/calc";
import type { Order } from "@/lib/types";
import { clr, cn, fmt, sg, tsFmt } from "@/lib/utils";
import { ORDER_LABEL } from "@/lib/normalize";
import { pendingKey } from "@/lib/tpsl";
import { SymCell } from "./sym-cell";
import { SymLink } from "./sym-link";
import { Badge } from "@/components/ui/badge";
import { Button, LinkBtn } from "@/components/ui/button";
import { ConfirmDialog } from "@/components/ui/confirm-dialog";
import { Empty } from "@/components/ui/field";
import { TpSlDialog } from "./tpsl-dialog";
import { MarginDialog, ModifyOrderDialog } from "./order-dialogs";
import { CloseLimitPopover } from "./close-limit-popover";

const useDp = () => {
  const rules = useStore((s) => s.rules);
  return (sym: string) => rules[sym]?.price_precision ?? 2;
};
const useBase = () => {
  const rules = useStore((s) => s.rules);
  return (sym: string) => rules[sym]?.base_asset ?? sym.replace(/USDT$/, "");
};

function PositionsTable({ onTpSl, onMargin }: { onTpSl: (id: string) => void; onMargin: (id: string) => void }) {
  const positions = useStore((s) => s.positions);
  const marks = useStore((s) => s.marks);
  const loaded = useStore((s) => s.loaded);
  const busy = useStore((s) => s.busy);
  const closeMarket = useStore((s) => s.closeMarket);
  const dp = useDp();
  const base = useBase();
  if (!positions.length)
    return (
      <Empty
        icon={<Inbox size={40} />}
        title={loaded ? "Chưa có vị thế đang mở" : "Đang tải vị thế…"}
        hint={loaded ? "Đặt lệnh Market ở panel bên phải để mở vị thế đầu tiên." : "Dữ liệu được lấy từ Binance qua backend."}
      />
    );
  return (
    <table>
      <thead>
        <tr>
          <th>Symbol</th>
          <th className="r">Size (USDT / coin)</th>
          <th className="r">Entry</th>
          <th className="r">Mark</th>
          <th className="r">Liq. Price</th>
          <th className="r">Margin</th>
          <th className="r">Unrealized PnL (ROI)</th>
          <th>TP / SL</th>
          <th className="r">Close</th>
        </tr>
      </thead>
      <tbody>
        {positions.map((p) => {
          const mk = markOf(marks, p);
          const pl = pnl(p, mk);
          const r = roi(p, mk);
          const iso = p.mode === "Isolated";
          return (
            <tr key={p.id} data-od-id={`position-row-${p.sym.toLowerCase()}`}>
              <td><SymCell p={p} /></td>
              <td className="r num">
                <b className={clr(dir(p))}>{fmt(p.size * mk)}</b>
                <span className="sub">{p.size} {base(p.sym)}</span>
              </td>
              <td className="r num">{fmt(p.entry, dp(p.sym))}</td>
              <td className="r num">{fmt(mk, dp(p.sym))}</td>
              <td className="r num liq">{p.liq > 0 ? fmt(p.liq, dp(p.sym)) : "—"}</td>
              <td className="r num">
                {fmt(iso ? p.isoMargin : initMargin(p))}
                {iso && (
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
                <span className="text-up">{p.tp ? fmt(p.tp.price, dp(p.sym)) : "—"}</span>
                <span className="sub !text-xs text-dn">{p.sl ? fmt(p.sl.price, dp(p.sym)) : "—"}</span>
              </td>
              <td>
                <div className="flex justify-end gap-0.5">
                  <LinkBtn onClick={() => onTpSl(p.id)}>Edit TP/SL</LinkBtn>
                  <LinkBtn tone="dn" disabled={!!busy["close:" + p.id]} onClick={() => void closeMarket(p.id)}>Market</LinkBtn>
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
  const orders = useStore((s) => s.orders);
  const loaded = useStore((s) => s.loaded);
  const busy = useStore((s) => s.busy);
  const cancelOrder = useStore((s) => s.cancelOrder);
  const marks = useStore((s) => s.marks);
  const pending = useStore((s) => s.pending);
  const acct = useStore((s) => s.acct);
  const dp = useDp();
  const base = useBase();
  const ref = (o: Order) => orderRefPrice(o, marks[o.sym]?.mark ?? 0);
  if (!orders.length)
    return (
      <Empty
        icon={<Inbox size={40} />}
        title={loaded ? "Không có lệnh chờ" : "Đang tải lệnh…"}
        hint="Lệnh Limit / Stop đang chờ khớp sẽ hiển thị tại đây."
      />
    );
  return (
    <table>
      <thead>
        <tr>
          <th>Thời gian</th><th>Symbol</th><th>Loại</th><th>Side</th>
          <th className="r">Price</th><th className="r">Amount (Filled/Total)</th><th>Trigger</th><th></th><th className="r">Thao tác</th>
        </tr>
      </thead>
      <tbody>
        {orders.map((o) => (
          <tr key={(o.isAlgo ? "a" : "o") + o.id} data-od-id={`order-row-${o.id}`}>
            <td className="num text-mut">{tsFmt(o.t)}</td>
            <td><SymLink sym={o.sym} /></td>
            <td>{ORDER_LABEL[o.type] ?? o.type}{o.isAlgo && <span className="ml-1 text-[10.5px] text-mut" title="Lệnh điều kiện (Algo Order API)">· Algo</span>}</td>
            <td><Badge tone={o.side === "buy" ? "up" : "dn"}>{o.side === "buy" ? "Buy" : "Sell"}</Badge></td>
            <td className="r num">{o.price ? fmt(o.price, dp(o.sym)) : "Market"}</td>
            <td className="r num">
              {o.closePosition ? (
                "Close Position"
              ) : (
                <>
                  {o.filled} / {o.amt} {base(o.sym)}
                  <span className="sub" title={ref(o).src === "limit" ? "Quy đổi theo giá lệnh" : ref(o).src === "trigger" ? "Quy đổi theo giá trigger" : "Quy đổi theo Mark price"}>
                    ≈ {o.filled > 0 ? `${fmt(o.filled * ref(o).price)} / ` : ""}{fmt(o.amt * ref(o).price)} USDT{ref(o).src === "limit" ? "" : ref(o).src === "trigger" ? " (trigger)" : " (mark)"}
                  </span>
                </>
              )}
            </td>
            <td className="num text-mut">{orderTrig(o, dp(o.sym))}</td>
            <td>
              {(o.reduce || o.closePosition) && <Badge tone="warn">{o.closePosition ? "Close" : "Reduce-Only"}</Badge>}
              {acct && pending[pendingKey(acct, o.id)] && (
                <span
                  className="ml-1 inline-block"
                  title={`TP/SL sẽ tự đặt khi lệnh khớp: TP ${pending[pendingKey(acct, o.id)].tp || "—"} · SL ${pending[pendingKey(acct, o.id)].sl || "—"}`}
                  data-od-id={`pending-tpsl-${o.id}`}
                >
                  <Badge tone="up">TP/SL chờ</Badge>
                </span>
              )}
            </td>
            <td>
              <div className="flex justify-end gap-0.5">
                {(o.isAlgo || o.type === "LIMIT" || (!o.reduce && !o.closePosition)) && <LinkBtn onClick={() => onModify(o.id)}>Modify</LinkBtn>}
                <LinkBtn tone="dn" disabled={!!busy["cancel:" + o.id]} onClick={() => void cancelOrder(o.id)}>Cancel</LinkBtn>
              </div>
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

function CondTable({ onTpSl }: { onTpSl: (id: string) => void }) {
  const positions = useStore((s) => s.positions);
  const busy = useStore((s) => s.busy);
  const removeCond = useStore((s) => s.removeCond);
  const marks = useStore((s) => s.marks);
  const base = useBase();
  const dp = useDp();
  const rows = condRows(positions, dp);
  if (!rows.length)
    return <Empty icon={<ShieldCheck size={40} />} title="Chưa có lệnh TP/SL" hint="Đặt TP/SL cho vị thế để bảo vệ lợi nhuận và giới hạn rủi ro." />;
  return (
    <table>
      <thead>
        <tr><th>Symbol</th><th>Loại</th><th>Trigger</th><th className="r">Ước tính PnL</th><th>Phạm vi</th><th className="r">Thao tác</th></tr>
      </thead>
      <tbody>
        {rows.map(({ p, kind, type, trig, val, orderId }) => {
          const est = (val - p.entry) * p.size * dir(p);
          return (
            <tr key={p.id + kind} data-order-id={orderId}>
              <td><SymLink sym={p.sym} /> <Badge tone={p.side === "long" ? "up" : "dn"}>{p.side === "long" ? "Long" : "Short"} {p.lev}x</Badge></td>
              <td><Badge tone={kind === "tp" ? "up" : "dn"}>{kind === "tp" ? "TP" : "SL"}</Badge> {type}</td>
              <td className="num">{trig}</td>
              <td className={cn("r num", clr(est))}>{sg(est)} USDT</td>
              <td className="text-mut">Close All (Position)<span className="sub">≈ {fmt(p.size * markOf(marks, p))} USDT · {p.size} {base(p.sym)}</span></td>
              <td>
                <div className="flex justify-end gap-0.5">
                  <LinkBtn onClick={() => onTpSl(p.id)}>Edit</LinkBtn>
                  <LinkBtn tone="dn" disabled={!!busy["tpsl:" + p.id + kind]} onClick={() => void removeCond(p.id, kind)}>Cancel</LinkBtn>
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
  const positions = useStore((s) => s.positions);
  const orders = useStore((s) => s.orders);
  const marks = useStore((s) => s.marks);
  const tab = useStore((s) => s.tab);
  const setTab = useStore((s) => s.setTab);
  const closeAll = useStore((s) => s.closeAll);
  const cancelAll = useStore((s) => s.cancelAll);
  const dp = useDp();
  const [tpslId, setTpslId] = useState<string | null>(null);
  const [marginId, setMarginId] = useState<string | null>(null);
  const [modId, setModId] = useState<number | null>(null);
  const [confirm, setConfirm] = useState<"close" | "cancel" | null>(null);
  const tabs = [
    { id: "positions", label: "Positions", n: positions.length },
    { id: "orders", label: "Open Orders", n: orders.length },
    { id: "cond", label: "TP/SL & Conditional", n: condRows(positions, dp).length },
  ] as const;
  const up = positions.reduce((s, p) => s + pnl(p, markOf(marks, p)), 0);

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
          {tab === "positions" && positions.length > 0 && (
            <Button size="sm" variant="destructive" onClick={() => setConfirm("close")} data-od-id="close-all">Close All Positions</Button>
          )}
          {tab === "orders" && orders.length > 0 && (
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
        Đóng <b>{positions.length}</b> vị thế theo giá Market.
        <br />
        PnL dự kiến: <b className={cn("num", clr(up))}>{sg(up)} USDT</b>. Thao tác không thể hoàn tác.
      </ConfirmDialog>
      <ConfirmDialog open={confirm === "cancel"} onOpenChange={(o) => !o && setConfirm(null)} title="Cancel All Orders" label="Hủy tất cả lệnh" onConfirm={cancelAll}>
        Hủy <b>{orders.length}</b> lệnh đang chờ trên mọi hợp đồng. Margin đang giữ sẽ được hoàn lại.
      </ConfirmDialog>
    </div>
  );
}
