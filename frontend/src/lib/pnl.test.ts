import test from "node:test";
import assert from "node:assert/strict";
import { closeQty, tpslPreview } from "./pnl.ts";
import type { SymbolRules } from "./types.ts";

const rules = { step_size: "0.001", min_qty: "0.001", min_notional: "5", tick_size: "0.1", quantity_precision: 3 } as unknown as SymbolRules;

test("tpslPreview long/short pnl and roi", () => {
  const tp = tpslPreview("tp", true, 100, 110, 2, 10)!;
  assert.equal(tp.pnl, 20);
  assert.equal(tp.roi, 100);
  assert.equal(tp.wrongSide, false);
  const sl = tpslPreview("sl", false, 100, 105, 2, 10)!;
  assert.equal(sl.pnl, -10);
  assert.equal(sl.roi, -50);
  assert.equal(sl.wrongSide, false);
});

test("tpslPreview flags wrong side and invalid input", () => {
  assert.equal(tpslPreview("tp", true, 100, 90, 1, 5)!.wrongSide, true);
  assert.equal(tpslPreview("sl", true, 100, 110, 1, 5)!.wrongSide, true);
  assert.equal(tpslPreview("tp", false, 100, 90, 1, 5)!.wrongSide, false);
  assert.equal(tpslPreview("tp", true, 0, 90, 1, 5), null);
  assert.equal(tpslPreview("tp", true, 100, 0, 1, 5), null);
});

test("closeQty converts USDT to coin and floors to step", () => {
  const r = closeQty("USDT", 100, 30000, 0.01, rules);
  assert.equal(r.error, undefined);
  assert.equal(r.coin, 0.003);
  assert.ok(Math.abs(r.usdt - 90) < 1e-9);
});

test("closeQty caps at size, validates min qty / notional", () => {
  assert.match(closeQty("COIN", 0.02, 30000, 0.01, rules).error ?? "", /Vượt quá/);
  assert.equal(closeQty("COIN", 0.01, 30000, 0.01, rules).coin, 0.01);
  assert.match(closeQty("COIN", 0.0004, 30000, 0.01, rules).error ?? "", /stepSize/);
  assert.match(closeQty("COIN", 0.001, 100, 0.01, rules).error ?? "", /minNotional/);
  assert.match(closeQty("COIN", 0, 100, 1, rules).error ?? "", /lớn hơn 0/);
});

test("closeQty allows closing the whole position even when below minNotional", () => {
  const r = closeQty("COIN", 0.001, 100, 0.001, rules);
  assert.equal(r.error, undefined);
  assert.equal(r.coin, 0.001);
});
