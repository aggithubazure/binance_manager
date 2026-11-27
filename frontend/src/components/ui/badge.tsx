import * as React from "react";
import { cva, type VariantProps } from "class-variance-authority";
import { cn } from "@/lib/utils";

const badgeVariants = cva(
  "inline-flex h-5 items-center gap-1 whitespace-nowrap rounded px-[7px] text-[11px] font-semibold",
  {
    variants: {
      tone: {
        default: "bg-panel2 text-mut",
        up: "bg-up-bg text-up",
        dn: "bg-dn-bg text-dn",
        warn: "bg-warn-bg text-warn",
        acc: "bg-acc-bg text-acc-text",
      },
    },
    defaultVariants: { tone: "default" },
  },
);

export function Badge({
  className,
  tone,
  ...props
}: React.HTMLAttributes<HTMLSpanElement> & VariantProps<typeof badgeVariants>) {
  return <span className={cn(badgeVariants({ tone }), className)} {...props} />;
}
