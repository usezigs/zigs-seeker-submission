import { DurableObject } from "cloudflare:workers";
import { claimWallet } from "./claims.js";

// One instance holds nonces and claims. Durable Object requests run one at a time,
// so consume-then-delete and insert-if-absent are atomic without extra locking.
export class SeekerStore extends DurableObject {
  async putNonce(nonce, payload, expiresAt) {
    await this.ctx.storage.put("nonce:" + nonce, { payload, expiresAt });
  }

  async consumeNonce(nonce, now) {
    const key = "nonce:" + nonce, entry = await this.ctx.storage.get(key);
    if (!entry) return null;
    await this.ctx.storage.delete(key);
    return entry.expiresAt > now ? entry.payload : null;
  }

  async claim(mints, wallet, now, limit) {
    return claimWallet(this.ctx.storage, mints, wallet, now, limit);
  }

  async status(wallet) {
    return await this.ctx.storage.get("wallet:" + wallet) ?? null;
  }
}
