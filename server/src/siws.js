// Sign-In With Solana, following Solana Mobile's seeker-genesis-token guidance:
// the server issues the whole payload, and the verifying key comes from the address.
import { verifySignIn } from "@solana/wallet-standard-util";
import { getBase58Encoder } from "@solana/kit";

export const SIWS_TTL_MS = 5 * 60_000;

export function issuePayload(origin, now = Date.now(), random = crypto.getRandomValues(new Uint8Array(16))) {
  const host = new URL(origin).host;
  return {
    domain: host,
    uri: origin,
    statement: "Verify this Seeker for Zigs. This proves you control the wallet and moves no funds.",
    version: "1",
    chainId: "solana:mainnet",
    nonce: [...random].map((b) => b.toString(16).padStart(2, "0")).join(""),
    issuedAt: new Date(now).toISOString(),
    expirationTime: new Date(now + SIWS_TTL_MS).toISOString(),
  };
}

function bytes(value, length) {
  if (!Array.isArray(value) || value.length > 4096) return null;
  if (length !== undefined && value.length !== length) return null;
  if (!value.every((b) => Number.isInteger(b) && b >= 0 && b <= 255)) return null;
  return new Uint8Array(value);
}

export function verifySiws(issued, { address, signature, signedMessage }, now = Date.now()) {
  if (typeof address !== "string" || !/^[1-9A-HJ-NP-Za-km-z]{32,44}$/.test(address)) return false;
  const sig = bytes(signature, 64), message = bytes(signedMessage);
  if (!sig || !message) return false;
  if (Date.parse(issued.expirationTime) <= now) return false;
  let publicKey;
  try { publicKey = new Uint8Array(getBase58Encoder().encode(address)); } catch { return false; }
  if (publicKey.length !== 32) return false;
  return verifySignIn({ ...issued, address },
    { account: { address, chains: [], features: [], publicKey }, signature: sig, signedMessage: message });
}
