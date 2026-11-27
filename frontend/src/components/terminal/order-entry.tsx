"use client";

import { useEffect, useState } from "react";
import { ChevronDown, TriangleAlert } from "lucide-react";
import { useAcc, useStore, type EntryForm } from "@/store/useStore";
import { acctMetrics, markOf } from "@/lib/calc";
import { clamp, cn, fmt, num, sg } from "@/lib/utils";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/switch";
import { Field, Note, Seg } from "@/components/ui/field";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import { mask } from "@/components/layout/topbar";

const OT = ["Limit", "Market", "Stop Limit", "Stop Market", "Trailing Stop"];
const INIT: EntryForm = { type: "Limit", unit: "USDT", size: "", price: "", stop: "", pct: 0, tpsl: false, tpMode: "price", tp: "", sl: "", trig: "Mark", reduce: false };

function LeveragePopover() {
  const { sym, lev, setLev } = useStore();
  const [open, setOpen] = useState(false);
  const [v, setV] = useState(lev[sym]);
  return (
    <Popover
      open={open}
      onOpenChange={(o) => {
        if (o) setV(lev[sym]);
        setOpen(o);
      }}
    >
      <PopoverTrigger asChild>
        <button data-od-id="leverage-btn" className="flex h-[30px] flex-1 items-center justify-center gap-1.5 rounded-md bg-panel2 px-3 font-bold hover:bg-line">
          {lev[sym]}x <ChevronDown size={12} />
        </button>
      </PopoverTrigger>
      <PopoverContent>
        <div className="flex justify-between"><b>Adjust Leverage</b><b className="num text-acc-text">{v}x</b></div>
        <input type="range" className="rng" min={1} max={125} value={v} onChange={(e) => setV(+e.target.value)} aria-label="Leverage" />
        <div className="grid grid-cols-4 gap-1.5">
          {[5, 10, 20, 50].map((x) => (
            <button key={x} onClick={() => setV(x)} className={cn("h-[26px] rounded-[5px] text-xs font-semibold", v === x ? "bg-acc-bg text-acc-text" : "bg-panel2 text-mut hover:bg-line hover:text-fg")}>
              {x}x
            </button>
          ))}
        </div>
        <Note icon={<TriangleAlert size={14} />} className="text-[11px]">
          Đòn bẩy cao làm giá thanh lý gần giá vào lệnh hơn. Đòn bẩy tối đa phụ thuộc quy mô vị thế.
        </Note>
        <Button variant="primary" onClick={() => (setLev(v), setOpen(false))}>Xác nhận</Button>
      </PopoverContent>
    </Popover>
  );
}

