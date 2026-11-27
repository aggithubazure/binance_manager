import { Badge } from "@/components/ui/badge";
import type { Position } from "@/lib/types";

export function SymCell({ p }: { p: Pick<Position, "sym" | "side" | "lev" | "mode"> }) {
  return (
    <div className="flex flex-col gap-[3px]">
      <b className="text-[13px]">
        {p.sym} <span className="font-medium text-mut">Perp</span>
      </b>
      <div className="flex gap-1">
        <Badge tone={p.side === "long" ? "up" : "dn"}>{p.side === "long" ? "Long" : "Short"}</Badge>
        <Badge>{p.lev}x</Badge>
        <Badge>{p.mode}</Badge>
      </div>
    </div>
  );
}
