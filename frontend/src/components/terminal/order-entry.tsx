"use client";

import { useEffect, useState } from "react";
import { ChevronDown, Loader2, TriangleAlert } from "lucide-react";
import { useActiveAccount, useStore, type EntryForm } from "@/store/useStore";
import { acctMetrics } from "@/lib/calc";
import { getUnit, setUnit } from "@/lib/qty";
import { checkTpSl } from "@/lib/tpsl";
import { PnlRow, FeeNote } from "./pnl-row";
import { clamp, cn, fmt, num, sg } from "@/lib/utils";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/switch";
import { Field, Note, Seg } from "@/components/ui/field";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import { mask } from "@/components/layout/topbar";

const OT = ["Limit", "Market", "Stop Limit", "Stop Market", "Trailing Stop"];
const INIT: EntryForm = {
  type: "Limit",
  unit: "USDT",
  size: "",
  price: "",
  stop: "",
  callback: "1",
  activation: "",
  pct: 0,
  tpsl: false,
  tpMode: "price",
  tp: "",
  sl: "",
  trig: "Mark",
  reduce: false,
};

function LeveragePopover() {
  const sym = useStore((s) => s.sym);
  const cur = useStore((s) => s.lev[s.sym]);
  const setLev = useStore((s) => s.setLev);
  const busy = useStore((s) => !!s.busy.leverage);
  const [open, setOpen] = useState(false);
  const [v, setV] = useState(cur ?? 10);
  return (
    <Popover
      open={open}
      onOpenChange={(o) => {
        if (o) setV(cur ?? 10);
        setOpen(o);
      }}
    >
      <PopoverTrigger asChild>
        <button data-od-id="leverage-btn" aria-label={`Đòn bẩy ${sym}`} className="flex h-[30px] flex-1 items-center justify-center gap-1.5 rounded-md bg-panel2 px-3 font-bold hover:bg-line">
          {cur ? `${cur}x` : "—"} <ChevronDown size={12} />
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
          Đòn bẩy cao làm giá thanh lý gần giá vào lệnh hơn. Đòn bẩy tối đa phụ thuộc quy mô vị thế (Binance sẽ từ chối nếu vượt mức cho phép).
        </Note>
        <Button
          variant="primary"
          disabled={busy}
          onClick={async () => {
            if (await setLev(v)) setOpen(false);
          }}
        >
          {busy && <Loader2 size={14} className="animate-spin" />} Xác nhận
        </Button>
      </PopoverContent>
    </Popover>
  );
}

