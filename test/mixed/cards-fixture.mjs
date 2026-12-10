import assert from "node:assert/strict";
import { createServer } from "node:http";
import { createCardsWorkerHandler } from "../../../cf-cards/src/index.js";
import { decodeMessage, deriveAssociatedTokenAddress } from "../../../cf-cards/src/solana-v0-message.js";
import { LASO_SOLANA_NETWORK, LASO_SOLANA_USDC } from "../../../cf/src/laso-card-quotes.js";
import { base58, keyOfBase58 } from "../../../web/sol/docs.js";
import { GENESIS } from "../../../web/sol/plain/guard.js";
import { CARD_SOLANA_CHAIN } from "../../../web/card-laso-signin.js";
import { connectLasoIssuer, linkCardAccount, signInOwnerSession } from "../../../web/card-live-wallet.js";
import { createCardPilotClient } from "../../../web/card-pilot-client.js";

const origin = "http://127.0.0.1:18814";
const passphrase = "Synthetic Cards café 2026";
const kind = "zigs-cards-backup-v1";
const authUri = "https://laso.finance/auth";
const scopes = new Map();
const random = size => crypto.getRandomValues(new Uint8Array(size));
const b64 = value => Buffer.from(value).toString("base64");
const bytes = value => new TextEncoder().encode(value);
const toAddress = value => base58(Buffer.from(value).toString("hex"));
const webKey = await crypto.subtle.generateKey("Ed25519", true, ["sign", "verify"]);
const webPayer = toAddress(await crypto.subtle.exportKey("raw", webKey.publicKey));
const tokenProgram = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA";
const payee = toAddress(random(32)), sponsor = toAddress(random(32)), blockhash = toAddress(random(32));
const sponsorSig = random(64), txId = toAddress(sponsorSig);
const ownerByTokenAccount = new Map();
let available = "10000000";
let settledWire;
let dispatches = 0;
const syntheticCard = "card_synthetic_android_checkout";

function storageFor(scope) {
  if (scopes.has(scope)) return scopes.get(scope);
  let state = new Map();
  let pending = Promise.resolve();
  const store = { transaction(operation) {
    const turn = pending.then(async () => {
      const next = new Map(state);
      const result = await operation({
        get: key => Promise.resolve(structuredClone(next.get(key))),
        put: (key, value) => next.set(key, structuredClone(value)),
        delete: key => next.delete(key),
      });
      state = next;
      return result;
    });
    pending = turn.catch(() => {});
    return turn;
  } };
  scopes.set(scope, store);
  return store;
}

async function backupKey(salt, iterations) {
  const key = await crypto.subtle.importKey("raw", bytes(passphrase), "PBKDF2", false, ["deriveKey"]);
  return crypto.subtle.deriveKey({ name: "PBKDF2", salt, iterations, hash: "SHA-256" }, key,
    { name: "AES-GCM", length: 256 }, false, ["encrypt", "decrypt"]);
}

async function webBackup() {
  await connectWebAccount();
  const salt = random(16), iv = random(12), iterations = 600_000;
  const pkcs8 = b64(await crypto.subtle.exportKey("pkcs8", webKey.privateKey));
  const payload = bytes(JSON.stringify({ kind, payer: webPayer, pkcs8 }));
  const box = await crypto.subtle.encrypt({ name: "AES-GCM", iv }, await backupKey(salt, iterations), payload);
  return { kind, payer: webPayer, salt: b64(salt), iv: b64(iv), iterations, box: b64(box) };
}

async function checkAndroidBackup(backup) {
  assert.equal(backup.kind, kind);
  assert.equal(backup.iterations, 600_000);
  const salt = Buffer.from(backup.salt, "base64"), iv = Buffer.from(backup.iv, "base64");
  const key = await backupKey(salt, backup.iterations);
  const payload = await crypto.subtle.decrypt({ name: "AES-GCM", iv }, key, Buffer.from(backup.box, "base64"));
  const data = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(payload));
  assert.equal(data.payer, backup.payer);
  assert.equal(data.kind, kind);
  const pkcs8 = Buffer.from(data.pkcs8, "base64");
  const raw = Buffer.from(keyOfBase58(data.payer), "hex");
  const privateKey = await crypto.subtle.importKey("pkcs8", pkcs8, "Ed25519", false, ["sign"]);
  const publicKey = await crypto.subtle.importKey("raw", raw, "Ed25519", false, ["verify"]);
  const message = bytes("Zigs live card backup key check v1");
  const sig = await crypto.subtle.sign("Ed25519", privateKey, message);
  assert.equal(await crypto.subtle.verify("Ed25519", publicKey, sig, message), true);
  return { payer: data.payer };
}

