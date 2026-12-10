import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { createServer } from "node:http";
import { createRequire } from "node:module";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { newBusinessIdentity, signedBusinessRequest } from "../../../web/business-auth.js";
import { newSignKey, signMsg, verifyMsg } from "../../../web/chat.js";
import * as Z from "../../../web/pkg/zigs_engine.js";
import { relayNamespace, relayWriteKey, signedRelayCommand } from "../../../web/relay-write-auth.js";
import { termsFingerprint } from "../../../web/wallet-plan-model.js";

const { Miniflare, Log, LogLevel, convertV4MiniflareOptions } =
  createRequire(new URL("../../../cf/package.json", import.meta.url))("miniflare");
const { build } = createRequire(new URL("../../../web/package.json", import.meta.url))("esbuild");
const directory = mkdtempSync(join(tmpdir(), "zigs-android-business-"));
const bundle = join(directory, "worker.mjs");
const workerOrigin = "http://127.0.0.1:18791";
const walletA = "1".repeat(20), walletB = "2".repeat(20);
// BUSINESS_FIXTURE_NETWORK=devnet runs the devnet plans namespace with its read-only access route.
const fixtureNetwork = process.env.BUSINESS_FIXTURE_NETWORK === "devnet" ? "devnet" : "mainnet";
const plansBinding = fixtureNetwork === "devnet" ? "DEVNET_WALLET_PLANS" : "WALLET_PLANS";
const billingReceiver = "solana-" + fixtureNetwork + ":" + "00".repeat(99);
const billingHash = await termsFingerprint(billingReceiver);
const billingAttempts = new Map();
const proofIds = new Map();
const enrolledWallets = new Map();
const walletTestKeys = new Map();
const expenseSettlements = new Map();
await build({ entryPoints: [fileURLToPath(new URL("../../../cf/src/index.js", import.meta.url))],
  outfile: bundle, bundle: true, format: "esm", platform: "browser", target: "es2024",
  external: ["cloudflare:workers"], logLevel: "silent" });

