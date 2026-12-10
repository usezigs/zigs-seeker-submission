// Exercise the real web messaging codecs and WebSocket client with the local relay.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createServer } from "node:http";
import { createRequire } from "node:module";
import { resolve } from "node:path";
import * as Z from "../../../web/pkg/zigs_engine.js";
import { dmText, joinBlock, newRoom, newSignKey, parseDm, signMsg, verifyMsg } from "../../../web/chat.js";
import { relayNamespace, relayWriteKey, signedRelayCommand } from "../../../web/relay-write-auth.js";

const [root, scratch] = process.argv.slice(2);
const { Miniflare, Log, LogLevel, convertV4MiniflareOptions } =
  createRequire(resolve(root, "cf/package.json"))("miniflare");
const { build } = createRequire(resolve(root, "web/package.json"))("esbuild");
const origin = "http://127.0.0.1:18782/";
const bundle = resolve(scratch, "worker.mjs");
await build({
  entryPoints: [resolve(root, "cf/src/index.js")], bundle: true, outfile: bundle, format: "esm",
  platform: "browser", target: "es2024", external: ["cloudflare:workers"], logLevel: "silent",
});
const options = convertV4MiniflareOptions({
  script: readFileSync(bundle, "utf8"), modules: true, host: "127.0.0.1", port: 18782,
  compatibilityDate: "2026-09-15",
  bindings: { DEV_NO_AUTH: "1" }, durableObjects: { STORE: { className: "Store", useSQLite: true } },
  log: new Log(LogLevel.NONE), outboundService: () => new Response(null, { status: 403 }),
});
options.telemetry = { enabled: false };
const relay = new Miniflare(options);
await relay.ready;
Z.initSync({ module: readFileSync(new URL("../../../web/pkg/zigs_engine_bg.wasm", import.meta.url)) });
globalThis.window = Object.assign(new EventTarget(), { location: new URL(origin), crypto: globalThis.crypto });
globalThis.location = window.location;
Object.defineProperty(globalThis, "localStorage", {
  configurable: true, value: { getItem: () => null, setItem() {} },
});
await import("../../../web/shim.js");
const db = await window.zigs.use("db");
const keys = new Map();
db.setWriteKeyResolver(id => relayWriteKey(keys.get(id)), signedRelayCommand);
const identity = await newSignKey();
const androidText = "From Android / 🦓\nWith a line break.";
const webText = "From web / 🦓\nWith a line break.";
const webRecipient = "utest1fm3azgphez3dtyp4yf22ake0pdv8v64sredvc68gqt6n952fd9annl7c80"
  + "hpl3sl0j0dxadq7ppte0wxdvxz7phuaw4n68yxqqd4q00q";

function collection(room, name) {
  return db.collection(`groups/${room}/${name}`);
}

function write(room, ref, fields) {
  const secret = keys.get(room);
  return ref.set(Object.fromEntries(Object.entries(fields).map(([field, value]) =>
    [field, Z.secretSeal(secret, ref.path + "\n" + field, JSON.stringify(value))])));
}

function read(room, name) {
  return new Promise((resolve, reject) => {
    let off;
    const timer = setTimeout(() => { off(); reject(new Error("Relay snapshot timed out")); }, 10_000);
    off = collection(room, name).onSnapshot(snapshot => {
      queueMicrotask(() => { off(); clearTimeout(timer); });
      resolve(snapshot.docs.map(doc => [doc.id, Object.fromEntries(Object.entries(doc.data())
        .map(([field, data]) => [field, JSON.parse(Z.secretOpen(keys.get(room),
          `groups/${room}/${name}/${doc.id}\n${field}`, data))]))]));
    });
  });
}

async function member(room) {
  const ref = collection(room, "members").doc();
  await write(room, ref, { name: "Synthetic web contact", signPk: identity.signPk, at: Date.now() });
  return ref.id;
}

async function message(room, from, text, author = identity) {
  const ref = collection(room, "messages").doc(), at = Date.now();
  const sig = await signMsg(author.signSk, dmText(room, { id: ref.id, from, at, text }));
  await write(room, ref, { from, at, text, sig });
}

