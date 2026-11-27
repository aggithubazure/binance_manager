import type { Metadata } from "next";
import { Inter } from "next/font/google";
import "./globals.css";

const inter = Inter({ subsets: ["latin", "vietnamese"], variable: "--font-inter" });

export const metadata: Metadata = {
  title: "Futures Terminal — USDⓈ-M",
  description: "Binance Futures (USDⓈ-M) trading terminal & account manager",
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="vi" data-theme="dark" suppressHydrationWarning className={inter.variable}>
      <body>{children}</body>
    </html>
  );
}
