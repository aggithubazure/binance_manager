# Binance Futures Terminal (USDⓈ-M)

Next.js 15 (App Router) · React 19 · Tailwind CSS v4 · shadcn/ui-style primitives (Radix) · Zustand + Immer.

## Chạy

```bash
npm install
npm run dev     # http://localhost:3000
npm run lint    # tsc --noEmit
npm run build && npm start
```

## Cấu trúc

- `src/app` – layout, `globals.css` (design tokens dark/light, Binance colors)
- `src/store/useStore.ts` – state + toàn bộ hành động (đặt lệnh, TP/SL, đóng vị thế, API keys…)
- `src/lib` – types, dữ liệu mock, tính PnL/ROI/Liq
- `src/components/ui` – Button, Dialog, Popover, Switch, Field, Toaster…
- `src/components/terminal` – Chart, Order Entry, Positions/Orders
- `src/components/pages`, `src/components/admin` – Dashboard, History, API Keys

## Lưu ý

Dữ liệu là **mock**, giá chạy giả lập mỗi giây, lệnh chờ không tự khớp, không gọi Binance API thật.
Nếu dự án nằm trong Dropbox, `next build` có thể báo `EBUSY` trên `.next`; hãy tạm dừng đồng bộ hoặc đặt thư mục ra ngoài Dropbox.
