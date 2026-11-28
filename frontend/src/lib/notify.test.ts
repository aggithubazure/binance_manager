import test from "node:test";
import assert from "node:assert/strict";
import { classifyFill, DEFAULT_NOTIFY, OrderNotifier } from "./notify.ts";

const NOW = 1_800_000_000_000;
const ctx = { account: "Main", dp: 4, base: "DOGE", now: NOW };

const ev = (o: Record<string, unknown>, exec = "TRADE", t = NOW) => ({
  type: "order_update",
  event_time: t,
  execution_type: exec,
  order: {
    order_id: 1,
    symbol: "DOGEUSDT",
    side: "BUY",
    order_type: "LIMIT",
    original_type: "LIMIT",
    status: "FILLED",
    quantity: 100,
    filled_qty: 100,
    avg_price: 0.1,
    last_filled_qty: 100,
    last_filled_price: 0.1,
    realized_pnl: 0,
    position_side: "BOTH",
    trade_id: 10,
    client_order_id: "web_abc",
    ...o,
  },
});

test("classifyFill: entry / tp / sl / close / liquidation / adl", () => {
  assert.equal(classifyFill({ side: "BUY", original_type: "LIMIT" }), "entry");
  assert.equal(classifyFill({ side: "SELL", original_type: "TAKE_PROFIT_MARKET", close_position: true }), "tp");
  assert.equal(classifyFill({ side: "SELL", original_type: "TAKE_PROFIT", reduce_only: true }), "tp");
  assert.equal(classifyFill({ side: "SELL", original_type: "STOP_MARKET", close_position: true }), "sl");
  assert.equal(classifyFill({ side: "SELL", original_type: "TRAILING_STOP_MARKET", reduce_only: true }), "sl");
  assert.equal(classifyFill({ side: "SELL", original_type: "LIMIT", reduce_only: true }), "close");
  assert.equal(classifyFill({ side: "SELL", original_type: "MARKET", realized_pnl: 3 }), "close");
  assert.equal(classifyFill({ side: "SELL", position_side: "LONG", original_type: "MARKET" }), "close");
  assert.equal(classifyFill({ side: "SELL", position_side: "SHORT", original_type: "MARKET" }), "entry");
  assert.equal(classifyFill({ side: "BUY", position_side: "LONG", original_type: "STOP_MARKET" }), "entry");
  assert.equal(classifyFill({ client_order_id: "autoclose-123", side: "SELL", original_type: "LIMIT" }), "liq");
  assert.equal(classifyFill({ client_order_id: "adl_autoclose", side: "SELL", original_type: "LIMIT" }), "adl");
});

test("entry fill produces a Vietnamese notice with USDT value and account", () => {
  const n = new OrderNotifier().describe(ev({}), "a1", ctx, DEFAULT_NOTIFY);
  assert.ok(n);
  assert.equal(n.kind, "entry");
  assert.equal(n.title, "Entry đã khớp");
  assert.match(n.body, /Main · DOGEUSDT Buy/);
  assert.match(n.body, /100 DOGE @ 0\.1000/);
  assert.match(n.body, /≈ 10\.00 USDT/);
});

test("TP / SL include realised PnL and tone", () => {
  const nt = new OrderNotifier();
  const tp = nt.describe(ev({ order_id: 2, side: "SELL", original_type: "TAKE_PROFIT_MARKET", close_position: true, realized_pnl: 12.5, trade_id: 20 }), "a1", ctx, DEFAULT_NOTIFY);
  assert.equal(tp?.kind, "tp");
  assert.equal(tp?.tone, "ok");
  assert.match(tp!.body, /PnL \+12\.50 USDT/);
  const sl = nt.describe(ev({ order_id: 3, side: "SELL", original_type: "STOP_MARKET", close_position: true, realized_pnl: -4, trade_id: 30 }), "a1", ctx, DEFAULT_NOTIFY);
  assert.equal(sl?.kind, "sl");
  assert.equal(sl?.tone, "er");
  assert.match(sl!.body, /PnL −4\.00 USDT/);
});

