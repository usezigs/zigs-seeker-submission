// Official .skr Seeker ID resolution on Solana mainnet (reverse and forward).
import { address, createSolanaRpc } from "@solana/kit";
import { getPrimarySkrDomain, getSkrDomains, normalizeSkrName, resolveSkrDomain } from "@solana-mobile/skr-domain";
import { json } from "./market.js";

const BASE58 = /^[1-9A-HJ-NP-Za-km-z]{32,44}$/;

function rpc(env) {
  return createSolanaRpc(env.SOLANA_MAINNET_RPC_URL || "https://api.mainnet-beta.solana.com");
}

async function cachedLookup(ctx, cacheKey, fn) {
  const cache = caches.default, hit = await cache.match(cacheKey);
  if (hit) return hit;
  const result = await fn();
  if (result.status === 200 || result.status === 404) ctx.waitUntil(cache.put(cacheKey, result.clone()));
  return result;
}

export async function reverseSkr(req, env, ctx, url, walletAddress) {
  if (req.method !== "GET") return json({ error: "method_not_allowed" }, 405);
  if (!BASE58.test(walletAddress)) return json({ error: "bad_address" }, 400);
  const cacheKey = new Request(url.origin + url.pathname);
  return cachedLookup(ctx, cacheKey, async () => {
    try {
      const client = rpc(env), owner = address(walletAddress);
      const primary = await getPrimarySkrDomain(client, owner);
      const name = primary ?? (await getSkrDomains(client, owner))[0] ?? null;
      if (!name) return json({ domain: null }, 404, { "cache-control": "public, max-age=120" });
      return json({ domain: name }, 200, { "cache-control": "public, max-age=300" });
    } catch {
      return json({ error: "rpc_unavailable" }, 503);
    }
  });
}

export async function forwardSkr(req, env, ctx, url, rawName) {
  if (req.method !== "GET") return json({ error: "method_not_allowed" }, 405);
  let normalized;
  try {
    normalized = normalizeSkrName(decodeURIComponent(rawName));
  } catch {
    return json({ error: "bad_domain" }, 400);
  }
  const cacheKey = new Request(url.origin + "/api/seeker/resolve/" + encodeURIComponent(normalized));
  return cachedLookup(ctx, cacheKey, async () => {
    try {
      const resolved = await resolveSkrDomain(rpc(env), normalized);
      if (!resolved?.owner) return json({ address: null }, 404, { "cache-control": "public, max-age=120" });
      return json({ domain: normalized, address: resolved.owner }, 200, { "cache-control": "public, max-age=300" });
    } catch {
      return json({ error: "rpc_unavailable" }, 503);
    }
  });
}