const fixture = `
export class AndroidBusinessProbe extends WalletPlans {
  async fetch(req) {
    const command = req.method === "POST" ? await req.clone().json().catch(() => null) : null;
    const reply = await super.fetch(req);
    if (reply.ok && command?.type === "wallet.attach" &&
        await this.ctx.storage.get("fixture-drop-attach") === command.walletId) {
      await this.ctx.storage.delete("fixture-drop-attach");
      return Response.json({ error: { code: "service_unavailable", message: "Synthetic attachment response lost." } },
        { status: 503 });
    }
    if (reply.ok && command?.type === "recipients.propose" && await this.ctx.storage.get("fixture-drop-recipient")) {
      await this.ctx.storage.delete("fixture-drop-recipient");
      return Response.json({ error: { code: "service_unavailable", message: "Synthetic recipient response lost." } },
        { status: 503 });
    }
    if (reply.ok && command?.type === "batch.save" && await this.ctx.storage.get("fixture-drop-batch")) {
      await this.ctx.storage.delete("fixture-drop-batch");
      return Response.json({ error: { code: "service_unavailable", message: "Synthetic batch response lost." } },
        { status: 503 });
    }
    if (reply.ok && command?.type === "schedule.save" && await this.ctx.storage.get("fixture-drop-schedule")) {
      await this.ctx.storage.delete("fixture-drop-schedule");
      return Response.json({ error: { code: "service_unavailable", message: "Synthetic schedule response lost." } },
        { status: 503 });
    }
    if (reply.ok && command?.type === "expense.submit" && await this.ctx.storage.get("fixture-drop-expense")) {
      await this.ctx.storage.delete("fixture-drop-expense");
      return Response.json({ error: { code: "service_unavailable", message: "Synthetic claim response lost." } },
        { status: 503 });
    }
    if (reply.ok && command?.type === "pro.invoice" &&
        await this.ctx.storage.get("fixture-drop-wallet-pro") === command.walletId) {
      await this.ctx.storage.delete("fixture-drop-wallet-pro");
      return Response.json({ error: { code: "service_unavailable", message: "Synthetic Pro invoice response lost." } },
        { status: 503 });
    }
    if (reply.ok && command?.type === "creation.reserve" &&
        await this.ctx.storage.get("fixture-drop-individual") === command.walletId) {
      await this.ctx.storage.delete("fixture-drop-individual");
      return Response.json({ error: { code: "service_unavailable", message: "Synthetic setup response lost." } },
        { status: 503 });
    }
    return reply;
  }
  async individualCampaign(exhausted) {
    const saved = await this.ctx.storage.get("campaign");
    if (saved?.reserved) throw Error("Synthetic setup reservations must finish before changing availability");
    await this.ctx.storage.put("campaign", { claimed: exhausted ? 10000 : 0, reserved: 0 });
  }
  async dropIndividualReserve(walletId) { await this.ctx.storage.put("fixture-drop-individual", walletId); }
  async seedWalletPro(walletId) {
    if (await this.ctx.storage.get("creation:" + walletId)) throw Error("Synthetic wallet already exists");
    await this.ctx.storage.put("creation:" + walletId, { status: "confirmed" });
    await this.ctx.storage.put("fixture-drop-wallet-pro", walletId);
  }
  async dropNextAttach(walletId) { await this.ctx.storage.put("fixture-drop-attach", walletId); }
  async dropNextRecipient() { await this.ctx.storage.put("fixture-drop-recipient", true); }
  async dropNextBatch() { await this.ctx.storage.put("fixture-drop-batch", true); }
  async dropNextSchedule() { await this.ctx.storage.put("fixture-drop-schedule", true); }
  async dropNextExpense() { await this.ctx.storage.put("fixture-drop-expense", true); }
  async holdNextScheduleAlarm() { await this.ctx.storage.deleteAlarm(); }
  async activate(actor) {
    await this.ctx.storage.transaction(async (tx) => {
      const business = await tx.get("business"), admin = await tx.get("member:" + actor);
      if (admin?.role !== "admin" || !business || business.subscription) throw Error("Activation fixture rejected");
      business.subscription = { status: "active", periodEnd: Date.now() + 86400000 };
      await tx.put("business", business);
    });
  }
  async seedAccounting(actor, first, second) {
    await this.seed(actor, first, second);
    await this.ctx.storage.transaction(async (tx) => {
      const key = "member:" + actor, admin = await tx.get(key);
      admin.wallets[first].push("accounting.write");
      admin.wallets[second].push("accounting.write");
      await tx.put(key, admin);
      const day = Date.UTC(2026, 1, 1);
      const row = { asset: "SOL", amountAtomic: "500000001", zigsFeeAtomic: "17", networkFeeAtomic: "6800",
        providerFeeAtomic: "0", address: "synthetic-excluded-destination", label: "Synthetic item" };
      const batch = { walletId: first, kind: "payout", createdAt: day, status: "partial", label: "Example accounting batch",
        id: "5".repeat(32), totals: { SOL: "2500000005" }, rows: [
          { ...row, id: "1", status: "approval-pending" },
          { ...row, id: "2", status: "confirmed", settledAt: day + 86_399_999, settlementId: "synthetic-settlement-2" },
          { ...row, id: "3", status: "confirmed", settledAt: day + 86_400_000, settlementId: "synthetic-next-day" },
          { ...row, id: "4", status: "reversed", reversalOf: "synthetic-settlement-2" },
          { ...row, id: "5", status: "confirmed", settledAt: day - 1, settlementId: "synthetic-prior-day" },
        ] };
      const payroll = { ...batch, id: "6".repeat(32), kind: "payroll", label: "Synthetic private payroll",
        rows: [{ ...row, id: "1", status: "confirmed", settlementId: "synthetic-private-payroll" }] };
      const restricted = { ...batch, id: "7".repeat(32), walletId: second, label: "Restricted accounting batch" };
      const template = { ...batch, id: "8".repeat(32), kind: "template", label: "Synthetic template" };
      for (const record of [batch, payroll, restricted, template]) {
        await tx.put("batch:" + record.walletId + ":" + record.id, record);
      }
    });
  }
  async seedRecipients(actor, first, second) {
    await this.seed(actor, first, second);
    await this.ctx.storage.transaction(async (tx) => {
      const key = "member:" + actor, admin = await tx.get(key);
      for (const id of [first, second]) admin.wallets[id].push("recipients.read", "recipients.propose", "recipients.approve", "payouts.prepare");
      await tx.put(key, admin);
    });
  }
  async seedBatches(actor, first, second) {
    await this.seedRecipients(actor, first, second);
    await this.ctx.storage.transaction(async (tx) => {
      const key = "member:" + actor, admin = await tx.get(key);
      admin.wallets[first].push("payroll.prepare", "proposals.review", "schedules.manage",
        "expenses.read", "expenses.submit", "expenses.review");
      await tx.put(key, admin);
    });
  }
  async seed(actor, first, second) {
    await this.ctx.storage.transaction(async (tx) => {
      const business = await tx.get("business"), admin = await tx.get("member:" + actor);
      if (admin?.role !== "admin" || !business || Object.keys(business.wallets).length) throw Error("Seed rejected");
      business.subscription = { status: "active", periodEnd: Date.now() + 86400000 };
      const wallets = [[first, "Operating wallet"], [second, "Restricted wallet"]];
      for (const [id, label] of wallets) {
        business.wallets[id] = { id, label, status: "attached" };
        admin.wallets[id] = ["treasury.read", "payouts.read", "payroll.read", "exports.read"];
      }
      await tx.put("member:" + actor, admin);
      await tx.put("business", business);
      const review = { walletId: first, status: "approval-pending", revision: 1, totals: { SOL: "800000001" } };
      const payout = { ...review, id: "5".repeat(32), kind: "payout", label: "Synthetic supplies" };
      const payroll = { ...review, id: "6".repeat(32), kind: "payroll", label: "Synthetic pay run" };
      for (const batch of [payout, payroll]) batch.rows = [{ id: "1", status: "awaiting-wallet-proposal", attempt: 0,
        intentId: business.id + ":" + batch.id + ":1:0", route: "sol-private", asset: "SOL", amountAtomic: "800000001",
        address: "solana-mainnet:" + "ab".repeat(99) }];
      await tx.put("batch:" + first + ":" + payout.id, payout);
      await tx.put("batch:" + first + ":" + payroll.id, payroll);
    });
  }
  async expireInvoice(id) {
    const key = "invoice:" + id;
    await this.ctx.storage.transaction(async (tx) => {
      const invoice = await tx.get(key);
      if (invoice?.status !== "pending") throw Error("Expiry fixture rejected");
      invoice.expiresAt = Date.now() - 1500;
      invoice.createdAt = invoice.expiresAt - 30 * 60_000;
      invoice.binding.expiresAt = invoice.expiresAt;
      invoice.binding.createdAt = invoice.createdAt;
      await tx.put(key, invoice);
      return invoice;
    });
    return this.ctx.storage.get(key);
  }
}
`;
const options = convertV4MiniflareOptions({
  script: readFileSync(bundle, "utf8") + fixture, modules: true, host: "127.0.0.1", port: 18791,
  compatibilityDate: "2026-09-15", log: new Log(LogLevel.NONE),
  bindings: { PLANS_ENABLED: "1", DEV_NO_AUTH: "1", BUSINESS_FEATURES_READY: "1",
    ZOLANA_BILLING_RECEIVER: billingReceiver, ...(fixtureNetwork === "devnet" ? { PLANS_TEST_NETWORK: "devnet" } : {}) },
  durableObjects: { [plansBinding]: { className: "AndroidBusinessProbe", useSQLite: true },
    STORE: { className: "Store", useSQLite: true } },
  serviceBindings: { ZOLANA_BILLING_VERIFIER: verifyBilling, WALLET_QUORUM_VERIFIER: verifyConversion,
    BUSINESS_CHAIN_READER: async (req) => {
      const { walletId, batchId, items, bindingHash } = await req.json();
      if (new URL(req.url).pathname === "/settlements") {
        const evidence = expenseSettlements.get(`${walletId}:${batchId}`);
        if (!evidence || !Array.isArray(items) || items.length !== 1) return Response.json({ verified: false });
        const [row] = items;
        if (row.intentId !== evidence.intentId || row.route !== "zec-shielded" || row.asset !== "ZEC" ||
            row.address !== evidence.address || row.amountAtomic !== evidence.amountAtomic) return Response.json({ verified: false });
        return Response.json({ verified: true, bindingHash, expiresAt: Date.now() + 10_000,
          items: [{ intentId: row.intentId, status: "settled", settlementId: evidence.txid, settledAt: Date.now() }] });
      }
    return Response.json({ balances: {
      ZEC: { status: "current", asOf: Date.now() - 70_000, amountAtomic: "100000000" },
      SOL: { status: "current", asOf: Date.now(), amountAtomic: walletId === walletA ? "1250000001" : "7050000000" },
    } });
  } },
  outboundService: () => new Response(null, { status: 403 }),
});
options.telemetry = { enabled: false };
const mf = new Miniflare(options);
await mf.ready;
const ns = await mf.getDurableObjectNamespace(plansBinding);
const browser = await newBusinessIdentity();
const browserSigner = await newSignKey();
Z.initSync({ module: readFileSync(new URL("../../../web/pkg/zigs_engine_bg.wasm", import.meta.url)) });
globalThis.window = Object.assign(new EventTarget(), { location: new URL(workerOrigin), crypto: globalThis.crypto });
globalThis.location = window.location;
Object.defineProperty(globalThis, "localStorage", {
  configurable: true, value: { getItem: () => null, setItem() {} },
});
await import("../../../web/shim.js");
const db = await window.zigs.use("db");
db.setWriteKeyResolver(id => relayWriteKey(walletTestKeys.get(id)), signedRelayCommand);

