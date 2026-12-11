// Recompute the public fixture digest, then verify the signature with Node's Ed25519 implementation.
import assert from "node:assert/strict";
import { createHash, createPublicKey, verify } from "node:crypto";
import { readFileSync } from "node:fs";

const read = path => JSON.parse(readFileSync(new URL(path, import.meta.url), "utf8"));
const v = read("../app/src/androidTest/assets/seeker-private-approval.json");
const sample = read("../docs/evidence/private-approval.json");
const hex = data => Buffer.from(data, "hex");
const digest = body => createHash("sha256").update("Zigs_SolApproval_v1")
  .update(hex(v.evidence.genesis)).update(hex(v.evidence.proposal.owner))
  .update(hex(v.account)).update(body).digest();
const body = hex(v.body);
const original = digest(body);
assert.equal(original.toString("hex"), sample.digest);
const key = createPublicKey({ format: "der", type: "spki",
  key: Buffer.concat([hex("302a300506032b6570032100"), hex(v.group)]) });
const signature = hex(sample.signature);
assert(verify(null, original, key, signature));
const changed = Buffer.from(body);
changed[0] ^= 1;
assert.equal(verify(null, digest(changed), key, signature), false);
console.log("Verified the Android group's signature over the synthetic private proposal. A changed body fails.");
console.log("This sample proves signature validity. Run the Android tests to exercise the two-approval rule.");
