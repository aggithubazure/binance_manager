"use client";

import * as React from "react";
import { cn } from "@/lib/utils";

type FieldProps = Omit<React.InputHTMLAttributes<HTMLInputElement>, "size"> & {
  label?: React.ReactNode;
  labelClass?: string;
  suffix?: React.ReactNode;
  left?: boolean;
  lg?: boolean;
  invalid?: boolean;
  trailing?: React.ReactNode;
  wrapClass?: string;
};

/** Dense numeric input used across order entry and dialogs */
export const Field = React.forwardRef<HTMLInputElement, FieldProps>(
  ({ label, labelClass, suffix, left, lg, invalid, trailing, wrapClass, className, id, ...props }, ref) => {
    const auto = React.useId();
    const fid = id ?? auto;
    return (
      <div
        className={cn(
          "flex items-center gap-2 rounded-md border border-transparent bg-panel2 px-2.5 hover:border-line focus-within:border-acc",
          lg ? "h-10" : "h-9",
          invalid && "border-dn",
          wrapClass,
        )}
      >
        {label && (
          <label htmlFor={fid} className={cn("min-w-[38px] text-xs text-mut", labelClass)}>
            {label}
          </label>
        )}
        <input
          ref={ref}
          id={fid}
          className={cn(
            "min-w-0 flex-1 border-0 bg-transparent font-semibold outline-0 placeholder:font-normal placeholder:text-mut disabled:text-mut",
            left ? "text-left" : "text-right",
            className,
          )}
          {...props}
        />
        {trailing}
        {suffix && <span className="text-xs font-semibold text-mut">{suffix}</span>}
      </div>
    );
  },
);
Field.displayName = "Field";

export function FieldLabel({ children, htmlFor }: { children: React.ReactNode; htmlFor?: string }) {
  return (
    <label htmlFor={htmlFor} className="mb-1.5 block text-xs font-medium text-mut">
      {children}
    </label>
  );
}

interface SegProps<T extends string> {
  value: T;
  onChange: (v: T) => void;
  options: { value: T; label: React.ReactNode }[];
  accent?: boolean;
  className?: string;
  fill?: boolean;
  ariaLabel?: string;
}

export function Seg<T extends string>({ value, onChange, options, accent, className, fill, ariaLabel }: SegProps<T>) {
  return (
    <div role="group" aria-label={ariaLabel} className={cn("inline-flex gap-0.5 rounded-md bg-panel2 p-0.5", fill && "flex flex-1", className)}>
      {options.map((o) => (
        <button
          key={o.value}
          type="button"
          aria-pressed={o.value === value}
          onClick={() => onChange(o.value)}
          className={cn(
            "h-[26px] whitespace-nowrap rounded-[5px] px-[11px] text-xs font-semibold",
            fill && "flex-1",
            o.value === value
              ? accent
                ? "bg-acc text-acc-fg"
                : "bg-line text-fg"
              : "text-mut hover:text-fg",
          )}
        >
          {o.label}
        </button>
      ))}
    </div>
  );
}

export function Note({
  danger,
  icon,
  children,
  className,
}: {
  danger?: boolean;
  icon: React.ReactNode;
  children: React.ReactNode;
  className?: string;
}) {
  return (
    <div className={cn("flex gap-2.5 rounded-lg p-2.5 text-xs leading-normal", danger ? "bg-dn-bg" : "bg-warn-bg", className)}>
      <span className={cn("mt-0.5", danger ? "text-dn" : "text-warn")}>{icon}</span>
      <div>{children}</div>
    </div>
  );
}

export function Empty({
  icon,
  title,
  hint,
  children,
}: {
  icon: React.ReactNode;
  title: string;
  hint: string;
  children?: React.ReactNode;
}) {
  return (
    <div className="flex flex-col items-center gap-2.5 px-5 py-8 text-center text-mut">
      <span className="text-line">{icon}</span>
      <b className="text-sm text-fg">{title}</b>
      <span>{hint}</span>
      {children}
    </div>
  );
}

export function Kv({ k, children, col }: { k: string; children: React.ReactNode; col?: boolean }) {
  return (
    <div className={cn("flex justify-between text-xs", col && "flex-col")}>
      <span className="text-mut">{k}</span>
      {children}
    </div>
  );
}
