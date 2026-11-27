"use client";

import { useState } from "react";
import { Check, ChevronDown, Eye, EyeOff, Plus } from "lucide-react";
import { useActiveAccount, useStore } from "@/store/useStore";
import { acctMetrics, ratioCls } from "@/lib/calc";
import { cn, fmt, sg } from "@/lib/utils";
import type { WsState } from "@/lib/types";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";

export const mask = (hide: boolean, v: string) => (hide ? "••••••" : v);

function AccountSwitcher() {
  const [open, setOpen] = useState(false);
  const accounts = useStore((s) => s.accounts);
  const acct = useStore((s) => s.acct);
  const hide = useStore((s) => s.hide);
  const balance = useStore((s) => s.balance);
  const switchAcct = useStore((s) => s.switchAcct);
  const setView = useStore((s) => s.setView);
  const k = useActiveAccount();
  const active = accounts.filter((x) => x.is_active);
  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <button
          data-od-id="account-switcher"
          className="flex h-[34px] max-w-[230px] items-center gap-2 rounded-lg border border-line bg-panel2 px-2.5 hover:border-mut"
        >
          <span className={cn("size-2 rounded-full", k ? "bg-up shadow-[0_0_0_3px_var(--up-bg)]" : "bg-mut")} />
          <span className="truncate font-semibold">{k ? k.label : "Chưa có tài khoản"}</span>
          {k && <Badge tone={k.is_testnet ? "warn" : "default"}>{k.is_testnet ? "Testnet" : "Mainnet"}</Badge>}
          <ChevronDown size={14} />
        </button>
      </PopoverTrigger>
      <PopoverContent align="start" className="w-[270px] gap-0.5 rounded-[10px] p-1.5">
        {active.length ? (
          active.map((x) => (
            <button
              key={x.id}
              onClick={() => {
                switchAcct(x.id);
                setOpen(false);
              }}
              className={cn("flex w-full items-center gap-2.5 rounded-md px-2.5 py-2 text-left hover:bg-hover", x.id === acct && "bg-acc-bg")}
            >
              <span className={cn("size-2 rounded-full", x.last_verified_at ? "bg-up" : "bg-warn")} />
              <div className="min-w-0 flex-1">
                <b>{x.label}</b>
                <span className="sub">
                  {x.is_testnet ? "Testnet" : "Mainnet"}
                  {x.id === acct && balance ? ` · ${mask(hide, fmt(balance.wallet_balance))} USDT` : ""}
                </span>
              </div>
              {x.id === acct && <Check size={14} />}
            </button>
          ))
        ) : (
          <div className="p-4 text-center text-mut">Chưa có tài khoản active</div>
        )}
        <div className="mt-1.5 border-t border-line pt-1.5">
          <button
            onClick={() => {
              setView("admin");
              setOpen(false);
            }}
            className="flex w-full items-center gap-2.5 rounded-md px-2.5 py-2 text-left font-bold text-acc-text hover:bg-hover"
          >
            <Plus size={14} /> Thêm / quản lý API Key
          </button>
        </div>
      </PopoverContent>
    </Popover>
  );
}

function Metric({ label, children, hideSm }: { label: string; children: React.ReactNode; hideSm?: boolean }) {
  return (
    <div className={cn("flex flex-col whitespace-nowrap leading-tight", hideSm && "max-[1180px]:hidden")}>
      <small className="text-[11px] text-mut">{label}</small>
      <b className="num text-[13px] font-semibold">{children}</b>
    </div>
  );
}

const WS_LABEL: Record<WsState, string> = {
  idle: "Chưa kết nối",
  connecting: "Đang kết nối…",
  live: "Realtime",
  reconnecting: "Reconnecting…",
  failed: "Mất kết nối",
};

function WsStatus() {
  const state = useStore((s) => s.wsState);
  const ping = useStore((s) => s.ping);
  const note = useStore((s) => s.wsNote);
  const dot =
    state === "live"
      ? "bg-up shadow-[0_0_0_3px_var(--up-bg)]"
      : state === "failed" || state === "idle"
        ? "bg-dn shadow-[0_0_0_3px_var(--dn-bg)]"
        : "bg-warn shadow-[0_0_0_3px_var(--warn-bg)] [animation:pulse-dot_1s_infinite]";
  return (
    <div className="flex items-center gap-[7px] whitespace-nowrap text-mut" data-od-id="ws-status" data-state={state} role="status" title={note || undefined}>
      <span className={cn("size-2 rounded-full", dot)} />
      {WS_LABEL[state]}
      {state === "live" && ping > 0 && <b className="num text-fg">{ping}ms</b>}
    </div>
  );
}

export function Topbar() {
  const balance = useStore((s) => s.balance);
  const positions = useStore((s) => s.positions);
  const marks = useStore((s) => s.marks);
  const hide = useStore((s) => s.hide);
  const toggleHide = useStore((s) => s.toggleHide);
  const m = acctMetrics(balance, positions, marks);
  return (
    <header className="col-start-2 flex min-w-0 items-center gap-[18px] border-b border-line bg-panel px-4" data-od-id="topbar">
      <AccountSwitcher />
      <WsStatus />
      <div className="ml-auto flex min-w-0 items-center gap-5 max-md:hidden" data-od-id="quick-metrics">
        <Metric label="Margin Balance">{mask(hide, fmt(m.mb))}</Metric>
        <Metric label="Available" hideSm>{mask(hide, fmt(m.av))}</Metric>
        <Metric label="Unrealized PnL" hideSm>
          <span className={m.up >= 0 ? "text-up" : "text-dn"}>{mask(hide, sg(m.up))}</span>
        </Metric>
        <Metric label="Margin Ratio">
          <span className={ratioCls(m.ratio)}>{m.ratio.toFixed(2)}%</span>
        </Metric>
        <Button variant="icon" size="icon" onClick={toggleHide} aria-label="Ẩn/hiện số dư" data-od-id="toggle-balance">
          {hide ? <EyeOff size={18} /> : <Eye size={18} />}
        </Button>
      </div>
    </header>
  );
}
