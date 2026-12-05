import { clr, sg } from "@/lib/utils";
import { tpslPreview } from "@/lib/pnl";

/** Estimated PnL / ROI row for a TP or SL price. Green when profitable, red when losing; flags a wrong-side price. */
export function PnlRow({ label, kind, isLong, entry, price, qty, lev }: { label: string; kind: "tp" | "sl"; isLong: boolean; entry: number; price: number; qty: number; lev: number }) {
  const r = tpslPreview(kind, isLong, entry, price, qty, lev);
  return (
    <div className="flex justify-between gap-2 px-0.5 text-[11.5px] text-mut" data-od-id={`pnl-${kind}`}>
      <span>{label}</span>
      {r ? (
        <b className={`num ${clr(r.pnl)}`}>
          {sg(r.pnl)} USDT · {sg(r.roi)}%{r.wrongSide ? (kind === "tp" ? " ⚠ TP đang lỗ" : " ⚠ SL đang lãi") : ""}
        </b>
      ) : (
        <b className="num">—</b>
      )}
    </div>
  );
}

export const FeeNote = () => <span className="px-0.5 text-[11px] text-mut">PnL ước tính, chưa gồm phí (taker ~0.05%/chiều) và funding.</span>;