async function verifyConversion(req) {
  const { walletId, businessId, operationId, billingAdmin, proof } = await req.json();
  const keys = enrolledWallets.get(walletId);
  const bindingHash = await termsFingerprint({ walletId, businessId, operationId, billingAdmin });
  if (!keys || !proof?.binding || await termsFingerprint(proof.binding) !== bindingHash ||
      !Array.isArray(proof.approvals)) return Response.json({ verified: false });
  const verified = new Set(), now = Date.now();
  for (const { path, document } of proof.approvals) {
    const { at, bindingHash: hash, purpose, by, sig } = document;
    if (!keys[by - 1] || path !== operationId + "-" + by || hash !== bindingHash ||
        purpose !== "business-conversion" || at > now + 5000 || at < now - 30 * 60_000) continue;
    const payload = Z.docPayload(walletId, "plan-approvals/" + path, by, JSON.stringify({ at, bindingHash, purpose }));
    if (await verifyMsg(keys[by - 1], sig, payload)) verified.add(by);
  }
  return Response.json({ verified: verified.size >= keys.length, thresholdMet: verified.size >= keys.length,
    bindingHash, expiresAt: now + 5000 });
}

async function browserConversionApproval({ walletId, operationId, secret, variant }) {
  if (walletId !== await relayNamespace(await relayWriteKey(secret))) throw Error("Wallet reference mismatch");
  walletTestKeys.set(walletId, secret);
  const group = "groups/" + walletId;
  const rel = "plan-conversions/" + operationId;
  const ref = db.doc(group + "/" + rel);
  const encoded = await new Promise((resolve, reject) => {
    const timer = setTimeout(() => { off(); reject(Error("Wallet snapshot timed out")); }, 6000);
    const off = ref.onSnapshot(snap => {
      queueMicrotask(() => { clearTimeout(timer); off(); });
      resolve(snap.data());
    }, reject);
  });
  const fields = Object.fromEntries(Object.entries(encoded).map(([field, value]) =>
    [field, JSON.parse(Z.secretOpen(secret, ref.path + "\n" + field, value))]));
  const { by, sig, ...signed } = fields;
  const keys = enrolledWallets.get(walletId);
  if (!keys?.[by - 1] || signed.binding.walletId !== walletId || signed.binding.operationId !== operationId ||
      !await verifyMsg(keys[by - 1], sig, Z.docPayload(walletId, rel, by, JSON.stringify(signed)))) {
    throw Error("Android request could not be verified");
  }
  const binding = variant === "different-business" ? { ...signed.binding, businessId: "f".repeat(32) } : signed.binding;
  const path = "plan-approvals/" + operationId + "-2";
  const approval = { at: variant === "expired" ? Date.now() - 31 * 60_000 : Date.now(),
    bindingHash: await termsFingerprint(binding), purpose: "business-conversion" };
  const signature = await signMsg(browserSigner.signSk, Z.docPayload(walletId, path, 2, JSON.stringify(approval)));
  const target = db.doc(group + "/" + path);
  await target.set(Object.fromEntries(Object.entries({ ...approval, by: 2, sig: signature }).map(([field, value]) =>
    [field, Z.secretSeal(secret, target.path + "\n" + field, JSON.stringify(value))])));
}

