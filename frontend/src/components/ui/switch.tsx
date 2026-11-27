"use client";

import * as React from "react";
import * as SwitchPrimitive from "@radix-ui/react-switch";
import * as CheckboxPrimitive from "@radix-ui/react-checkbox";
import { Check } from "lucide-react";
import { cn } from "@/lib/utils";

export function Switch({ className, ...props }: React.ComponentProps<typeof SwitchPrimitive.Root>) {
  return (
    <SwitchPrimitive.Root
      className={cn(
        "relative h-5 w-9 shrink-0 rounded-full bg-line transition-colors data-[state=checked]:bg-up",
        className,
      )}
      {...props}
    >
      <SwitchPrimitive.Thumb className="block size-4 translate-x-0.5 rounded-full bg-white transition-transform data-[state=checked]:translate-x-[18px]" />
    </SwitchPrimitive.Root>
  );
}

export function Checkbox({
  label,
  className,
  ...props
}: React.ComponentProps<typeof CheckboxPrimitive.Root> & { label: React.ReactNode }) {
  return (
    <label className="flex cursor-pointer select-none items-center gap-2">
      <CheckboxPrimitive.Root
        className={cn(
          "grid size-4 place-items-center rounded border border-mut data-[state=checked]:border-acc data-[state=checked]:bg-acc",
          className,
        )}
        {...props}
      >
        <CheckboxPrimitive.Indicator>
          <Check size={12} strokeWidth={3} className="text-acc-fg" />
        </CheckboxPrimitive.Indicator>
      </CheckboxPrimitive.Root>
      {label}
    </label>
  );
}