async function receiveFromAndroid(room, from) {
  for (let attempt = 0; attempt < 30; attempt++) {
    const peers = await read(room, "members");
    const [androidId, peer] = peers.find(([id]) => id !== from) ?? [];
    const messages = (await read(room, "messages")).map(([id, doc]) => parseDm(id, doc));
    const authored = messages.find(value => value?.text === androidText && value.from === androidId);
    if (peer && authored) {
      assert(await verifyMsg(peer.signPk, authored.sig, dmText(room, authored)), "Android signature was invalid");
      return;
    }
    await new Promise(resolve => setTimeout(resolve, 50));
  }
  throw new Error("Android message did not reach the web");
}

async function exchangeRequests(room, from) {
  const peers = await read(room, "members");
  const [androidId, peer] = peers.find(([id]) => id !== from);
  const messages = (await read(room, "messages")).map(([id, doc]) => parseDm(id, doc));
  const request = messages.find(value => value?.from === androidId && value.text.startsWith("zcash:"));
  assert(request);
  assert(await verifyMsg(peer.signPk, request.sig, dmText(room, request)));
  const { payees } = JSON.parse(Z.parseRequest(request.text, "test"));
  assert.equal(payees.length, 1);
  assert.equal(payees[0].amount, 123456);
  assert.equal(payees[0].memo, "Invoice 42");
  await message(room, from, Z.makeRequest(JSON.stringify([
    { to: webRecipient, amount: 25000000, memo: "Example invoice" },
  ]), "test"));
}

const { key } = newRoom();
const offeredRoom = await relayNamespace(await relayWriteKey(key));
keys.set(offeredRoom, key);
const webMember = await member(offeredRoom);
let verified = 0;
const fixture = createServer(async (req, res) => {
  try {
    if (req.method === "GET" && req.url === "/offer") return res.end(origin + "#c." + offeredRoom + "." + key);
    if (req.method === "POST" && req.url === "/reply") {
      await receiveFromAndroid(offeredRoom, webMember);
      await exchangeRequests(offeredRoom, webMember);
      await message(offeredRoom, webMember, webText);
      await write(offeredRoom, collection(offeredRoom, "messages").doc(),
        { from: webMember, text: "Synthetic invalid signature", at: Date.now(), sig: "invalid" });
      verified++;
      return res.end();
    }
    if (req.method === "POST" && req.url === "/accept") {
      const input = [];
      for await (const chunk of req) input.push(chunk);
      const invitation = new URL(Buffer.concat(input).toString());
      assert.equal(invitation.origin, new URL(origin).origin);
      const [, room, secret] = /^#c\.([a-f0-9]{20})\.([A-Za-z0-9_-]{43})$/.exec(invitation.hash);
      assert.equal(room, await relayNamespace(await relayWriteKey(secret)));
      keys.set(room, secret);
      const lease = await db.doc(`groups/${room}/meta/join`).acquire({ holder: crypto.randomUUID(), ttlMs: 10_000 });
      assert.equal(joinBlock((await read(room, "members")).length, lease.acquired), null);
      const joined = await member(room);
      await receiveFromAndroid(room, joined);
      await message(room, joined, webText);
      verified++;
      return res.end();
    }
    if (req.method === "GET" && req.url === "/status") return res.end(String(verified));
    if (req.method === "POST" && req.url === "/rotate") {
      const replacement = await newSignKey();
      await write(offeredRoom, collection(offeredRoom, "members").doc(webMember),
        { name: "Synthetic web contact", signPk: replacement.signPk, at: Date.now() });
      await message(offeredRoom, webMember, "Synthetic replacement key", replacement);
      return res.end();
    }
    res.statusCode = 404;
    res.end();
  } catch {
    res.statusCode = 500;
    res.end("The contact fixture rejected the exchange.");
  }
});
fixture.listen(18783, "127.0.0.1", () => console.log("Isolated contact relay ready"));
