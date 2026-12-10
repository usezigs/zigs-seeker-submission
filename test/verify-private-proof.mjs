import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { KEY_BASE_URL, KEY_DIGESTS } from "../../web/sol/prover/key-digests.js";
import { initSync, SprProver } from "../../web/sol/prover/runtime/single/zopro_spr.js";

const read = (file) => readFileSync(new URL(file, import.meta.url));
const catalog = JSON.parse(read("../solana-prover/keys.json"));
assert.equal(catalog.base, KEY_BASE_URL);
assert.deepEqual(Object.keys(catalog.records).map(Number), [1, 2, 3, 4, 5, 6, 8]);
for (const [inputs, value] of Object.entries(catalog.records)) {
  const name = `transfer_confidential_${inputs}_2`;
  assert.deepEqual(value, { name, ...KEY_DIGESTS[name + ".key"] });
}

const [key, proof] = process.argv.slice(2);
assert.ok(key && proof, "Pass the public 1x2 key and the synthetic proof as file arguments.");
const keyBytes = readFileSync(key);
assert.equal(keyBytes.length, catalog.records[1].size);
assert.equal(createHash("sha256").update(keyBytes).digest("hex"), catalog.records[1].sha256);
initSync({ module: read("../../web/sol/prover/runtime/single/zopro_spr_bg.wasm") });
const verifier = new SprProver(keyBytes);
try {
  const request = read("../../web/sol/prover/selftest-1x2.json").toString();
  const raw = readFileSync(proof, "utf8");
  assert.ok(verifier.verify(request, raw), "The web prover rejected the proof.");
  const altered = JSON.parse(raw);
  [altered.ar, altered.krs] = [altered.krs, altered.ar];
  assert.equal(verifier.verify(request, JSON.stringify(altered)), false, "The web prover accepted altered proof coordinates.");
} finally {
  verifier.free();
}
console.log("The Android catalog matches the web and the web engine verified the synthetic proof.");