export function OrderEntry() {
  const { sym, prices, lev: levs, marg, posMode, hide, setMargMode, togglePosMode, placeOrder } = useStore();
  const acc = useAcc();
  const [f, setF] = useState<EntryForm>(INIT);
  const set = (p: Partial<EntryForm>) => setF((x) => ({ ...x, ...p }));
  useEffect(() => setF((x) => ({ ...x, price: "", size: "", pct: 0 })), [sym]);

  const s = prices[sym];
  const lev = levs[sym];
  const m = acctMetrics(acc, prices, levs);
  const needP = !["Market", "Trailing Stop"].includes(f.type);
  const needStop = ["Stop Limit", "Stop Market"].includes(f.type);

  const p = needP ? num(f.price) || s.last : s.last;
  const sz = num(f.size);
  const coin = f.unit === "USDT" ? sz / p : sz;
  const notional = coin * p;
  const cost = notional / lev;
  const max = m.av * lev;
  const liqL = p * (1 - 1 / lev + 0.004);
  const liqS = p * (1 + 1 / lev - 0.004);

  const setSizeFromPct = (pct: number) => {
    const n = (max * pct) / 100;
    set({ pct, size: n ? (f.unit === "USDT" ? n.toFixed(2) : (n / p).toFixed(sym === "BTCUSDT" ? 3 : 2)) : "" });
  };
  const switchUnit = () => {
    const u = f.unit === "USDT" ? "COIN" : "USDT";
    set({ unit: u, size: coin ? (u === "USDT" ? notional.toFixed(2) : coin.toFixed(4)) : "" });
  };
  const onSize = (v: string) => {
    const c = f.unit === "USDT" ? num(v) / p : num(v);
    set({ size: v, pct: max ? clamp(Math.round(((c * p) / max) * 100), 0, 100) : 0 });
  };
  const place = (side: "buy" | "sell") => {
    if (placeOrder({ side, form: f, price: p, coin, cost })) set({ size: "", pct: 0, tp: "", sl: "" });
  };

  const tp = num(f.tp);
  const sl = num(f.sl);
  const d = tp > p || (sl && sl < p) ? 1 : -1;
  const e = (x: number) => (x - p) * coin * d;
  const pnlTxt = (x: number) => `${sg(e(x))} USDT · ${sg(cost ? (e(x) / cost) * 100 : 0)}%`;

  return (
    <aside className="flex flex-col gap-2.5 overflow-auto bg-panel p-3" data-od-id="order-entry" aria-label="Order entry">
      <div className="flex flex-wrap items-center gap-1.5">
        <Seg accent fill ariaLabel="Margin mode" value={marg[sym]} onChange={setMargMode} options={["Cross", "Isolated"].map((x) => ({ value: x as "Cross", label: x }))} />
        <LeveragePopover />
        <button onClick={togglePosMode} title="Đổi chế độ vị thế" className="h-[30px] rounded bg-acc-bg px-2.5 text-[11px] font-semibold text-acc-text hover:bg-acc hover:text-acc-fg">
          {posMode}
        </button>
      </div>

      <div className="flex gap-3.5 overflow-x-auto border-b border-line" data-od-id="order-types" role="tablist">
        {OT.map((t) => (
          <button
            key={t}
            role="tab"
            aria-selected={f.type === t}
            onClick={() => set({ type: t })}
            className={cn("relative h-[30px] whitespace-nowrap text-xs font-semibold", f.type === t ? "text-fg after:absolute after:inset-x-0 after:-bottom-px after:h-0.5 after:bg-acc" : "text-mut hover:text-fg")}
          >
            {t}
          </button>
        ))}
      </div>

      <div className="flex justify-between text-xs text-mut"><span>Khả dụng</span><b className="num text-fg">{mask(hide, fmt(m.av))} USDT</b></div>

      {needStop && <Field label="Trigger" suffix="USDT" inputMode="decimal" placeholder={fmt(markOf(prices, sym), s.dp)} value={f.stop} onChange={(e) => set({ stop: e.target.value })} />}
      {f.type === "Trailing Stop" && (
        <div className="grid grid-cols-2 gap-2.5">
          <Field label="Callback" suffix="%" inputMode="decimal" defaultValue="1.0" />
          <Field label="Act." inputMode="decimal" placeholder={fmt(markOf(prices, sym), s.dp)} />
        </div>
      )}
      {needP ? (
        <Field
          label="Price"
          suffix="USDT"
          inputMode="decimal"
          placeholder={fmt(s.last, s.dp)}
          value={f.price}
          onChange={(e) => set({ price: e.target.value })}
          trailing={<button className="rounded px-1 py-0.5 text-xs font-semibold text-acc-text hover:bg-acc-bg" onClick={() => set({ price: s.last.toFixed(s.dp) })}>Last</button>}
        />
      ) : (
        <Field label="Price" disabled value={f.type === "Market" ? "Market" : "Trailing"} readOnly />
      )}
      <Field
        label="Size"
        inputMode="decimal"
        placeholder="0.00"
        value={f.size}
        onChange={(e) => onSize(e.target.value)}
        trailing={
          <button className="min-w-12 rounded px-1 py-0.5 text-xs font-semibold text-acc-text hover:bg-acc-bg" title="Đổi đơn vị" onClick={switchUnit}>
            {f.unit === "USDT" ? "USDT" : s.base} ⇄
          </button>
        }
      />
      <div>
        <input type="range" className="rng" min={0} max={100} step={1} value={f.pct} onChange={(e) => setSizeFromPct(+e.target.value)} aria-label="% số dư khả dụng" />
        <div className="grid grid-cols-4 gap-1.5">
          {[25, 50, 75, 100].map((x) => (
            <button key={x} onClick={() => setSizeFromPct(x)} className={cn("h-[26px] rounded-[5px] text-xs font-semibold", f.pct === x ? "bg-acc-bg text-acc-text" : "bg-panel2 text-mut hover:bg-line hover:text-fg")}>
              {x}%
            </button>
          ))}
        </div>
      </div>

      <div className="flex flex-col gap-2 rounded-lg border border-dashed border-line p-2.5" data-od-id="tpsl-box">
        <Checkbox label="TP/SL" checked={f.tpsl} onCheckedChange={(c) => set({ tpsl: c === true })} />
        {f.tpsl && (
          <>
            <div className="flex justify-between gap-2">
              <Seg value={f.tpMode} onChange={(v) => set({ tpMode: v, tp: "", sl: "" })} options={[{ value: "price", label: "Giá" }, { value: "roi", label: "% ROI" }]} />
              <Seg value={f.trig} onChange={(v) => set({ trig: v })} options={[{ value: "Mark", label: "Mark" }, { value: "Last", label: "Last" }]} />
            </div>
            <Field label="TP" labelClass="text-up" inputMode="decimal" placeholder={f.tpMode === "price" ? "Take Profit" : "ROI %"} suffix={f.tpMode === "price" ? "USDT" : "%"} value={f.tp} onChange={(e) => set({ tp: e.target.value })} />
            <Field label="SL" labelClass="text-dn" inputMode="decimal" placeholder={f.tpMode === "price" ? "Stop Loss" : "ROI %"} suffix={f.tpMode === "price" ? "USDT" : "%"} value={f.sl} onChange={(e) => set({ sl: e.target.value })} />
            {f.tpMode === "price" ? (
              <>
                <Est k={`TP dự kiến (${d > 0 ? "Long" : "Short"})`}><b className="num text-up">{tp ? pnlTxt(tp) : "—"}</b></Est>
                <Est k="SL dự kiến"><b className="num text-dn">{sl ? pnlTxt(sl) : "—"}</b></Est>
              </>
            ) : (
              <>
                <Est k="TP → giá Long / Short"><b className="num text-up">{tp ? `${fmt(p * (1 + tp / 100 / lev), s.dp)} / ${fmt(p * (1 - tp / 100 / lev), s.dp)}` : "—"}</b></Est>
                <Est k="SL → giá Long / Short"><b className="num text-dn">{sl ? `${fmt(p * (1 - Math.abs(sl) / 100 / lev), s.dp)} / ${fmt(p * (1 + Math.abs(sl) / 100 / lev), s.dp)}` : "—"}</b></Est>
                <Est k="PnL dự kiến TP / SL">
                  <b className="num">
                    {tp ? <span className="text-up">{sg((tp / 100) * cost)}</span> : "—"} / {sl ? <span className="text-dn">{sg((-Math.abs(sl) / 100) * cost)}</span> : "—"} USDT
                  </b>
                </Est>
              </>
            )}
          </>
        )}
      </div>

      <Checkbox label="Reduce-Only" checked={f.reduce} onCheckedChange={(c) => set({ reduce: c === true })} />

      <div className="flex flex-col gap-[5px] border-t border-line py-2 text-xs">
        <Row k="Cost (Ký quỹ)"><b className="num">{fmt(cost)} USDT</b></Row>
        <Row k="Max Open"><b className="num">{fmt(max)} USDT</b></Row>
        <Row k="Est. Liq. Price (Long / Short)"><b className="num liq">{fmt(liqL, s.dp)} / {fmt(liqS, s.dp)}</b></Row>
      </div>

      <div className="mt-auto grid grid-cols-2 gap-2">
        <button onClick={() => place("buy")} data-od-id="open-long" className="flex h-[46px] flex-col items-center justify-center rounded-lg bg-up text-sm font-bold leading-[1.15] text-on hover:bg-[#2fe39c]">
          Open Long<small className="text-[10.5px] font-medium opacity-80">Buy</small>
        </button>
        <button onClick={() => place("sell")} data-od-id="open-short" className="flex h-[46px] flex-col items-center justify-center rounded-lg bg-dn text-sm font-bold leading-[1.15] text-on hover:bg-[#ff6a7e]">
          Open Short<small className="text-[10.5px] font-medium opacity-80">Sell</small>
        </button>
      </div>
    </aside>
  );
}

const Est = ({ k, children }: { k: string; children: React.ReactNode }) => (
  <div className="flex justify-between px-0.5 text-[11.5px] text-mut"><span>{k}</span>{children}</div>
);
const Row = ({ k, children }: { k: string; children: React.ReactNode }) => (
  <div className="flex justify-between"><span className="text-mut">{k}</span>{children}</div>
);
