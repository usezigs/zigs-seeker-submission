// Recompute the public fixture digest, then verify the signature with Node's Ed25519 implementation.
import assert from "node:assert/strict";
import { createHash, createPublicKey, verify } from "node:crypto";
import { readFileSync } from "node:fs";

const read = path => JSON.parse(readFileSync(new URL(path, import.meta.url), "utf8"));
const v = read("../app/src/androidTest/assets/seeker-private-approval.json");
const hex = data => Buffer.from(data, "hex");
const digest = body => createHash("sha256").update("Zigs_SolApproval_v1")
  .update(hex(v.evidence.genesis)).update(hex(v.evidence.proposal.owner))
  .update(hex(v.account)).update(body).digest();
const body = hex(v.body);
const original = digest(body);
const key = createPublicKey({ format: "der", type: "spki",
  key: Buffer.concat([hex("302a300506032b6570032100"), hex(v.group)]) });
const changed = Buffer.from(body);
changed[0] ^= 1;
const samples = [
  ["two emulators", read("../docs/evidence/private-approval.json")],
  ["Saga and emulator", read("../docs/evidence/private-approval-saga.json")],
];
assert.notEqual(samples[0][1].signature, samples[1][1].signature);
for (const [label, sample] of samples) {
  assert.equal(original.toString("hex"), sample.digest);
  const signature = hex(sample.signature);
  assert(verify(null, original, key, signature));
  assert.equal(verify(null, digest(changed), key, signature), false);
  console.log(`Verified ${label}. The original proposal verifies and a changed body fails.`);
}
console.log("These samples prove signature validity. Run the Android tests to exercise the two-approval rule.");
