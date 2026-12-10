import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { launchTestBrowser } from "../../../solspike/harness/browser-test.mjs";
import * as Z from "../../../web/pkg/zigs_engine.js";
import { newRoom, newSignKey, signMsg } from "../../../web/chat.js";
import { checkFilePairing, enroll, exportPacket, groupRequest, importPacket, progress } from "../../../web/file-setup-store.js";
import { relayNamespace, relayWriteKey } from "../../../web/relay-write-auth.js";

Z.initSync({ module: readFileSync(new URL("../../../web/pkg/zigs_engine_bg.wasm", import.meta.url)) });
const store = new Map();
Object.defineProperty(globalThis, "localStorage", { configurable: true, value: {
  getItem: name => store.get(name) ?? null,
  setItem: (name, value) => store.set(name, value),
} });
Object.defineProperty(navigator, "locks", { configurable: true, value: { request: (_, job) => job() } });
const auth = (key, credentials) => ({ Z, key, secret: () => credentials, active: () => true });

async function newBrowserFile() {
  const { key } = newRoom();
  const group = await relayNamespace(await relayWriteKey(key));
  const credentials = await newSignKey();
  await enroll(group, 1);
  const root = `groups/${group}`;
  const path = "seats/1";
  const box = JSON.parse(Z.boxKeypair());
  const seat = { uid: "synthetic-browser-setup", name: "Synthetic web device", signPk: credentials.signPk,
    boxPk: box.pk, at: Date.now() };
  const sig = await signMsg(credentials.signSk, Z.docPayload(group, path, 1, JSON.stringify(seat)));
  for (const [full, fields] of [[root, { name: "Synthetic browser wallet", n: 2, t: 2, network: "mainnet", version: 3 }],
    [`${root}/${path}`, { ...seat, by: 1, sig }]]) {
    const data = Object.fromEntries(Object.entries(fields).map(([field, value]) =>
      [field, Z.secretSeal(key, `${full}\n${field}`, JSON.stringify(value))]));
    assert((await groupRequest(group, { op: "set", path: full, data })).ok);
  }
  const packet = await exportPacket(group, auth(key, credentials));
  const invitation = `https://example.invalid/openglass-dist/file-setup.html#${group}.${key}!file1.${credentials.signPk}`;
  process.stdout.write(JSON.stringify({ invitation, packet, group, key, store: [...store] }));
}

async function verifyReply(browserPath, replyPath) {
  const browser = JSON.parse(readFileSync(browserPath, "utf8"));
  const reply = JSON.parse(readFileSync(replyPath, "utf8"));
  for (const [key, value] of browser.store) store.set(key, value);
  assert(await importPacket(browser.group, reply.packet, auth(browser.key, null)) === 1);
  assert(progress(browser.group).acknowledged === 2);
  assert(await importPacket(browser.group, reply.packet, auth(browser.key, null)) === 0);
  const doc = (await groupRequest(browser.group)).docs.find(entry => entry.path === `groups/${browser.group}/seats/2`);
  assert(JSON.parse(Z.secretOpen(browser.key, `${doc.path}\nsignPk`, doc.data.signPk)) === reply.androidKey);
  console.log("Web and Android setup files and acknowledgments verified in both directions.");
}

async function verifyArchive(path) {
  const { archive, passphrase } = JSON.parse(readFileSync(path, "utf8"));
  const recovered = JSON.parse(Z.backupOpen(passphrase, archive));
  const result = await checkFilePairing(recovered.pairing, recovered.zcash, recovered.solana, Z);
  assert(result.recoveryPaused && result.role === 1);
  console.log("Web verified the Android encrypted two-phone recovery and both signed histories.");
}

async function exchangeWalletUpdate(path) {
  const fixture = JSON.parse(readFileSync(path, "utf8"));
  const origin = "https://paired-wallet.example.invalid";
  const assets = new URL("../../../web/", import.meta.url);
  const browser = await launchTestBrowser();
  try {
    const page = await browser.newPage();
    await page.route("**/*", async route => {
      const request = new URL(route.request().url());
      assert.equal(request.origin, origin);
      if (request.pathname === "/") {
        return route.fulfill({ contentType: "text/html", body: "<!doctype html><title>Synthetic pairing</title>" });
      }
      const asset = new URL("." + request.pathname, assets);
      assert.ok(asset.href.startsWith(assets.href));
      const contentType = request.pathname.endsWith(".wasm") ? "application/wasm" : "text/javascript";
      return route.fulfill({ contentType, body: readFileSync(asset) });
    });
    await page.goto(origin);
    const packet = await page.evaluate(async ({ packet, device, browser, id }) => {
      const engine = await import("/pkg/zigs_engine.js");
      await engine.default();
      const store = await import("/private-wallet-store.js");
      const { group, key, local } = device;
      localStorage.setItem("zf-file-setup-v1:" + group, JSON.stringify({
        role: 2, peerKey: local.signPk, own: [], peer: [], ack: 0,
      }));
      const auth = { Z: engine, key, secret: () => browser, active: () => true };
      if (await store.importWalletPacket(group, packet, auth) !== 1) throw new Error("Missing Android wallet update");
      const session = "groups/" + group + "/sessions/" + id;
      const row = (await store.operationDocs(group)).find(item => item.path === session);
      const note = JSON.parse(engine.secretOpen(key, session + "\nnote", row.data.note));
      if (note !== "synthetic native proposal") throw new Error("Android wallet update did not match");
      const path = session + "/commits/2";
      const commitments = engine.secretSeal(key, path + "\ncommitments", JSON.stringify("synthetic browser commitment"));
      if (!(await store.operationRequest(group, { op: "set", path, data: { commitments } })).ok) {
        throw new Error("Browser wallet update could not be written");
      }
      return store.exportWalletPacket(group, auth);
    }, fixture);
    process.stdout.write(JSON.stringify({ device: fixture.device, id: fixture.id, packet }));
  } finally { await browser.close(); }
}

const [action, ...paths] = process.argv.slice(2);
if (action === "create") await newBrowserFile();
else if (action === "reply") await verifyReply(...paths);
else if (action === "archive") await verifyArchive(...paths);
else if (action === "wallet-update") await exchangeWalletUpdate(...paths);
else throw new Error("Choose create, reply, archive or wallet-update.");
