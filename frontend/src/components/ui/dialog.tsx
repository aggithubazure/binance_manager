"use client";

import * as React from "react";
import * as DialogPrimitive from "@radix-ui/react-dialog";
import { X } from "lucide-react";
import { cn } from "@/lib/utils";

export const Dialog = DialogPrimitive.Root;

export function DialogContent({
  className,
  title,
  children,
  wide,
  ...props
}: Omit<React.ComponentProps<typeof DialogPrimitive.Content>, "title"> & { title: React.ReactNode; wide?: boolean }) {
  return (
    <DialogPrimitive.Portal>
      <DialogPrimitive.Overlay className="fixed inset-0 z-100 bg-black/60" />
      <DialogPrimitive.Content
        aria-describedby={undefined}
        className={cn(
          "fixed left-1/2 top-1/2 z-101 max-h-[calc(100vh-40px)] -translate-x-1/2 -translate-y-1/2 overflow-auto rounded-xl border border-line bg-panel shadow-pop",
          wide ? "w-[min(520px,calc(100vw-40px))]" : "w-[min(460px,calc(100vw-40px))]",
          className,
        )}
        {...props}
      >
        <div className="flex items-start justify-between px-[18px] pb-1 pt-4">
          <DialogPrimitive.Title asChild>
            <div className="text-base font-bold">{title}</div>
          </DialogPrimitive.Title>
          <DialogPrimitive.Close
            aria-label="Đóng"
            className="grid size-8 place-items-center rounded-md text-mut hover:bg-hover hover:text-fg"
          >
            <X size={16} />
          </DialogPrimitive.Close>
        </div>
        {children}
      </DialogPrimitive.Content>
    </DialogPrimitive.Portal>
  );
}

export const DialogBody = ({ className, ...p }: React.HTMLAttributes<HTMLDivElement>) => (
  <div className={cn("flex flex-col gap-3 px-[18px] pb-1 pt-2.5", className)} {...p} />
);
export const DialogFooter = ({ className, ...p }: React.HTMLAttributes<HTMLDivElement>) => (
  <div className={cn("flex justify-end gap-2 px-[18px] pb-[18px] pt-3.5", className)} {...p} />
);
export const DialogClose = DialogPrimitive.Close;
