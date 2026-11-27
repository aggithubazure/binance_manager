"use client";

import { useState } from "react";
import { Loader2, TriangleAlert } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Dialog, DialogBody, DialogClose, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { Note } from "@/components/ui/field";

interface Props {
  open: boolean;
  onOpenChange: (o: boolean) => void;
  title: string;
  label: string;
  danger?: boolean;
  onConfirm: () => void | Promise<unknown>;
  children: React.ReactNode;
}

export function ConfirmDialog({ open, onOpenChange, title, label, danger = true, onConfirm, children }: Props) {
  const [busy, setBusy] = useState(false);
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={title}>
        <DialogBody>
          <Note danger={danger} icon={<TriangleAlert size={16} />}>
            {children}
          </Note>
        </DialogBody>
        <DialogFooter>
          <DialogClose asChild>
            <Button>Hủy</Button>
          </DialogClose>
          <Button
            variant={danger ? "destructive" : "primary"}
            disabled={busy}
            onClick={async () => {
              setBusy(true);
              try {
                await onConfirm();
              } finally {
                setBusy(false);
                onOpenChange(false);
              }
            }}
          >
            {busy && <Loader2 size={14} className="animate-spin" />}
            {label}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
