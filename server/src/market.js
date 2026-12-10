// Fixed, allowlisted CoinGecko price request. The API key stays here; no wallet data goes upstream.
const IDS = { sol: "solana", zec: "zcash", usdc: "usd-coin" };

function upstream(env, path) {
  const key = env.COINGECKO_API_KEY;
  if (!key) throw new Error("COINGECKO_API_KEY is not configured.");
  const demo = env.COINGECKO_PLAN === "demo";
  const base = demo ? "https://api.coingecko.com/api/v3" : "https://pro-api.coingecko.com/api/v3";
  return new Request(base + path, { headers: { accept: "application/json",
    [demo ? "x-cg-demo-api-key" : "x-cg-pro-api-key"]: key } });
}

async function cached(ctx, env, cacheKey, path, ttl, shape) {
  const cache = caches.default, hit = await cache.match(cacheKey);
  if (hit) return hit;
  const response = await fetch(upstream(env, path));
  if (!response.ok) return json({ error: "market_unavailable" }, 503);
  const body = json({ source: "coingecko", ...shape(await response.json()), fetchedAt: Date.now(),
    attribution: "Price data by CoinGecko API" }, 200, { "cache-control": "public, max-age=" + ttl });
  ctx.waitUntil(cache.put(cacheKey, body.clone()));
  return body;
}

export function json(body, status = 200, headers = {}) {
  return new Response(JSON.stringify(body), { status,
    headers: { "content-type": "application/json", "x-content-type-options": "nosniff", ...headers } });
}

export function marketRoute(req, env, ctx, url) {
  const parts = url.pathname.split("/").filter(Boolean).slice(2), cacheKey = new Request(url.origin + url.pathname);
  if (req.method !== "GET") return json({ error: "method_not_allowed" }, 405);
  if (parts[0] === "prices" && parts.length === 1) {
    return cached(ctx, env, cacheKey, "/simple/price?ids=" + Object.values(IDS).join(",") +
      "&vs_currencies=usd&include_24hr_change=true&include_last_updated_at=true", 60, (data) => ({
      prices: Object.fromEntries(Object.entries(IDS).map(([k, id]) => [k, {
        usd: data[id]?.usd ?? null, change24h: data[id]?.usd_24h_change ?? null,
        at: (data[id]?.last_updated_at ?? 0) * 1000 }])) }));
  }
  return json({ error: "not_found" }, 404);
}