test("duplicate trade (same account/order/trade id) is announced once, also after replay", () => {
  const nt = new OrderNotifier();
  assert.ok(nt.describe(ev({}), "a1", ctx, DEFAULT_NOTIFY));
  assert.equal(nt.describe(ev({}), "a1", ctx, DEFAULT_NOTIFY), null);
  assert.ok(nt.describe(ev({}), "a2", ctx, DEFAULT_NOTIFY), "other account is independent");
});

test("partial fills then FILLED: PnL is accumulated, each trade announced once", () => {
  const nt = new OrderNotifier();
  const base = { order_id: 5, side: "SELL", original_type: "LIMIT", reduce_only: true, quantity: 100 };
  const p1 = nt.describe(ev({ ...base, status: "PARTIALLY_FILLED", filled_qty: 40, last_filled_qty: 40, last_filled_price: 0.2, realized_pnl: 1, trade_id: 51 }), "a1", ctx, DEFAULT_NOTIFY);
  assert.match(p1!.title, /một phần/);
  assert.match(p1!.body, /đã khớp 40\/100/);
  const p2 = nt.describe(ev({ ...base, status: "FILLED", filled_qty: 100, avg_price: 0.2, last_filled_qty: 60, last_filled_price: 0.2, realized_pnl: 2, trade_id: 52 }), "a1", ctx, DEFAULT_NOTIFY);
  assert.match(p2!.body, /100 DOGE/);
  assert.match(p2!.body, /PnL \+3\.00 USDT/);
});

test("stale events (replayed history) are not announced but are remembered", () => {
  const nt = new OrderNotifier();
  assert.equal(nt.describe(ev({}, "TRADE", NOW - 10 * 60_000), "a1", ctx, DEFAULT_NOTIFY), null);
  assert.equal(nt.describe(ev({}), "a1", ctx, DEFAULT_NOTIFY), null);
});

test("settings switch kinds off; cancel is off by default, reject on", () => {
  const nt = new OrderNotifier();
  assert.equal(nt.describe(ev({}), "a1", ctx, { ...DEFAULT_NOTIFY, entry: false }), null);
  assert.equal(nt.describe(ev({ order_id: 9, status: "CANCELED", filled_qty: 0, last_filled_qty: 0 }, "CANCELED"), "a1", ctx, DEFAULT_NOTIFY), null);
  const cancel = nt.describe(ev({ order_id: 10, status: "CANCELED", filled_qty: 0, last_filled_qty: 0 }, "CANCELED"), "a1", ctx, { ...DEFAULT_NOTIFY, cancel: true });
  assert.equal(cancel?.title, "Lệnh đã bị hủy");
  const rej = nt.describe(ev({ order_id: 11, status: "REJECTED", filled_qty: 0, last_filled_qty: 0 }, "NEW"), "a1", ctx, DEFAULT_NOTIFY);
  assert.equal(rej?.kind, "reject");
  assert.equal(rej?.tone, "er");
});

test("partial toggle suppresses only partial fills; NEW and expired MARKET are ignored", () => {
  const nt = new OrderNotifier();
  const part = ev({ status: "PARTIALLY_FILLED", filled_qty: 10, last_filled_qty: 10 });
  assert.equal(nt.describe(part, "a1", ctx, { ...DEFAULT_NOTIFY, partial: false }), null);
  assert.equal(nt.describe(ev({ order_id: 7, status: "NEW", filled_qty: 0, last_filled_qty: 0 }, "NEW"), "a1", ctx, DEFAULT_NOTIFY), null);
  assert.equal(nt.describe(ev({ order_id: 8, status: "EXPIRED", original_type: "MARKET", filled_qty: 0, last_filled_qty: 0 }, "EXPIRED"), "a1", ctx, { ...DEFAULT_NOTIFY, cancel: true }), null);
});

test("liquidation notice is critical", () => {
  const n = new OrderNotifier().describe(ev({ order_id: 12, client_order_id: "autoclose-9", side: "SELL", realized_pnl: -50, trade_id: 120 }, "CALCULATED"), "a1", ctx, DEFAULT_NOTIFY);
  assert.equal(n?.kind, "liq");
  assert.equal(n?.tone, "er");
  assert.equal(n?.title, "BỊ THANH LÝ");
});
