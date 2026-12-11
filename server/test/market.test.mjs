import test from "node:test";
import assert from "node:assert/strict";
import { marketRoute } from "../src/market.js";

test("the CoinGecko request contains only fixed public assets and returns source timestamps", async t => {
  const request = new Request("https://example.invalid/api/market/prices?unrelated=ignore");
  const pending = [];
  const saved = new Map();
  const original = Object.getOwnPropertyDescriptor(globalThis, "caches");
  Object.defineProperty(globalThis, "caches", { configurable: true, value: { default: {
    match: key => saved.get(key.url)?.clone(),
    put: async (key, response) => saved.set(key.url, response),
  } } });
  t.after(() => original ? Object.defineProperty(globalThis, "caches", original) : delete globalThis.caches);
  const upstream = t.mock.method(globalThis, "fetch", async req => {
    const url = new URL(req.url);
    assert.equal(url.hostname, "api.coingecko.com");
    assert.equal(url.pathname, "/api/v3/simple/price");
    assert.deepEqual(url.searchParams.get("ids").split(","), ["solana", "zcash", "usd-coin"]);
    assert.equal(url.searchParams.has("unrelated"), false);
    return Response.json({ solana: { usd: 150, last_updated_at: 1700000000 } });
  });
  const call = () => marketRoute(request, { COINGECKO_PLAN: "demo", COINGECKO_API_KEY: "example" },
    { waitUntil: p => pending.push(p) }, new URL(request.url));
  const result = await (await call()).json();
  assert.equal(result.source, "coingecko");
  assert.equal(result.prices.sol.usd, 150);
  assert.equal(result.prices.sol.at, 1700000000000);
  assert.equal(result.prices.zec.usd, null);
  assert.match(result.attribution, /CoinGecko/);
  await Promise.all(pending);
  assert.equal((await call()).status, 200);
  assert.equal(upstream.mock.callCount(), 1);
});
