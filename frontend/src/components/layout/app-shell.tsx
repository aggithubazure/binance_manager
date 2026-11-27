"use client";

import { useEffect, useState } from "react";
import { Moon, PanelLeftClose, PanelLeftOpen, Sun, Zap, LayoutDashboard, History, KeyRound, ChartCandlestick, LogOut } from "lucide-react";
import { useStore } from "@/store/useStore";
import { cn } from "@/lib/utils";
import type { View } from "@/lib/types";
import { Badge } from "@/components/ui/badge";
import { Toaster } from "@/components/ui/toaster";
import { Topbar } from "./topbar";
import { LoginPage } from "./login-page";
import { TerminalPage } from "@/components/terminal/terminal-page";
import { DashboardPage } from "@/components/pages/dashboard-page";
import { HistoryPage } from "@/components/pages/history-page";
import { AdminPage } from "@/components/admin/admin-page";

const NAV: { id: View; icon: typeof Zap; label: string }[] = [
  { id: "terminal", icon: ChartCandlestick, label: "Futures Terminal" },
  { id: "dashboard", icon: LayoutDashboard, label: "Dashboard & PnL" },
  { id: "history", icon: History, label: "History" },
  { id: "admin", icon: KeyRound, label: "Admin / API Keys" },
];

function NavBtn({ active, icon: Icon, label, onClick, collapsed, badge }: { active?: boolean; icon: typeof Zap; label: string; onClick: () => void; collapsed: boolean; badge?: number }) {
  return (
    <button
      onClick={onClick}
      title={collapsed ? label : undefined}
      aria-current={active ? "page" : undefined}
      className={cn(
        "flex h-10 w-full items-center gap-3 whitespace-nowrap rounded-lg px-3 text-left font-medium",
        active ? "bg-acc-bg text-fg" : "text-mut hover:bg-hover hover:text-fg",
      )}
    >
      <Icon size={18} className={active ? "text-acc-text" : undefined} />
      {!collapsed && <span>{label}</span>}
      {!collapsed && !!badge && <Badge tone="acc" className="ml-auto">{badge}</Badge>}
    </button>
  );
}

export function AppShell() {
  const [mounted, setMounted] = useState(false);
  const authed = useStore((s) => s.authed);
  const view = useStore((s) => s.view);
  const theme = useStore((s) => s.theme);
  const collapsed = useStore((s) => s.collapsed);
  const setView = useStore((s) => s.setView);
  const toggleTheme = useStore((s) => s.toggleTheme);
  const toggleCollapsed = useStore((s) => s.toggleCollapsed);
  const logout = useStore((s) => s.logout);
  const posCount = useStore((s) => s.positions.length);

  useEffect(() => {
    const st = useStore.getState();
    const v = localStorage.getItem("v") as View | null;
    if (v && NAV.some((n) => n.id === v)) st.setView(v);
    if (localStorage.getItem("th") === "light") st.toggleTheme();
    if (localStorage.getItem("col")) st.toggleCollapsed();
    setMounted(true);
    void st.init();
  }, []);

  useEffect(() => {
    if (!mounted) return;
    document.documentElement.dataset.theme = theme;
    localStorage.setItem("th", theme);
    localStorage.setItem("col", collapsed ? "1" : "");
    localStorage.setItem("v", view);
  }, [mounted, theme, collapsed, view]);

  useEffect(() => {
    if (!mounted || !authed) return;
    const id = setInterval(() => {
      if (document.visibilityState === "visible") void useStore.getState().refreshTicker();
    }, 4000);
    return () => clearInterval(id);
  }, [mounted, authed]);

  if (!mounted || authed === null) return <div className="h-screen bg-bg" aria-busy="true" />;
  if (!authed) return <LoginPage />;

  return (
    <>
      <div
        className="grid h-screen grid-rows-[52px_1fr] transition-[grid-template-columns] duration-200 max-md:!grid-cols-[60px_1fr]"
        style={{ gridTemplateColumns: `${collapsed ? 60 : 208}px 1fr` }}
      >
        <aside className="row-span-2 flex flex-col gap-0.5 overflow-hidden border-r border-line bg-panel p-2 pt-2.5">
          <div className="mb-3 flex h-[34px] items-center gap-2.5 whitespace-nowrap px-2 text-sm font-bold">
            <div className="grid size-6 flex-none place-items-center rounded-md bg-acc text-acc-fg">
              <Zap size={14} />
            </div>
            {!collapsed && (
              <span>
                Futures <span className="text-acc-text">USDⓈ-M</span>
              </span>
            )}
          </div>
          <nav className="flex flex-col gap-0.5" aria-label="Điều hướng chính">
            {NAV.map((n) => (
              <NavBtn key={n.id} active={view === n.id} icon={n.icon} label={n.label} collapsed={collapsed} onClick={() => setView(n.id)} badge={n.id === "terminal" ? posCount : undefined} />
            ))}
          </nav>
          <div className="mt-auto flex flex-col gap-0.5">
            <NavBtn icon={theme === "dark" ? Sun : Moon} label={theme === "dark" ? "Light mode" : "Dark mode"} collapsed={collapsed} onClick={toggleTheme} />
            <NavBtn icon={collapsed ? PanelLeftOpen : PanelLeftClose} label="Thu gọn" collapsed={collapsed} onClick={toggleCollapsed} />
            <NavBtn icon={LogOut} label="Đăng xuất" collapsed={collapsed} onClick={() => void logout()} />
          </div>
        </aside>
        <Topbar />
        <main className={cn("col-start-2 min-h-0 min-w-0", view === "terminal" ? "overflow-hidden max-[1180px]:overflow-auto" : "overflow-auto")}>
          {view === "terminal" && <TerminalPage />}
          {view === "dashboard" && <DashboardPage />}
          {view === "history" && <HistoryPage />}
          {view === "admin" && <AdminPage />}
        </main>
      </div>
      <Toaster />
    </>
  );
}
