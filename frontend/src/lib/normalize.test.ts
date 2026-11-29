import test from "node:test";
import assert from "node:assert/strict";
import { fromRestOrder, fromWsOrder } from "./normalize.ts";

test("REST algo order is flagged and keeps the algoId as id", () => {
  const o = fromRestOrder({ orderId: 77, algoId: 77, isAlgo: true, symbol: "BTCUSDT", side: "SELL", type: "STOP_MARKET", stopPrice: "60000", closePosition: true });
  assert.equal(o.isAlgo, true);
  assert.equal(o.id, 77);
  assert.equal(o.stop, 60000);
  assert.equal(o.closePosition, true);
});

test("WS algo order is flagged, regular order is not", () => {
  const algo = fromWsOrder({ order_id: 9, is_algo: true, algo_id: 9, symbol: "ETHUSDT", side: "BUY", order_type: "TAKE_PROFIT_MARKET", stop_price: 1500 });
  assert.equal(algo.isAlgo, true);
  assert.equal(algo.type, "TAKE_PROFIT_MARKET");
  const plain = fromWsOrder({ order_id: 9, symbol: "ETHUSDT", side: "BUY", order_type: "LIMIT", price: 1400 });
  assert.equal(plain.isAlgo, undefined);
});
