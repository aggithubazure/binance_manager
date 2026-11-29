import test from "node:test";
import assert from "node:assert/strict";
import { DEFAULT_PAIRS, parseRecent, pushRecent, recentPairs, searchPairs } from "./symbols.ts";

const ALL = ["BTCUSDT", "ETHUSDT", "BNBUSDT", "SOLUSDT", "XRPUSDT", "DOGEUSDT", "1000SHIBUSDT", "ETCUSDT", "BTCDOMUSDT", "WBTCUSDT", "TRXUSDT"];

test("pushRecent moves to front without duplicates", () => {
  assert.deepEqual(pushRecent(["A", "B", "C"], "B"), ["B", "A", "C"]);
  assert.deepEqual(pushRecent(["A", "B"], "Z", 2), ["Z", "A"]);
});

test("parseRecent tolerates garbage", () => {
  assert.deepEqual(parseRecent(null), []);
  assert.deepEqual(parseRecent("{x"), []);
  assert.deepEqual(parseRecent('{"a":1}'), []);
  assert.deepEqual(parseRecent('["A",1,"B"]'), ["A", "B"]);
});

test("search: max 6, prefix first then contains", () => {
  const r = searchPairs(ALL, "btc");
  assert.deepEqual(r, ["BTCDOMUSDT", "BTCUSDT", "WBTCUSDT"]);
  assert.equal(searchPairs(ALL, "usdt").length, 6);
  assert.deepEqual(searchPairs(ALL, "zzz"), []);
});

test("empty query shows recents first, defaults after, only tradable", () => {
  assert.deepEqual(recentPairs(ALL, ["TRXUSDT", "GONEUSDT", "ETHUSDT"]), ["TRXUSDT", "ETHUSDT", "BTCUSDT", "BNBUSDT", "SOLUSDT", "XRPUSDT"]);
  assert.deepEqual(recentPairs(ALL, []), DEFAULT_PAIRS);
  assert.deepEqual(recentPairs(["AAAUSDT", "BTCUSDT"], []), ["BTCUSDT", "AAAUSDT"]);
});
