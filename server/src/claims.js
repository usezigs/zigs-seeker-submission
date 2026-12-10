// Records a wallet against the first device that still has room. Pro from a Seeker does
// not expire. Each device covers up to `limit` wallets; re-verifying a wallet is free.
// `storage` is Durable Object storage (or any object with async get/put).
export async function claimWallet(storage, mints, wallet, now, limit) {
  const held = await storage.get("wallet:" + wallet);
  if (held && mints.includes(held.mint)) return { claimedAt: held.claimedAt };
  for (const mint of mints) {
    const key = "mint:" + mint, device = await storage.get(key) ?? { wallets: [], claimedAt: now };
    if (device.wallets.length >= limit) continue;
    device.wallets.push(wallet);
    await storage.put({ [key]: device, ["wallet:" + wallet]: { mint, claimedAt: now } });
    return { claimedAt: now };
  }
  return null;
}
