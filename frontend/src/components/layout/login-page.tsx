"use client";

import { useState } from "react";
import { Loader2, Zap } from "lucide-react";
import { useStore } from "@/store/useStore";
import { Button } from "@/components/ui/button";
import { Field } from "@/components/ui/field";
import { Toaster } from "@/components/ui/toaster";

export function LoginPage() {
  const login = useStore((s) => s.login);
  const [user, setUser] = useState("");
  const [pass, setPass] = useState("");
  const [busy, setBusy] = useState(false);

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (busy || !user || !pass) return;
    setBusy(true);
    await login(user.trim(), pass);
    setBusy(false);
  };

  return (
    <div className="grid h-screen place-items-center bg-bg px-4">
      <form onSubmit={submit} className="flex w-[360px] max-w-full flex-col gap-4 rounded-xl border border-line bg-panel p-6 shadow-pop" aria-label="Đăng nhập">
        <div className="flex items-center gap-2.5 text-base font-bold">
          <div className="grid size-8 place-items-center rounded-md bg-acc text-acc-fg">
            <Zap size={16} />
          </div>
          <span>
            Futures <span className="text-acc-text">USDⓈ-M</span>
          </span>
        </div>
        <p className="text-xs text-mut">Đăng nhập tài khoản quản trị để quản lý API Key và giao dịch.</p>
        <Field label="User" left lg autoFocus autoComplete="username" value={user} onChange={(e) => setUser(e.target.value)} labelClass="min-w-[52px]" />
        <Field label="Mật khẩu" left lg type="password" autoComplete="current-password" value={pass} onChange={(e) => setPass(e.target.value)} labelClass="min-w-[52px]" />
        <Button type="submit" variant="primary" className="h-10" disabled={busy || !user || !pass}>
          {busy && <Loader2 size={14} className="animate-spin" />}
          Đăng nhập
        </Button>
      </form>
      <Toaster />
    </div>
  );
}
