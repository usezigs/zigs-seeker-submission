// Smoke test against a running server: node scripts/smoke.mjs http://127.0.0.1:8787
// Signs in with a fresh throwaway key, which holds no Seeker Genesis Token.
import { ed25519 } from "@noble/curves/ed25519";
import { getBase58Decoder } from "@solana/kit";
import { createSignInMessage } from "@solana/wallet-standard-util";

const base = process.argv[2] ?? "http://127.0.0.1:8787";
const post = (path, body) => fetch(base + path, { method: "POST", headers: { "content-type": "application/json" },
  body: JSON.stringify(body) }).then(async (r) => [r.status, await r.json()]);

const secret = ed25519.utils.randomPrivateKey();
const address = getBase58Decoder().decode(ed25519.getPublicKey(secret));
const [, { payload }] = await post("/api/seeker/nonce", {});
const message = createSignInMessage({ ...payload, address });
const proof = { address, nonce: payload.nonce, walletIds: ["smoke-test-wallet-0001"],
  signature: [...ed25519.sign(message, secret)], signedMessage: [...message] };
console.log("verify", ...(await post("/api/seeker/verify", proof)));
console.log("replay", ...(await post("/api/seeker/verify", proof)));
const status = await fetch(base + "/api/seeker/pro?walletId=smoke-test-wallet-0001");
console.log("status", status.status, await status.json());