async function web(scope, fields) {
  const path = scope === "campaign" ? "/api/plans/commands" : "/api/business/" + scope + "/commands";
  const request = await signedBusinessRequest(browser, workerOrigin + path, { body: fields });
  const reply = await mf.dispatchFetch(request.url, { method: request.method, headers: Object.fromEntries(request.headers),
    body: await request.text() });
  return { status: reply.status, value: await reply.json() };
}

async function verifyBilling(req) {
  const body = await req.json(), route = new URL(req.url).pathname;
  const { receiver, network, invoiceId, bindingHash, amountLamports, notBefore, payBefore } = body;
  if (receiver !== billingReceiver || network !== fixtureNetwork ||
      !["1000000000", "200000000", "100000000"].includes(amountLamports)) {
    return Response.json({ error: "Unexpected synthetic billing terms" }, { status: 400 });
  }
  const bound = { invoiceId, bindingHash, receiverHash: billingHash, private: true, network };
  if (route === "/prepare-private-invoice") {
    billingAttempts.set(invoiceId, { bindingHash, notBefore, payBefore });
    return Response.json({ ...bound, ready: true });
  }
  if (route !== "/verify-private-receipt" || body.private !== true) return new Response(null, { status: 404 });
  const prepared = billingAttempts.get(invoiceId);
  if (prepared?.bindingHash !== bindingHash || prepared.notBefore !== notBefore || prepared.payBefore !== payBefore) {
    return Response.json({ verified: false });
  }
  if (body.receiptHint === "synthetic-still-pending") return Response.json({ status: "pending" });
  if (!/^synthetic-(first|renewal|expired)-finalized-[a-f0-9]{16}$/.test(body.receiptHint)) {
    return Response.json({ verified: false });
  }
  const paymentId = await termsFingerprint(body.receiptHint);
  if (!proofIds.has(paymentId)) proofIds.set(paymentId, Math.min(Date.now(), payBefore - 1));
  return Response.json({ ...bound, verified: true, commitment: "finalized", amountLamports,
    paymentId, paidAt: proofIds.get(paymentId) });
}

