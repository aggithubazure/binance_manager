export const PAIR_LIMIT = 6;
export const DEFAULT_PAIRS = ["BTCUSDT", "ETHUSDT", "BNBUSDT", "SOLUSDT", "XRPUSDT", "DOGEUSDT"];

export function pushRecent(recent: string[], sym: string, limit = 20): string[] {
  return [sym, ...recent.filter((s) => s !== sym)].slice(0, limit);
}

export function parseRecent(raw: string | null): string[] {
  try {
    const v: unknown = raw ? JSON.parse(raw) : [];
    return Array.isArray(v) ? v.filter((x): x is string => typeof x === "string") : [];
  } catch {
    return [];
  }
}

/** Search: prefix matches first, then substring matches; alphabetical inside each group. */
export function searchPairs(all: string[], query: string, limit = PAIR_LIMIT): string[] {
  const q = query.trim().toUpperCase();
  const sorted = [...all].sort((a, b) => a.localeCompare(b));
  if (!q) return sorted.slice(0, limit);
  const starts = sorted.filter((s) => s.startsWith(q));
  const has = sorted.filter((s) => !s.startsWith(q) && s.includes(q));
  return [...starts, ...has].slice(0, limit);
}

/** Empty query: recently used pairs, topped up with defaults (only symbols that are tradable). */
export function recentPairs(tradable: string[], recent: string[], limit = PAIR_LIMIT): string[] {
  const ok = new Set(tradable);
  const out: string[] = [];
  for (const s of [...recent, ...DEFAULT_PAIRS]) {
    if (ok.has(s) && !out.includes(s)) out.push(s);
    if (out.length >= limit) break;
  }
  if (out.length < limit) for (const s of searchPairs(tradable, "", limit)) if (!out.includes(s) && out.length < limit) out.push(s);
  return out;
}
