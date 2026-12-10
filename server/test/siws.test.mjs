import assert from "node:assert/strict";
import test from "node:test";
import { ed25519 } from "@noble/curves/ed25519";
import { getBase58Decoder } from "@solana/kit";
import { createSignInMessage } from "@solana/wallet-standard-util";
import { issuePayload, verifySiws } from "../src/siws.js";

const origin = "https://app.zigs.app";
const key = () => { const secret = ed25519.utils.randomPrivateKey();
  return { secret, address: getBase58Decoder().decode(ed25519.getPublicKey(secret)) }; };

function signed(issued, signer, signAs = signer) {
  const message = createSignInMessage({ ...issued, address: signer.address });
  return { address: signer.address, signedMessage: [...message],
    signature: [...ed25519.sign(message, signAs.secret)] };
}

test("issues a mainnet payload bound to the Zigs origin", () => {
  const payload = issuePayload(origin, 1_000);
  assert.equal(payload.domain, "app.zigs.app");
  assert.equal(payload.chainId, "solana:mainnet");
  assert.match(payload.nonce, /^[a-f0-9]{32}$/);
  assert.equal(Date.parse(payload.expirationTime) - Date.parse(payload.issuedAt), 300_000);
});

test("accepts a signature from the address holder", () => {
  const issued = issuePayload(origin), user = key();
  assert.equal(verifySiws(issued, signed(issued, user)), true);
});

test("rejects a signature made by another key for a victim address", () => {
  const issued = issuePayload(origin), victim = key(), attacker = key();
  assert.equal(verifySiws(issued, signed(issued, victim, attacker)), false);
});

test("rejects a message for a different nonce or domain", () => {
  const issued = issuePayload(origin), user = key();
  const other = signed({ ...issued, nonce: "0".repeat(32) }, user);
  assert.equal(verifySiws(issued, other), false);
  const phished = signed({ ...issued, domain: "evil.example" }, user);
  assert.equal(verifySiws(issued, phished), false);
});

test("rejects expired payloads and malformed input", () => {
  const issued = issuePayload(origin, Date.now() - 600_000), user = key();
  assert.equal(verifySiws(issued, signed(issued, user)), false);
  const fresh = issuePayload(origin), ok = signed(fresh, user);
  assert.equal(verifySiws(fresh, { ...ok, signature: ok.signature.slice(1) }), false);
  assert.equal(verifySiws(fresh, { ...ok, signedMessage: "x" }), false);
  assert.equal(verifySiws(fresh, { ...ok, address: "not-an-address" }), false);
});
