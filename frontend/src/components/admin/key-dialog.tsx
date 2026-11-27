"use client";

import { useState } from "react";
import { Eye, EyeOff, ShieldCheck } from "lucide-react";
import { useStore } from "@/store/useStore";
import type { ApiKey } from "@/lib/types";
import { Button } from "@/components/ui/button";
import { Dialog, DialogBody, DialogClose, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { Field, FieldLabel, Note, Seg } from "@/components/ui/field";

export function KeyDialog({ id, onClose }: { id: string | null; onClose: () => void }) {
  const { keys, saveKey } = useStore();
  const k = id ? keys.find((x) => x.id === id) : undefined;
  const [label, setLabel] = useState(k?.label ?? "");
  const [key, setKey] = useState(k?.key ?? "");
  const [secret, setSecret] = useState("");
  const [showSec, setShowSec] = useState(false);
  const [env, setEnv] = useState<ApiKey["env"]>(k?.env ?? "Mainnet");
  const [err, setErr] = useState("");

  const submit = () => {
    const l = label.trim();
    const kk = key.trim();
    if (!l) return setErr("Vui lòng nhập Account Label.");
    if (kk.length < 16) return setErr("API Key không hợp lệ (tối thiểu 16 ký tự).");
    if (!id && secret.length < 16) return setErr("Secret Key không hợp lệ.");
    saveKey(id, { label: l, key: kk, env });
    onClose();
  };

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent wide title={id ? "Sửa API Key" : "Thêm API Key"}>
        <form onSubmit={(e) => (e.preventDefault(), submit())}>
          <DialogBody>
            <div>
              <FieldLabel htmlFor="kLabel">Account Label</FieldLabel>
              <Field id="kLabel" lg left placeholder="VD: TK Chính - Scalping" value={label} onChange={(e) => setLabel(e.target.value)} autoFocus />
            </div>
            <div>
              <FieldLabel htmlFor="kKey">API Key</FieldLabel>
              <Field id="kKey" lg left placeholder="Dán API Key từ Binance" autoComplete="off" spellCheck={false} value={key} onChange={(e) => setKey(e.target.value)} />
            </div>
            <div>
              <FieldLabel htmlFor="kSec">Secret Key</FieldLabel>
              <Field
                id="kSec"
                lg
                left
                type={showSec ? "text" : "password"}
                placeholder={id ? "Để trống nếu không đổi" : "Dán Secret Key"}
                autoComplete="new-password"
                value={secret}
                onChange={(e) => setSecret(e.target.value)}
                trailing={
                  <Button variant="icon" size="iconSm" aria-label="Ẩn/hiện secret" onClick={() => setShowSec((v) => !v)}>
                    {showSec ? <EyeOff size={16} /> : <Eye size={16} />}
                  </Button>
                }
              />
            </div>
            <div>
              <span className="mb-1.5 block text-xs font-medium text-mut">Môi trường</span>
              <Seg value={env} onChange={setEnv} options={[{ value: "Mainnet", label: "Mainnet" }, { value: "Futures Testnet", label: "Testnet" }]} />
            </div>
            <Note icon={<ShieldCheck size={16} />}>
              <b>Khuyến nghị bảo mật</b>
              <ul className="ml-4 mt-1 list-disc">
                <li>Bật quyền <b>Enable Futures</b> cho key này.</li>
                <li>Cấu hình <b>IP Whitelist</b> trên Binance (Restrict access to trusted IPs).</li>
                <li>Tuyệt đối <b className="text-dn">KHÔNG</b> bật <b>Enable Withdrawals</b>.</li>
              </ul>
            </Note>
            <div className="min-h-4 text-xs text-dn" role="alert">{err}</div>
          </DialogBody>
          <DialogFooter>
            <DialogClose asChild><Button>Hủy</Button></DialogClose>
            <Button variant="primary" type="submit">{id ? "Lưu thay đổi" : "Lưu & Kiểm tra kết nối"}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
