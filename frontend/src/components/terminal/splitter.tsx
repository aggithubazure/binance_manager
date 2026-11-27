"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { cn } from "@/lib/utils";

const clamp = (v: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, v));

/** Persisted pixel size; read from localStorage after mount to keep SSR markup stable. */
export function usePersistedSize(key: string, def: number) {
  const [size, setSize] = useState(def);
  useEffect(() => {
    const v = Number(localStorage.getItem(key));
    if (Number.isFinite(v) && v > 0) setSize(v);
  }, [key]);
  const save = useCallback((v: number) => localStorage.setItem(key, String(Math.round(v))), [key]);
  return [size, setSize, save] as const;
}

interface Props {
  /** "vertical" = a vertical line dragged left/right (resizes a width); "horizontal" = a horizontal line dragged up/down. */
  orientation: "vertical" | "horizontal";
  /** Size (px) of the panel that sits after the handle (right / bottom); dragging towards the start grows it. */
  value: number;
  onChange: (v: number) => void;
  onCommit: (v: number) => void;
  min: number;
  /** Max size, given the handle's positioned parent size (width or height). */
  max: (parentSize: number) => number;
  def: number;
  label: string;
  className?: string;
  style?: React.CSSProperties;
}

export function Splitter({ orientation, value, onChange, onCommit, min, max, def, label, className, style }: Props) {
  const ref = useRef<HTMLDivElement>(null);
  const drag = useRef<{ start: number; base: number; limit: number } | null>(null);
  const [active, setActive] = useState(false);
  const vertical = orientation === "vertical";

  const limit = () => {
    const p = ref.current?.offsetParent as HTMLElement | null;
    return max(p ? (vertical ? p.clientWidth : p.clientHeight) : Infinity);
  };
  const stop = () => {
    document.body.style.userSelect = "";
    document.body.style.cursor = "";
    setActive(false);
  };
  useEffect(() => stop, []); // eslint-disable-line react-hooks/exhaustive-deps

  return (
    <div
      ref={ref}
      role="separator"
      aria-orientation={vertical ? "vertical" : "horizontal"}
      aria-label={label}
      aria-valuenow={Math.round(value)}
      aria-valuemin={min}
      tabIndex={0}
      title="Kéo để đổi kích thước · nhấp đúp để đặt lại"
      style={style}
      className={cn(
        "group absolute z-20 touch-none select-none outline-none max-[1180px]:hidden",
        vertical ? "w-2 cursor-col-resize" : "h-2 cursor-row-resize",
        className,
      )}
      onPointerDown={(e) => {
        if (e.button !== 0) return;
        e.currentTarget.setPointerCapture(e.pointerId);
        drag.current = { start: vertical ? e.clientX : e.clientY, base: value, limit: limit() };
        document.body.style.userSelect = "none";
        document.body.style.cursor = vertical ? "col-resize" : "row-resize";
        setActive(true);
      }}
      onPointerMove={(e) => {
        const d = drag.current;
        if (!d) return;
        const delta = d.start - (vertical ? e.clientX : e.clientY);
        onChange(clamp(d.base + delta, min, Math.max(min, d.limit)));
      }}
      onPointerUp={(e) => {
        if (!drag.current) return;
        e.currentTarget.releasePointerCapture(e.pointerId);
        drag.current = null;
        stop();
        onCommit(value);
      }}
      onPointerCancel={() => {
        drag.current = null;
        stop();
      }}
      onDoubleClick={() => {
        onChange(def);
        onCommit(def);
      }}
      onKeyDown={(e) => {
        const grow = vertical ? "ArrowLeft" : "ArrowUp";
        const shrink = vertical ? "ArrowRight" : "ArrowDown";
        if (e.key !== grow && e.key !== shrink && e.key !== "Home") return;
        e.preventDefault();
        const step = e.shiftKey ? 48 : 12;
        const next = e.key === "Home" ? def : clamp(value + (e.key === grow ? step : -step), min, Math.max(min, limit()));
        onChange(next);
        onCommit(next);
      }}
    >
      <span
        className={cn(
          "pointer-events-none absolute bg-acc transition-opacity",
          vertical ? "inset-y-0 left-1/2 w-0.5 -translate-x-1/2" : "inset-x-0 top-1/2 h-0.5 -translate-y-1/2",
          active ? "opacity-100" : "opacity-0 group-hover:opacity-70 group-focus-visible:opacity-70",
        )}
      />
    </div>
  );
}