export function OrderEntry() {
  const sym = useStore((s) => s.sym);
  const rule = useStore((s) => s.rules[s.sym]);
  const ticker = useStore((s) => s.tickers[s.sym]);
  const mark = useStore((s) => s.marks[s.sym]);
  const levs = useStore((s) => s.lev);
  const marg = useStore((s) => s.marg[s.sym] ?? "Cross");
  const posMode = useStore((s) => s.posMode);
  const hide = useStore((s) => s.hide);
  const balance = useStore((s) => s.balance);
  const positions = useStore((s) => s.positions);
  const marks = useStore((s) => s.marks);
  const placing = useStore((s) => !!s.busy.place);
  const modeBusy = useStore((s) => !!s.busy.margin || !!s.busy.posmode);
  const setMargMode = useStore((s) => s.setMargMode);
  const togglePosMode = useStore((s) => s.togglePosMode);
  const placeOrder = useStore((s) => s.placeOrder);
  const account = useActiveAccount();
  const [f, setF] = useState<EntryForm>(INIT);
  const set = (p: Partial<EntryForm>) => setF((x) => ({ ...x, ...p }));
  useEffect(() => setF((x) => ({ ...x, price: "", stop: "", activation: "", size: "", pct: 0 })), [sym]);
  useEffect(() => setF((x) => ({ ...x, unit: getUnit() })), []);

  const dp = rule?.price_precision ?? 2;
  const qdp = rule?.quantity_precision ?? 3;
  const base = rule?.base_asset ?? sym.replace(/USDT$/, "");
  const last = ticker?.last_price ?? mark?.mark ?? 0;
  const lev = levs[sym] || 1;
  const m = acctMetrics(balance, positions, marks);
  const needP = !["Market", "Trailing Stop", "Stop Market"].includes(f.type);
  const needStop = ["Stop Limit", "Stop Market"].includes(f.type);

  const p = needP ? num(f.price) || last : last;
  const sz = num(f.size);
  const coin = p > 0 ? (f.unit === "USDT" ? sz / p : sz) : 0;
  const notional = coin * p;
  const cost = notional / lev;
  const max = m.av * lev;
  const liqL = p * (1 - 1 / lev + 0.004);
  const liqS = p * (1 + 1 / lev - 0.004);
  const disabled = !account || placing || !last;

  const setSizeFromPct = (pct: number) => {
    const n = (max * pct) / 100;
    set({ pct, size: n && p ? (f.unit === "USDT" ? n.toFixed(2) : (n / p).toFixed(qdp)) : "" });
  };
  const switchUnit = () => {
    const u = f.unit === "USDT" ? "COIN" : "USDT";
    setUnit(u);
    set({ unit: u, size: coin ? (u === "USDT" ? notional.toFixed(2) : coin.toFixed(qdp)) : "" });
  };
  const onSize = (v: string) => {
    const c = p ? (f.unit === "USDT" ? num(v) / p : num(v)) : 0;
    set({ size: v, pct: max ? clamp(Math.round(((c * p) / max) * 100), 0, 100) : 0 });
  };
  const place = async (side: "buy" | "sell") => {
    if (await placeOrder({ side, form: f, price: p, coin, cost })) set({ size: "", pct: 0, tp: "", sl: "" });
  };

  const tp = num(f.tp);
  const sl = num(f.sl);
  // Side is inferred from where the TP/SL sit relative to the entry price (both Buy/Sell buttons share this box)
  const isLong = tp ? tp > p : sl ? sl < p : true;
  const sideIssue = f.tpMode === "price" ? checkTpSl(isLong, tp, sl, p, "giá vào lệnh") : null;
  const ph = last ? fmt(last, dp) : "0.00";

  return (
    <aside className="flex flex-col gap-2.5 overflow-auto bg-panel p-3" data-od-id="order-entry" aria-label="Order entry">
      <div className="flex flex-wrap items-center gap-1.5">
        <Seg accent fill ariaLabel="Margin mode" value={marg} onChange={(v) => !modeBusy && account && void setMargMode(v)} options={["Cross", "Isolated"].map((x) => ({ value: x as "Cross", label: x }))} />
        <LeveragePopover />
        <button disabled={modeBusy || !account} onClick={() => void togglePosMode()} title="Đổi chế độ vị thế" className="h-[30px] rounded bg-acc-bg px-2.5 text-[11px] font-semibold text-acc-text hover:bg-acc hover:text-acc-fg disabled:opacity-50">
          {posMode}
        </button>
      </div>

      <div className="flex gap-3.5 overflow-x-auto border-b border-line [scrollbar-width:none] [&::-webkit-scrollbar]:hidden" data-od-id="order-types" role="tablist">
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

      {needStop && <Field label="Trigger" suffix="USDT" inputMode="decimal" placeholder={ph} value={f.stop} onChange={(e) => set({ stop: e.target.value })} />}
      {f.type === "Trailing Stop" && (
        <div className="grid grid-cols-2 gap-2.5">
          <Field label="Callback" suffix="%" inputMode="decimal" value={f.callback} onChange={(e) => set({ callback: e.target.value })} />
          <Field label="Act." inputMode="decimal" placeholder={ph} value={f.activation} onChange={(e) => set({ activation: e.target.value })} />
        </div>
      )}
      {needP ? (
        <Field
          label="Price"
          suffix="USDT"
          inputMode="decimal"
          placeholder={ph}
          value={f.price}
          onChange={(e) => set({ price: e.target.value })}
          trailing={<button className="rounded px-1 py-0.5 text-xs font-semibold text-acc-text hover:bg-acc-bg" onClick={() => set({ price: last.toFixed(dp) })}>Last</button>}
        />
      ) : (
        <Field label="Price" disabled value={f.type === "Trailing Stop" ? "Trailing" : "Market"} readOnly />
      )}
      <Field
        label="Size"
        inputMode="decimal"
        placeholder="0.00"
        value={f.size}
        onChange={(e) => onSize(e.target.value)}
        trailing={
          <button className="min-w-12 rounded px-1 py-0.5 text-xs font-semibold text-acc-text hover:bg-acc-bg" title="Đổi đơn vị" onClick={switchUnit}>
            {f.unit === "USDT" ? "USDT" : base} ⇄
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
        <Checkbox label="TP/SL" checked={f.tpsl && !f.reduce} disabled={f.reduce} onCheckedChange={(c) => set({ tpsl: c === true })} />
        {f.reduce && <span className="text-[11.5px] text-mut">TP/SL không dùng được cùng Reduce-Only (lệnh chỉ để đóng vị thế).</span>}
        {f.tpsl && !f.reduce && (
          <>
            {f.type !== "Market" && <span className="text-[11.5px] text-mut">Binance chỉ nhận TP/SL khi đã có vị thế: TP/SL được tự gửi ngay khi lệnh này khớp (giữ trang mở).</span>}
            <div className="flex justify-between gap-2">
              <Seg value={f.tpMode} onChange={(v) => set({ tpMode: v, tp: "", sl: "" })} options={[{ value: "price", label: "Giá" }, { value: "roi", label: "% ROI" }]} />
              <Seg value={f.trig} onChange={(v) => set({ trig: v })} options={[{ value: "Mark", label: "Mark" }, { value: "Last", label: "Last" }]} />
            </div>
            <Field label="TP" labelClass="text-up" inputMode="decimal" placeholder={f.tpMode === "price" ? "Take Profit" : "ROI %"} suffix={f.tpMode === "price" ? "USDT" : "%"} value={f.tp} onChange={(e) => set({ tp: e.target.value })} />
            <Field label="SL" labelClass="text-dn" inputMode="decimal" placeholder={f.tpMode === "price" ? "Stop Loss" : "ROI %"} suffix={f.tpMode === "price" ? "USDT" : "%"} value={f.sl} onChange={(e) => set({ sl: e.target.value })} />
            {f.tpMode === "price" ? (
              <>
                <PnlRow label={`TP dự kiến (${isLong ? "Long" : "Short"})`} kind="tp" isLong={isLong} entry={p} price={tp} qty={coin} lev={lev} />
                <PnlRow label="SL dự kiến" kind="sl" isLong={isLong} entry={p} price={sl} qty={coin} lev={lev} />
                {sideIssue && <span role="alert" className="text-[11.5px] text-dn">{sideIssue.title}: {sideIssue.msg}</span>}
                <FeeNote />
              </>
            ) : (
              <>
                <Est k="TP → giá Long / Short"><b className="num text-up">{tp ? `${fmt(p * (1 + tp / 100 / lev), dp)} / ${fmt(p * (1 - tp / 100 / lev), dp)}` : "—"}</b></Est>
                <Est k="SL → giá Long / Short"><b className="num text-dn">{sl ? `${fmt(p * (1 - Math.abs(sl) / 100 / lev), dp)} / ${fmt(p * (1 + Math.abs(sl) / 100 / lev), dp)}` : "—"}</b></Est>
                <Est k="PnL dự kiến TP / SL">
                  <b className="num">
                    {tp ? <span className="text-up">{sg((tp / 100) * cost)}</span> : "—"} / {sl ? <span className="text-dn">{sg((-Math.abs(sl) / 100) * cost)}</span> : "—"} USDT
                  </b>
                </Est>
                <FeeNote />
              </>
            )}
          </>
        )}
      </div>

      <Checkbox label="Reduce-Only" checked={f.reduce} onCheckedChange={(c) => set(c === true ? { reduce: true, tpsl: false } : { reduce: false })} />

      <div className="flex flex-col gap-[5px] border-t border-line py-2 text-xs">
        <Row k="Cost (Ký quỹ)"><b className="num">{fmt(cost)} USDT</b></Row>
        <Row k="Max Open"><b className="num">{fmt(max)} USDT</b></Row>
        <Row k="Est. Liq. Price (Long / Short)"><b className="num liq">{p ? `${fmt(liqL, dp)} / ${fmt(liqS, dp)}` : "—"}</b></Row>
      </div>

      <div className="mt-auto grid grid-cols-2 gap-2">
        <button disabled={disabled} onClick={() => void place("buy")} data-od-id="open-long" className="flex h-[46px] flex-col items-center justify-center rounded-lg bg-up text-sm font-bold leading-[1.15] text-on hover:bg-[#2fe39c] disabled:opacity-50">
          {placing ? <Loader2 size={16} className="animate-spin" /> : <>Open Long<small className="text-[10.5px] font-medium opacity-80">Buy</small></>}
        </button>
        <button disabled={disabled} onClick={() => void place("sell")} data-od-id="open-short" className="flex h-[46px] flex-col items-center justify-center rounded-lg bg-dn text-sm font-bold leading-[1.15] text-on hover:bg-[#ff6a7e] disabled:opacity-50">
          {placing ? <Loader2 size={16} className="animate-spin" /> : <>Open Short<small className="text-[10.5px] font-medium opacity-80">Sell</small></>}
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
