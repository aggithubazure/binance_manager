import * as React from "react";
import { Slot } from "@radix-ui/react-slot";
import { cva, type VariantProps } from "class-variance-authority";
import { cn } from "@/lib/utils";

const buttonVariants = cva(
  "inline-flex items-center justify-center gap-1.5 whitespace-nowrap rounded-md border font-semibold transition-colors disabled:pointer-events-none disabled:opacity-45",
  {
    variants: {
      variant: {
        default: "border-line bg-panel2 text-fg hover:bg-line",
        primary: "border-acc bg-acc text-acc-fg hover:border-[#f5c93a] hover:bg-[#f5c93a]",
        destructive: "border-dn bg-dn text-on hover:border-[#ff6277] hover:bg-[#ff6277]",
        ghost: "border-transparent bg-transparent text-fg hover:bg-hover",
        icon: "border-transparent bg-transparent text-mut hover:bg-hover hover:text-fg",
      },
      size: {
        default: "h-8 px-3.5",
        sm: "h-[26px] px-2.5 text-xs",
        icon: "size-8 p-0",
        iconSm: "size-7 p-0",
      },
    },
    defaultVariants: { variant: "default", size: "default" },
  },
);

export interface ButtonProps
  extends React.ButtonHTMLAttributes<HTMLButtonElement>,
    VariantProps<typeof buttonVariants> {
  asChild?: boolean;
}

export const Button = React.forwardRef<HTMLButtonElement, ButtonProps>(
  ({ className, variant, size, asChild, type = "button", ...props }, ref) => {
    const Comp = asChild ? Slot : "button";
    return <Comp ref={ref} type={type} className={cn(buttonVariants({ variant, size }), className)} {...props} />;
  },
);
Button.displayName = "Button";

/** Text-style row action (Edit TP/SL, Market, Cancel...) */
export function LinkBtn({
  tone = "acc",
  className,
  ...props
}: React.ButtonHTMLAttributes<HTMLButtonElement> & { tone?: "acc" | "dn" | "mut" }) {
  return (
    <button
      type="button"
      className={cn(
        "rounded px-1 py-0.5 text-xs font-semibold",
        tone === "acc" && "text-acc-text hover:bg-acc-bg",
        tone === "dn" && "text-dn hover:bg-dn-bg",
        tone === "mut" && "text-mut hover:bg-hover hover:text-fg",
        className,
      )}
      {...props}
    />
  );
}
