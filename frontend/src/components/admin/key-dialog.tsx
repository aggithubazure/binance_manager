"use client";

import { useState } from "react";
import { Eye, EyeOff, Loader2, ShieldCheck } from "lucide-react";
import { useStore } from "@/store/useStore";
import { Button } from "@/components/ui/button";
import { Dialog, DialogBody, DialogClose, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { Field, FieldLabel, Note, Seg } from "@/components/ui/field";

type Env = "Mainnet" | "Testnet";

export function KeyDialog({ id, onClose }: { id: string | null; onClose: () => void }) {
  const k = useStore((s) => (id ? s.accounts.find((x) => x.id === id) : undefined));
  const saveKey = useStore((s) => s.saveKey);
  const busy = useStore((s) => !!s.busy.savekey);
  const [label, setLabel] = useState(k?.label ?? "");
  const [key, setKey] = useState("");
  const [secret, setSecret] = useState("");
  const [showSec, setShowSec] = useState(false);
  const [env, setEnv] = useState<Env>(k?.is_testnet ? "Testnet" : "Mainnet");
  const [err, setErr] = useState("");

  const submit = async () => {
    const l = label.trim();
    const kk = key.trim();
    const ss = secret.trim();
    const rotate = !!(kk || ss);
    if (!l) return setErr("Vui lòng nhập Account Label.");
    if ((!id || rotate) && kk.length < 16) return setErr("API Key không hợp lệ (tối thiểu 16 ký tự).");
    if ((!id || rotate) && ss.length < 16) return setErr("Secret Key không hợp lệ (cần nhập cả API Key và Secret Key khi đổi key).");
    setErr("");
    if (await saveKey(id, { label: l, key: kk, secret: ss, testnet: env === "Testnet", rotate })) onClose();
  };

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent wide title={id ? "Sửa API Key" : "Thêm API Key"}>
        <form onSubmit={(e) => (e.preventDefault(), void submit())}>
          <DialogBody>
            <div>
              <FieldLabel htmlFor="kLabel">Account Label</FieldLabel>
              <Field id="kLabel" lg left placeholder="VD: TK Chính - Scalping" value={label} onChange={(e) => setLabel(e.target.value)} autoFocus />
            </div>
            <div>
              <FieldLabel htmlFor="kKey">API Key</FieldLabel>
              <Field id="kKey" lg left placeholder={id ? `${k?.api_key ?? ""} — để trống nếu không đổi` : "Dán API Key từ Binance"} autoComplete="off" spellCheck={false} value={key} onChange={(e) => setKey(e.target.value)} />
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
              <Seg value={env} onChange={setEnv} options={[{ value: "Mainnet", label: "Mainnet" }, { value: "Testnet", label: "Testnet" }]} />
              {id && <span className="mt-1 block text-[11.5px] text-mut">Môi trường chỉ đổi được khi nhập lại cả API Key và Secret Key.</span>}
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
            <Button variant="primary" type="submit" disabled={busy}>
              {busy && <Loader2 size={14} className="animate-spin" />}
              {id ? "Lưu thay đổi" : "Lưu & Kiểm tra kết nối"}
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
