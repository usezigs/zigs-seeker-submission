const encoder = new TextEncoder();

export async function hmac(secret, label, value) {
  if (!secret || secret.length < 32) throw new Error("CLAIM_HMAC_KEY is not configured.");
  const key = await crypto.subtle.importKey("raw", encoder.encode(secret), { name: "HMAC", hash: "SHA-256" },
    false, ["sign"]);
  const mac = await crypto.subtle.sign("HMAC", key, encoder.encode(label + "\n" + value));
  return [...new Uint8Array(mac)].map((b) => b.toString(16).padStart(2, "0")).join("");
}
