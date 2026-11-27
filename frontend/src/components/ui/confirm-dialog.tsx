"use client";

import { TriangleAlert } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Dialog, DialogBody, DialogClose, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { Note } from "@/components/ui/field";

interface Props {
  open: boolean;
  onOpenChange: (o: boolean) => void;
  title: string;
  label: string;
  danger?: boolean;
  onConfirm: () => void;
  children: React.ReactNode;
}

export function ConfirmDialog({ open, onOpenChange, title, label, danger = true, onConfirm, children }: Props) {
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
            onClick={() => {
              onConfirm();
              onOpenChange(false);
            }}
          >
            {label}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
