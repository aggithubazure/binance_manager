"use client";

import { useEffect } from "react";
import { Check, X, Zap } from "lucide-react";
import { useStore } from "@/store/useStore";
import { cn } from "@/lib/utils";
import type { ToastItem } from "@/lib/types";

function Toast({ t }: { t: ToastItem }) {
  const dismiss = useStore((s) => s.dismissToast);
  useEffect(() => {
    const id = setTimeout(() => dismiss(t.id), t.ms ?? 4400);
    return () => clearTimeout(id);
  }, [t.id, t.ms, dismiss]);
  const Icon = t.type === "ok" ? Check : t.type === "er" ? X : Zap;
  return (
    <div
      role={t.type === "er" ? "alert" : "status"}
      className="flex gap-2.5 rounded-[10px] border border-line bg-panel2 px-3.5 py-3 shadow-pop [animation:toast-in_.2s_ease-out]"
    >
      <div
        className={cn(
          "grid size-[22px] flex-none place-items-center rounded-full",
          t.type === "ok" && "bg-up text-on",
          t.type === "er" && "bg-dn text-on",
          t.type === "in" && "bg-acc text-acc-fg",
        )}
      >
        <Icon size={13} />
      </div>
      <div className="min-w-0 flex-1">
        <b className="block text-[13px]">{t.title}</b>
        {t.msg && <span className="text-xs text-mut">{t.msg}</span>}
      </div>
      <button aria-label="Đóng thông báo" onClick={() => dismiss(t.id)} className="self-start text-mut hover:text-fg">
        <X size={14} />
      </button>
    </div>
  );
}

export function Toaster() {
  const toasts = useStore((s) => s.toasts);
  return (
    <div className="fixed bottom-4 right-4 z-120 flex w-[340px] max-w-[calc(100vw-32px)] flex-col gap-2" data-testid="toasts">
      {toasts.map((t) => (
        <Toast key={t.id} t={t} />
      ))}
    </div>
  );
}
