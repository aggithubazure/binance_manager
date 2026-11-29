import test from "node:test";
import assert from "node:assert/strict";
import { buildOverlayLines, candleIndexAt, mergeLive } from "./chart.ts";
import type { Candle, Order, Position } from "./types.ts";

const candle = (t: number, o = 100): Candle => ({ t, o, h: o + 1, l: o - 1, c: o, v: 1 });

test("mergeLive updates the forming candle and extends high/low", () => {
  const out = mergeLive([candle(0), candle(60_000)], 103, 90_000, 60_000);
  assert.equal(out.length, 2);
  assert.equal(out[1].c, 103);
  assert.equal(out[1].h, 103);
  assert.equal(out[0].c, 100);
});

test("mergeLive opens a new candle once the interval has elapsed", () => {
  const out = mergeLive([candle(0)], 105, 125_000, 60_000);
  assert.equal(out.length, 2);
  assert.deepEqual([out[1].t, out[1].o, out[1].c], [120_000, 105, 105]);
});

test("mergeLive ignores an empty feed or a missing price", () => {
  assert.deepEqual(mergeLive([], 5, 0, 60_000), []);
  const c = [candle(0)];
  assert.equal(mergeLive(c, 0, 0, 60_000), c);
});

const order = (p: Partial<Order>): Order => ({
  id: 1, t: 0, ut: 0, sym: "BTCUSDT", type: "LIMIT", side: "buy", price: 0, stop: 0, amt: 1, filled: 0, reduce: false,
  closePosition: false, positionSide: "BOTH", workingType: "MARK_PRICE", tif: "GTC", callback: 0, activation: 0, status: "NEW", ...p,
});

test("overlay lines cover limit, algo TP/SL, trailing and skip other symbols", () => {
  const lines = buildOverlayLines(
    "BTCUSDT",
    "a1",
    [
      order({ id: 1, price: 60000 }),
      order({ id: 2, type: "TAKE_PROFIT_MARKET", side: "sell", stop: 70000, closePosition: true, isAlgo: true }),
      order({ id: 3, type: "STOP_MARKET", side: "sell", stop: 55000, closePosition: true, isAlgo: true }),
      order({ id: 4, type: "TRAILING_STOP_MARKET", side: "sell", activation: 66000, callback: 1 }),
      order({ id: 5, sym: "ETHUSDT", price: 3000 }),
    ],
    undefined,
    {},
  );
  assert.deepEqual(lines.map((l) => [l.kind, l.price]), [["buy", 60000], ["tp", 70000], ["sl", 55000], ["trail", 66000]]);
  assert.equal(lines[1].key, "a2");
});

test("position TP/SL not already present as orders and pending TP/SL are added", () => {
  const pos = { sym: "BTCUSDT", tp: { orderId: 9, type: "TAKE_PROFIT_MARKET", price: 71000, workingType: "MARK_PRICE" }, sl: null } as unknown as Position;
  const lines = buildOverlayLines("BTCUSDT", "a1", [], pos, {
    k1: { acct: "a1", orderId: 5, sym: "BTCUSDT", side: "buy", positionSide: "BOTH", tp: 72000, sl: 50000, workingType: "MARK_PRICE", at: 0 },
    k2: { acct: "other", orderId: 6, sym: "BTCUSDT", side: "buy", positionSide: "BOTH", tp: 1, sl: 1, workingType: "MARK_PRICE", at: 0 },
  });
  assert.deepEqual(lines.map((l) => [l.kind, l.price]), [["tp", 71000], ["pending", 72000], ["pending", 50000]]);
  const dup = buildOverlayLines("BTCUSDT", "a1", [order({ id: 9, type: "TAKE_PROFIT_MARKET", stop: 71000, closePosition: true })], pos, {});
  assert.equal(dup.length, 1);
});

test("candleIndexAt maps pixels to candles", () => {
  assert.equal(candleIndexAt(0, 100, 10), 0);
  assert.equal(candleIndexAt(55, 100, 10), 5);
  assert.equal(candleIndexAt(100, 100, 10), 9);
  assert.equal(candleIndexAt(120, 100, 10), -1);
  assert.equal(candleIndexAt(5, 100, 0), -1);
});
