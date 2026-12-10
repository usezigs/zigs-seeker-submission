import assert from "node:assert/strict";
import test from "node:test";
import { claimWallet } from "../src/claims.js";

const memory = () => {
  const data = new Map();
  return {
    data,
    get: async (key) => structuredClone(data.get(key)),
    put: async (entries) => { for (const [k, v] of Object.entries(entries)) data.set(k, structuredClone(v)); },
  };
};

test("one Seeker covers several wallets permanently", async () => {
  const storage = memory();
  for (const w of ["w1", "w2", "w3"]) assert.ok(await claimWallet(storage, ["m1"], w, 1, 10));
  assert.deepEqual(storage.data.get("mint:m1").wallets, ["w1", "w2", "w3"]);
  assert.equal(storage.data.get("wallet:w2").expiresAt, undefined);
});

test("re-verifying a wallet does not use another slot", async () => {
  const storage = memory();
  await claimWallet(storage, ["m1"], "w1", 1, 2);
  assert.deepEqual(await claimWallet(storage, ["m1"], "w1", 5, 2), { claimedAt: 1 });
  assert.equal(storage.data.get("mint:m1").wallets.length, 1);
});

test("a full Seeker refuses more wallets, a second Seeker takes them", async () => {
  const storage = memory();
  await claimWallet(storage, ["m1"], "w1", 1, 1);
  assert.equal(await claimWallet(storage, ["m1"], "w2", 1, 1), null);
  assert.ok(await claimWallet(storage, ["m1", "m2"], "w2", 1, 1));
  assert.deepEqual(storage.data.get("mint:m2").wallets, ["w2"]);
});

test("a wallet can move to the Seeker that verified it last", async () => {
  const storage = memory();
  await claimWallet(storage, ["m1"], "w1", 1, 10);
  assert.ok(await claimWallet(storage, ["m2"], "w1", 2, 10));
  assert.equal(storage.data.get("wallet:w1").mint, "m2");
});
