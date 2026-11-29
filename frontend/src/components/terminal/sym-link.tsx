"use client";

import { useStore } from "@/store/useStore";
import { cn } from "@/lib/utils";

export function SymLink({ sym, className, children }: { sym: string; className?: string; children?: React.ReactNode }) {
  const openChart = useStore((s) => s.openChart);
  return (
    <button
      type="button"
      data-od-id="sym-link"
      title={`Xem biểu đồ ${sym}`}
      onClick={() => openChart(sym)}
      className={cn("cursor-pointer text-left font-bold hover:text-acc hover:underline focus-visible:underline", className)}
    >
      {children ?? sym}
    </button>
  );
}