const server = createServer(async (req, res) => {
  const send = (status, data) => res.writeHead(status, { "content-type": "application/json" }).end(JSON.stringify(data));
  try {
    if (req.method !== "POST") return send(405, {});
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const input = JSON.parse(Buffer.concat(chunks).toString());
    const { scope, actor, invite, invoiceId, walletId } = input;
    if (!/^[a-f0-9]{32}$/.test(scope)) return send(400, {});
    switch (req.url) {
      case "/individual-campaign":
        if (typeof input.exhausted !== "boolean") return send(400, {});
        await ns.get(ns.idFromName("campaign")).individualCampaign(input.exhausted);
        return send(200, {});
      case "/drop-individual-reserve":
        if (!/^[a-f0-9]{20}$/.test(walletId)) return send(400, {});
        await ns.get(ns.idFromName("campaign")).dropIndividualReserve(walletId);
        return send(200, {});
      case "/seed-wallet-pro":
        if (!/^[a-f0-9]{20}$/.test(walletId)) return send(400, {});
        await ns.get(ns.idFromName("campaign")).seedWalletPro(walletId);
        return send(200, {});
      case "/web-wallet-pro": {
        if (!/^[a-f0-9]{20}$/.test(walletId)) return send(400, {});
        const result = await web("campaign", { type: "pro.status", walletId });
        return send(result.status, result.value);
      }
      case "/seed":
        if (!/^[a-f0-9]{64}$/.test(actor)) return send(400, {});
        await ns.get(ns.idFromName(scope)).seed(actor, walletA, walletB);
        return send(200, {});
      case "/seed-accounting":
        if (!/^[a-f0-9]{64}$/.test(actor)) return send(400, {});
        await ns.get(ns.idFromName(scope)).seedAccounting(actor, walletA, walletB);
        return send(200, {});
      case "/seed-recipients":
        if (!/^[a-f0-9]{64}$/.test(actor)) return send(400, {});
        await ns.get(ns.idFromName(scope)).seedRecipients(actor, walletA, walletB);
        return send(200, {});
      case "/seed-batches":
        if (!/^[a-f0-9]{64}$/.test(actor)) return send(400, {});
        if (walletId && !/^[a-f0-9]{20}$/.test(walletId)) return send(400, {});
        await ns.get(ns.idFromName(scope)).seedBatches(actor, walletId || walletA, walletB);
        return send(200, {});
      case "/drop-next-batch":
        await ns.get(ns.idFromName(scope)).dropNextBatch();
        return send(200, {});
      case "/drop-next-schedule":
        await ns.get(ns.idFromName(scope)).dropNextSchedule();
        return send(200, {});
      case "/hold-schedule-alarm":
        await ns.get(ns.idFromName(scope)).holdNextScheduleAlarm();
        return send(200, {});
      case "/drop-next-expense":
        await ns.get(ns.idFromName(scope)).dropNextExpense();
        return send(200, {});
      case "/web-expense-review": {
        if (!/^[a-f0-9]{20}$/.test(walletId) || !/^[a-f0-9]{32}$/.test(input.id) ||
            !["receipt", "returned", "approved", "rejected"].includes(input.action)) return send(400, {});
        const result = await web(scope, { type: "expense.review", walletId, id: input.id,
          action: input.action, expectedRevision: input.expectedRevision, reason: input.reason });
        return send(result.status, result.value);
      }
      case "/web-expense-submit": {
        if (!/^[a-f0-9]{20}$/.test(walletId) || !/^[a-f0-9]{32}$/.test(input.id) ||
            !/^[a-f0-9]{32}$/.test(input.operationId)) return send(400, {});
        const result = await web(scope, { ...input, type: "expense.submit" });
        return send(result.status, result.value);
      }
      case "/expense-settlement": {
        const { batchId, intentId, address, amountAtomic, txid } = input;
        if (!/^[a-f0-9]{20}$/.test(walletId) || !/^[a-f0-9]{32}$/.test(batchId) ||
            intentId !== `${scope}:${batchId}:1:0` || !/^u1[a-z0-9]+$/.test(address) ||
            !/^[1-9][0-9]{0,38}$/.test(amountAtomic) || !/^[a-f0-9]{64}$/.test(txid)) return send(400, {});
        const response = await fetch(new URL(`/confirmed-zec/${txid}`, "http://127.0.0.1:18808"));
        if (!response.ok || (await response.json()).confirmed !== true) return send(409, {});
        expenseSettlements.set(`${walletId}:${batchId}`, { intentId, address, amountAtomic, txid });
        return send(200, {});
      }
      case "/web-schedules": {
        if (!/^[a-f0-9]{20}$/.test(walletId)) return send(400, {});
        const result = await web(scope, { type: "operations.snapshot", collection: "schedules", walletId });
        return send(result.status, result.value);
      }
      case "/drop-next-recipient":
        await ns.get(ns.idFromName(scope)).dropNextRecipient();
        return send(200, {});
      case "/approve-recipient": {
        if (!/^[a-f0-9]{20}$/.test(walletId) || !/^[a-f0-9]{32}$/.test(input.recipientId) ||
            !Number.isSafeInteger(input.revision)) return send(400, {});
        const result = await web(scope, { type: "recipients.approve", walletId, id: input.recipientId,
          expectedRevision: input.revision });
        return send(result.status, result.value);
      }
      case "/activate":
        if (!/^[a-f0-9]{64}$/.test(actor)) return send(400, {});
        await ns.get(ns.idFromName(scope)).activate(actor);
        return send(200, {});
      case "/conversion-peer": return send(200, browserSigner);
      case "/enrol-conversion":
        if (!/^[a-f0-9]{20}$/.test(walletId) || !/^[a-f0-9]{64}$/.test(input.firstSeat) ||
            input.firstSeat === browserSigner.signPk || enrolledWallets.has(walletId)) return send(400, {});
        enrolledWallets.set(walletId, [input.firstSeat, browserSigner.signPk]);
        return send(200, {});
      case "/browser-approval":
        if (!enrolledWallets.has(walletId) || !/^[a-f0-9]{32}$/.test(input.operationId)) return send(400, {});
        await browserConversionApproval(input);
        return send(200, {});
      case "/drop-next-attach":
        if (!/^[a-f0-9]{20}$/.test(walletId)) return send(400, {});
        await ns.get(ns.idFromName(scope)).dropNextAttach(walletId);
        return send(200, {});
      case "/expire": {
        if (!/^[a-f0-9]{32}$/.test(invoiceId)) return send(400, {});
        const invoice = await ns.get(ns.idFromName(scope)).expireInvoice(invoiceId);
        billingAttempts.set(invoiceId, { bindingHash: await termsFingerprint(invoice.binding), notBefore: invoice.createdAt,
          payBefore: invoice.expiresAt });
        return send(200, {});
      }
      case "/accept": {
        const match = /#business-invite\/([a-f0-9]{32})\/([a-f0-9]{32})\/([a-f0-9]{64})$/.exec(invite);
        if (!match || match[1] !== scope) return send(400, {});
        const result = await web(scope, { type: "member.accept", inviteId: match[2], token: match[3] });
        return send(result.status, result.value);
      }
      case "/snapshot": {
        const result = await web(scope, { type: "business.snapshot" });
        return send(result.status, result.value);
      }
      case "/issue-invoice": {
        const result = await web(scope, { type: "billing.invoice" });
        return send(result.status, result.value);
      }
      default: return send(404, {});
    }
  } catch {
    return send(500, { error: "Synthetic fixture failed" });
  }
});
server.listen(18792, "127.0.0.1", () => process.stdout.write("Business fixture ready\n"));
async function dispose() {
  server.close();
  await mf.dispose();
  rmSync(directory, { recursive: true, force: true });
}
process.once("SIGINT", dispose);
process.once("SIGTERM", dispose);
