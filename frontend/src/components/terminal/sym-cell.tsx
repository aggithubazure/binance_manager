import { Badge } from "@/components/ui/badge";
import type { Position } from "@/lib/types";
import { SymLink } from "./sym-link";

export function SymCell({ p, link = true }: { p: Pick<Position, "sym" | "side" | "lev" | "mode">; link?: boolean }) {
  return (
    <div className="flex flex-col gap-[3px]">
      <b className="text-[13px]">
        {link ? <SymLink sym={p.sym} /> : p.sym} <span className="font-medium text-mut">Perp</span>
      </b>
      <div className="flex gap-1">
        <Badge tone={p.side === "long" ? "up" : "dn"}>{p.side === "long" ? "Long" : "Short"}</Badge>
        <Badge>{p.lev}x</Badge>
        <Badge>{p.mode}</Badge>
      </div>
    </div>
  );
}