async function issuerFetch(url, options) {
  const uri = new URL(url);
  assert.equal(uri.origin, new URL(authUri).origin);
  const headers = new Headers(options.headers);
  if (uri.pathname === "/get-pricing") return syntheticPricing();
  if (uri.pathname === "/get-card") return syntheticPayment(uri, headers.get("payment-signature"));
  if (uri.pathname === "/get-card-data") return syntheticCardData(headers);
  assert.equal(uri.href, authUri);
  const proof = headers.get("sign-in-with-x");
  if (proof) {
    const { address } = JSON.parse(Buffer.from(proof, "base64").toString("utf8"));
    ownerByTokenAccount.set(await deriveAssociatedTokenAddress({
      owner: address, mint: LASO_SOLANA_USDC, tokenProgram,
    }), address);
    return Response.json({ user_id: address.toLowerCase(), auth: {
      id_token: "synthetic.id.token", refresh_token: "synthetic-refresh-token", expires_in: "3600",
    } });
  }
  const now = Date.now();
  const info = { domain: "laso.finance", uri: authUri, version: "1", statement: "Sign in to Laso Finance",
    nonce: Buffer.from(random(12)).toString("hex"), resources: [authUri],
    issuedAt: new Date(now).toISOString(), expirationTime: new Date(now + 300_000).toISOString() };
  const envelope = { x402Version: 2, accepts: [], extensions: { "sign-in-with-x": {
    info, supportedChains: [{ chainId: CARD_SOLANA_CHAIN, type: "ed25519" }], schema: { title: "Laso" },
  } } };
  return Response.json({}, { status: 402, headers: { "payment-required": b64(bytes(JSON.stringify(envelope))) } });
}

function syntheticPricing() {
  return Response.json({ products: [{
    product: "usa_prepaid_card", route: "/get-card", amount_currencies: ["USD"],
    min_amount: 5, max_amount: 1000, fee_rate: 0, min_fee: 0,
  }] });
}

function syntheticPayment(url, proof) {
  if (!proof) {
    const terms = { x402Version: 2, resource: { url: url.href }, accepts: [{
      scheme: "exact", network: LASO_SOLANA_NETWORK, asset: LASO_SOLANA_USDC, amount: "50000000",
      payTo: payee, maxTimeoutSeconds: 60, extra: { feePayer: sponsor, recentBlockhash: blockhash },
    }] };
    return Response.json({}, { status: 402, headers: { "payment-required": b64(bytes(JSON.stringify(terms))) } });
  }
  const body = JSON.parse(Buffer.from(proof, "base64").toString("utf8"));
  const transaction = Buffer.from(body.payload.transaction, "base64");
  const message = decodeMessage(new Uint8Array(transaction.subarray(129)));
  assert.equal(message.staticAccounts[0], sponsor);
  assert.equal(body.accepted.amount, "50000000");
  assert.equal(body.accepted.payTo, payee);
  assert.equal(url.searchParams.get("amount"), "50");
  transaction.set(sponsorSig, 1);
  settledWire = b64(transaction);
  dispatches++;
  const payer = message.staticAccounts[1];
  const receipt = { success: true, network: LASO_SOLANA_NETWORK, transaction: txId, payer };
  return Response.json({ card: {
    card_id: syntheticCard, status: "pending", country: "US", card_type: "Non-Reloadable U.S.", usd_amount: 50,
  } }, { headers: { "payment-response": b64(bytes(JSON.stringify(receipt))) } });
}

function syntheticCardData(headers) {
  assert.equal(headers.get("authorization"), "Bearer synthetic.id.token");
  return Response.json({ card_id: syntheticCard, status: "ready", country: "US",
    card_type: "Non-Reloadable U.S.", usd_amount: 50, card_details: {
      card_number: "4242424242424242", exp_month: 12, exp_year: 2028, available_balance: 45, cvv: "999",
    } });
}

