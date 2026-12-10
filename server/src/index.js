// Zigs Seeker Edition API. Public source, deployed separately from the Zigs relay.
import { hmac } from "./crypto.js";
import { forwardSkr, reverseSkr } from "./domains.js";
import { json, marketRoute } from "./market.js";
import { seekerMints } from "./sgt.js";
import { issuePayload, SIWS_TTL_MS, verifySiws } from "./siws.js";

export { SeekerStore } from "./store.js";

const WALLET = /^[A-Za-z0-9_-]{16,128}$/;

const store = (env) => env.SEEKER_STORE.get(env.SEEKER_STORE.idFromName("seeker-v1"));
const walletsPerSeeker = (env) => Math.max(1, Math.min(100, Number(env.SEEKER_WALLETS_PER_DEVICE) || 10));

async function body(req) {
  if (req.method !== "POST") throw Object.assign(new Error("method_not_allowed"), { status: 405 });
  const text = await req.text();
  if (text.length > 16_384) throw Object.assign(new Error("too_large"), { status: 413 });
  try { return text ? JSON.parse(text) : {}; } catch { throw Object.assign(new Error("bad_json"), { status: 400 }); }
}

async function nonce(req, env) {
  await body(req);
  const payload = issuePayload(env.SIWS_ORIGIN);
  await store(env).putNonce(payload.nonce, payload, Date.now() + SIWS_TTL_MS);
  return json({ payload });
}

async function verify(req, env) {
  const input = await body(req);
  if (typeof input.nonce !== "string" || !/^[a-f0-9]{32}$/.test(input.nonce)) return json({ error: "bad_nonce" }, 400);
  const ids = input.walletIds;
  if (!Array.isArray(ids) || ids.length < 1 || ids.length > walletsPerSeeker(env) ||
    !ids.every((id) => typeof id === "string" && WALLET.test(id)) || new Set(ids).size !== ids.length) {
    return json({ error: "bad_wallet" }, 400);
  }
  const issued = await store(env).consumeNonce(input.nonce, Date.now());
  if (!issued) return json({ error: "nonce_expired" }, 409);
  if (!verifySiws(issued, input)) return json({ error: "bad_signature" }, 401);
  let mints;
  try { mints = await seekerMints(env, input.address); } catch { return json({ error: "rpc_unavailable" }, 503); }
  if (mints.length === 0) return json({ error: "no_seeker_token", verified: false }, 403);
  const wallets = await Promise.all(ids.map((id) => hmac(env.CLAIM_HMAC_KEY, "wallet", id)));
  const hashed = await Promise.all(mints.map((m) => hmac(env.CLAIM_HMAC_KEY, "mint", m)));
  const now = Date.now(), limit = walletsPerSeeker(env), granted = [];
  for (const [i, wallet] of wallets.entries()) {
    if (await store(env).claim(hashed, wallet, now, limit)) granted.push(ids[i]);
  }
  if (granted.length === 0) return json({ error: "seeker_wallet_limit", verified: true, limit }, 409);
  return json({ verified: true, granted, limit, pro: { status: "active", source: "seeker" }, serverTime: now });
}

async function status(req, env, url) {
  if (req.method !== "GET") return json({ error: "method_not_allowed" }, 405);
  const id = url.searchParams.get("walletId") ?? "";
  if (!WALLET.test(id)) return json({ error: "bad_wallet" }, 400);
  const record = await store(env).status(await hmac(env.CLAIM_HMAC_KEY, "wallet", id)), now = Date.now();
  const pro = record ? { status: "active", source: "seeker", since: record.claimedAt } : null;
  return json({ pro, serverTime: now }, 200, { "cache-control": "no-store" });
}

async function limited(req, env) {
  if (!env.API_PER_IP) return false;
  const { success } = await env.API_PER_IP.limit({ key: req.headers.get("cf-connecting-ip") ?? "unknown" });
  return !success;
}

export default {
  async fetch(req, env, ctx) {
    const url = new URL(req.url);
    try {
      if (url.pathname === "/health") return json({ ok: true });
      if (await limited(req, env)) return json({ error: "rate_limited" }, 429);
      if (url.pathname === "/api/seeker/nonce") return await nonce(req, env);
      if (url.pathname === "/api/seeker/verify") return await verify(req, env);
      if (url.pathname === "/api/seeker/pro") return await status(req, env, url);
      if (url.pathname.startsWith("/api/seeker/domain/")) return await reverseSkr(req, env, ctx, url, url.pathname.slice(19));
      if (url.pathname.startsWith("/api/seeker/resolve/")) return await forwardSkr(req, env, ctx, url, url.pathname.slice(20));
      if (url.pathname.startsWith("/api/market/")) return await marketRoute(req, env, ctx, url);
      return json({ error: "not_found" }, 404);
    } catch (error) {
      return json({ error: error.status ? error.message : "server_error" }, error.status ?? 500);
    }
  },
};
