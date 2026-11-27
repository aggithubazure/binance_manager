"use client";

import { useState } from "react";
import { Check, KeyRound, Loader2, Pencil, Plus, ShieldCheck, Trash2, TriangleAlert } from "lucide-react";
import { useStore } from "@/store/useStore";
import { maskKey, tsFmt } from "@/lib/utils";
import type { ApiAccount } from "@/lib/types";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { ConfirmDialog } from "@/components/ui/confirm-dialog";
import { Empty, Note } from "@/components/ui/field";
import { Switch } from "@/components/ui/switch";
import { KeyDialog } from "./key-dialog";

const COLS = "grid grid-cols-[minmax(190px,1.3fr)_minmax(190px,1.2fr)_1.1fr_130px_150px_270px] items-center gap-3 max-[1180px]:grid-cols-2";

function KeyRow({ k, onEdit, onDelete }: { k: ApiAccount; onEdit: () => void; onDelete: () => void }) {
  const toggleKey = useStore((s) => s.toggleKey);
  const testKey = useStore((s) => s.testKey);
  const testing = useStore((s) => !!s.busy["test:" + k.id]);
  const toggling = useStore((s) => !!s.busy["toggle:" + k.id]);
  return (
    <div className={`${COLS} border-t border-line px-4 py-3.5 hover:bg-hover`} data-od-id={`key-${k.id}`}>
      <b>{k.label}</b>
      <div className="flex items-center gap-1.5">
        <span className="rounded-[5px] bg-panel2 px-2 py-1 font-mono text-xs">{maskKey(k.api_key)}</span>
      </div>
      <div className="flex flex-wrap gap-1.5">
        <Badge tone={k.is_testnet ? "warn" : "acc"}>{k.is_testnet ? "Testnet" : "Mainnet"}</Badge>
        <Badge tone={k.last_verified_at ? "up" : "default"}>
          {k.last_verified_at ? <Check size={11} /> : <TriangleAlert size={11} />} {k.last_verified_at ? "Đã xác minh" : "Chưa xác minh"}
        </Badge>
      </div>
      <div className="flex items-center gap-2">
        <Switch checked={k.is_active} disabled={toggling} onCheckedChange={() => void toggleKey(k.id)} aria-label={`Bật/tắt ${k.label}`} />
        <span className={k.is_active ? "text-up" : "text-mut"}>{k.is_active ? "Active" : "Inactive"}</span>
      </div>
      <div className="text-mut">{k.last_verified_at ? tsFmt(new Date(k.last_verified_at).getTime()) : "—"}</div>
      <div className="flex justify-end gap-0.5">
        <Button size="sm" onClick={() => void testKey(k.id)} disabled={testing}>
          {testing ? <><Loader2 size={12} className="animate-spin" /> Testing…</> : "Test Connection"}
        </Button>
        <Button size="sm" variant="ghost" onClick={onEdit}><Pencil size={13} /> Edit</Button>
        <Button size="sm" variant="ghost" className="text-dn" onClick={onDelete}><Trash2 size={13} /> Delete</Button>
      </div>
    </div>
  );
}

export function AdminPage() {
  const accounts = useStore((s) => s.accounts);
  const loaded = useStore((s) => s.accountsLoaded);
  const deleteKey = useStore((s) => s.deleteKey);
  const [editing, setEditing] = useState<{ id: string | null } | null>(null);
  const [del, setDel] = useState<ApiAccount | null>(null);
  return (
    <div className="mx-auto max-w-[1500px] px-6 pb-10 pt-5" data-od-id="admin">
      <div className="mb-[18px] flex flex-wrap items-end justify-between gap-4">
        <div>
          <h1 className="m-0 text-[22px] font-bold tracking-tight">Admin / API Keys</h1>
          <p className="mt-1 text-mut">Quản lý kết nối Binance Futures API · {accounts.length} key</p>
        </div>
        <Button variant="primary" onClick={() => setEditing({ id: null })} data-od-id="add-api-key"><Plus size={15} /> Add API Key</Button>
      </div>

      <div className="rounded-[10px] border border-line bg-panel">
        {accounts.length ? (
          <>
            <div className={`${COLS} px-4 py-2.5 text-[11px] text-mut max-[1180px]:hidden`}>
              <span>Account</span><span>API Key</span><span>Môi trường / Quyền</span><span>Trạng thái</span><span>Last Verified</span><span className="text-right">Hành động</span>
            </div>
            {accounts.map((k) => <KeyRow key={k.id} k={k} onEdit={() => setEditing({ id: k.id })} onDelete={() => setDel(k)} />)}
          </>
        ) : (
          <Empty
            icon={<KeyRound size={44} />}
            title={loaded ? "Chưa có API Key nào" : "Đang tải danh sách…"}
            hint="Thêm Binance Futures API Key để bắt đầu giao dịch và đồng bộ vị thế."
          >
            <Button variant="primary" onClick={() => setEditing({ id: null })}><Plus size={15} /> Add API Key</Button>
          </Empty>
        )}
      </div>

      <Note className="mt-3" icon={<ShieldCheck size={16} />}>
        Secret Key chỉ được lưu mã hóa (Fernet) phía server và không bao giờ hiển thị lại sau khi lưu. Luôn bật <b>IP Whitelist</b> và không cấp quyền <b>Enable Withdrawals</b>.
      </Note>

      {editing && <KeyDialog id={editing.id} onClose={() => setEditing(null)} />}
      <ConfirmDialog open={!!del} onOpenChange={(o) => !o && setDel(null)} title="Xóa API Key" label="Xóa vĩnh viễn" onConfirm={async () => {
        if (del) await deleteKey(del.id);
      }}>
        Xóa <b>{del?.label}</b>? Kết nối sẽ bị ngắt và Secret Key bị xóa khỏi hệ thống. Vị thế trên Binance <b>không</b> bị ảnh hưởng.
      </ConfirmDialog>
    </div>
  );
}