async function rpc(method, params) {
  if (method === "getGenesisHash") return GENESIS.mainnet;
  if (method === "isBlockhashValid") return { context: { slot: 100 }, value: params[0] === blockhash };
  if (method === "getTransaction") {
    assert.equal(params[0], txId);
    return { slot: 105, version: 0, meta: { err: null }, transaction: [settledWire, "base64"] };
  }
  assert.equal(method, "getAccountInfo");
  const owner = ownerByTokenAccount.get(params[0]);
  assert(owner);
  return { context: { slot: 100 }, value: {
    owner: tokenProgram, executable: false, data: { program: "spl-token", parsed: { type: "account", info: {
      mint: LASO_SOLANA_USDC, owner, state: "initialized",
      isNative: false, tokenAmount: { amount: available, decimals: 6 },
    } } },
  } };
}

const worker = await createCardsWorkerHandler({
  CARDS_ENABLED: "1", CARDS_APP_ORIGIN: origin, CARDS_STORAGE_KEY: b64(random(32)),
  CARDS_SESSION_SECRET: b64(random(32)), LASO_PAYEES: payee, LASO_FEE_PAYERS: sponsor,
}, { storageFor, fetchFn: issuerFetch, rpc });
const off = await createCardsWorkerHandler({ CARDS_ENABLED: "0", CARDS_APP_ORIGIN: origin });
let mode = "enabled";
let webConnected = false;

async function connectWebAccount() {
  if (webConnected) return;
  let session = "";
  const fetchFn = async (url, init) => {
    const headers = new Headers(init.headers);
    if (init.method === "POST") headers.set("origin", origin);
    if (session) headers.set("cookie", session);
    const response = await worker(new Request(url, { ...init, headers }));
    session = response.headers.get("set-cookie")?.split(";")[0] ?? session;
    return response;
  };
  const identity = {
    payer: webPayer,
    sign: async payload => new Uint8Array(await crypto.subtle.sign("Ed25519", webKey.privateKey, payload)),
  };
  await signInOwnerSession(identity, { fetchFn, origin });
  const client = createCardPilotClient({ fetchFn, origin });
  await linkCardAccount(identity, client);
  await connectLasoIssuer(identity, client);
  webConnected = true;
}

createServer(async (req, res) => {
  try {
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const raw = Buffer.concat(chunks);
    let response;
    if (req.url === "/test/backup" && req.method === "GET") response = Response.json(await webBackup());
    else if (req.url === "/test/backup" && req.method === "POST") {
      response = Response.json(await checkAndroidBackup(JSON.parse(raw.toString("utf8"))));
    } else if (req.url === "/test/dispatch") response = Response.json({ dispatches });
    else if (req.url.startsWith("/test/mode/") && req.method === "POST") {
      mode = req.url.split("/").at(-1);
      assert(["enabled", "disabled", "changed-challenge", "changed-review", "funded", "lost-response"].includes(mode));
      if (mode === "funded") available = "100000000";
      response = Response.json({});
    } else {
      const request = new Request(origin + req.url, { method: req.method, headers: req.headers,
        ...(raw.length ? { body: raw } : {}) });
      response = await (mode === "disabled" ? off : worker)(request);
      if (mode === "changed-challenge" && req.url === "/api/cards/session/challenge") {
        const data = await response.json();
        response = Response.json({ ...data, message: data.message.replace("Zigs Cards", "Other service") });
      }
      if (mode === "changed-review" && req.url.endsWith("/review") && response.ok) {
        const data = await response.json();
        response = Response.json({ ...data, approval: { ...data.approval, payTo: sponsor } });
      }
      if (mode === "lost-response" && req.url.endsWith("/submit") && response.ok) {
        res.destroy();
        return;
      }
    }
    res.writeHead(response.status, Object.fromEntries(response.headers));
    res.end(Buffer.from(await response.arrayBuffer()));
  } catch (error) {
    res.writeHead(500, { "content-type": "application/json" });
    res.end(JSON.stringify({ error: "synthetic_fixture_failure" }));
    console.error("Cards fixture check failed", error.name);
  }
}).listen(18814, "127.0.0.1", () => console.log("Isolated Cards fixture ready"));
