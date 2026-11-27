"use client";

import { useState } from "react";
import { Check, ChevronDown, Eye, EyeOff, Plus } from "lucide-react";
import { useActiveKey, useAcc, useStore } from "@/store/useStore";
import { acctMetrics, ratioCls } from "@/lib/calc";
import { cn, fmt, sg } from "@/lib/utils";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";

export const mask = (hide: boolean, v: string) => (hide ? "••••••" : v);

function AccountSwitcher() {
  const [open, setOpen] = useState(false);
  const { keys, acct, data, hide, switchAcct, setView } = useStore();
  const k = useActiveKey();
  const active = keys.filter((x) => x.active);
  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <button
          data-od-id="account-switcher"
          className="flex h-[34px] max-w-[230px] items-center gap-2 rounded-lg border border-line bg-panel2 px-2.5 hover:border-mut"
        >
          <span className={cn("size-2 rounded-full", k ? "bg-up shadow-[0_0_0_3px_var(--up-bg)]" : "bg-mut")} />
          <span className="truncate font-semibold">{k ? k.label : "Chưa có tài khoản"}</span>
          {k && <Badge tone={k.env === "Mainnet" ? "default" : "warn"}>{k.env === "Mainnet" ? "Mainnet" : "Testnet"}</Badge>}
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
              <span className={cn("size-2 rounded-full", x.fut ? "bg-up" : "bg-warn")} />
              <div className="min-w-0 flex-1">
                <b>{x.label}</b>
                <span className="sub">
                  {x.env} · {mask(hide, fmt(data[x.id].wallet))} USDT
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

export function Topbar() {
  const { prices, lev, hide, ping, rc, toggleHide } = useStore();
  const m = acctMetrics(useAcc(), prices, lev);
  return (
    <header className="col-start-2 flex min-w-0 items-center gap-[18px] border-b border-line bg-panel px-4" data-od-id="topbar">
      <AccountSwitcher />
      <div className="flex items-center gap-[7px] whitespace-nowrap text-mut" data-od-id="ws-status" role="status">
        {rc ? (
          <>
            <span className="size-2 rounded-full bg-warn shadow-[0_0_0_3px_var(--warn-bg)] [animation:pulse-dot_1s_infinite]" />
            Reconnecting…
          </>
        ) : (
          <>
            <span className="size-2 rounded-full bg-up shadow-[0_0_0_3px_var(--up-bg)]" />
            Realtime <b className="num text-fg">{ping}ms</b>
          </>
        )}
      </div>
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
