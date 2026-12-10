import { createRequire } from "node:module";
import { readFileSync } from "node:fs";
import { createServer } from "node:http";
import { spawnSync } from "node:child_process";
import { resolve } from "node:path";
import { publicZecFixture } from "./public-zec-fixture.mjs";
import { solanaFixture, verifyAndroidSession } from "./solana-fixture.mjs";
import { privateSolanaFixture } from "./private-solana-fixture.mjs";
import { privateSolanaBalanceFixture } from "./private-solana-balance-fixture.mjs";
import { privateSolanaDepositFixture } from "./private-solana-deposit-fixture.mjs";
import { liveSwapFixture } from "./swap-live-fixture.mjs";
import { decodePaymentRequest, encodePaymentRequest, requestProposalId } from "../../../web/payment-request-model.js";
import { readSetupReports } from "../../../web/guided-setup-model.js";
import { verifyMsg } from "../../../web/chat.js";
import { ZNS_KEY } from "../../../web/zns.js";
import * as zcashEngine from "../../../web/pkg/zigs_engine.js";

const [root, tmp, network = "testnet", mode] = process.argv.slice(2);
if (!["testnet", "mainnet"].includes(network)) throw new Error("Unknown synthetic network");
const { Miniflare, Log, LogLevel, convertV4MiniflareOptions } =
  createRequire(resolve(root, "cf/package.json"))("miniflare");
const { build } = createRequire(resolve(root, "web/package.json"))("esbuild");
const fixture = tmp + "/cargo/release/examples/android_lab";
const run = input => {
  const result = spawnSync(fixture, { input: JSON.stringify({ ...input, network }), encoding: "utf8" });
  if (result.status !== 0) throw new Error("Synthetic chain helper failed");
  return JSON.parse(result.stdout);
};
let chain = run({ op: "start" });
let invite;
let number;
let funded = false;
let nameRegistry;
let mempoolFunding;
let mempoolTransactions = [];
let submission = false;
let pendingNetworkMessage;
let interruptedPayment;
let paymentAttempts = 0;
let rawReceiptMode = "confirmed";
const submitted = new Map();
let appleConfirmedTxId;
let appleAddress;
let androidApprovalChecked = false;
let androidRecipient;
let swapQuoteMode = "ready";
const privateSwap = mode === "swap-private";
const liveSwap = mode === "swap-live" || privateSwap ? liveSwapFixture() : null;
const privateSolana = privateSolanaFixture(network, tmp + "/cargo/debug/examples/isolated_payment");
const scan = privateSolanaBalanceFixture(tmp + "/cargo/debug/examples/isolated_notes", network);
const solana = solanaFixture(scan);
const deposit = privateSolanaDepositFixture(network, scan);
const publicZec = publicZecFixture(network, { varint, field });
const bundle = tmp + "/worker.mjs";
const isolatedQuoteKey = {
  name: "synthetic-private-swap-provider",
  setup(build) {
    build.onResolve({ filter: /near-quote-signature\.js$/ }, args => {
      if (args.importer === resolve(root, "cf/src/near.js")) {
        return { path: "signature-verifier", namespace: "isolated-swap" };
      }
    });
    build.onLoad({ filter: /.*/, namespace: "isolated-swap" }, () => ({
      contents: `import { nearQuoteEnvelope, verifyNearQuote as verify } from "./web/near-quote-signature.js";
        export { nearQuoteEnvelope };
        export const verifyNearQuote = (envelope) => verify(envelope, ${JSON.stringify(liveSwap.info.publicKey)});`,
      resolveDir: root,
    }));
  },
};
await build({ entryPoints: [resolve(root, "cf/src/index.js")], outfile: bundle, bundle: true,
  format: "esm", platform: "browser", target: "es2024", external: ["cloudflare:workers"],
  plugins: privateSwap ? [isolatedQuoteKey] : [],
  logLevel: "silent" });
const options = convertV4MiniflareOptions({
  script: readFileSync(bundle, "utf8"), modules: true, host: "127.0.0.1", port: 18787,
  compatibilityDate: "2026-09-15", bindings: { DEV_NO_AUTH: "1",
    ...(liveSwap ? { NEAR_LIVE: "1", NEAR_API_KEY: "synthetic-live-swap-key" } : {}),
    ...(privateSwap ? { NEAR_SOL_USDC_LIVE: "1" } : {}) },
  durableObjects: { STORE: { className: "Store", useSQLite: true },
    ...(privateSwap ? { WALLET_PLANS: { className: "WalletPlans", useSQLite: true } } : {}) },
  log: new Log(LogLevel.NONE), outboundService: swapQuoteFixture,
});
options.telemetry = { enabled: false };
const mf = new Miniflare(options);
await mf.ready;
if (mode === "wallet-security") {
  zcashEngine.initSync({ module: readFileSync(new URL("../../../web/pkg/zigs_engine_bg.wasm", import.meta.url)) });
}

async function swapQuoteFixture(request) {
  const target = new URL(request.url);
  if (liveSwap && target.origin === "https://1click.chaindefuser.com" && target.pathname === "/v0/status") {
    return liveSwap.status(target.searchParams.get("depositAddress"));
  }
  if (request.url !== "https://1click.chaindefuser.com/v0/quote" || request.method !== "POST") {
    return new Response(null, { status: 403 });
  }
  const ask = await request.json();
  if (liveSwap && ask.dry === false && ask.swapType === "EXACT_INPUT") return Response.json(liveSwap.open(ask));
  if (ask.dry !== true || ask.swapType !== "EXACT_INPUT") return new Response(null, { status: 403 });
  if (swapQuoteMode === "too-low") {
    return Response.json({ message: "Amount is too low, try at least 25000000" }, { status: 400 });
  }
  if (swapQuoteMode === "no-route") return Response.json({}, { status: 400 });
  const amountIn = swapQuoteMode === "mismatch" ? "1" : ask.amount;
  const amountOut = "1212500000";
  const minAmountOut = swapQuoteMode === "bad-minimum" ? "1212500001" : "1206437500";
  return Response.json({ quoteRequest: ask, timestamp: new Date().toISOString(),
    quote: { amountIn, amountOut, minAmountOut, timeEstimate: 30 } });
}
function varint(value) {
  const bytes = [];
  while (value >= 128) {
    bytes.push((value & 127) | 128);
    value = Math.floor(value / 128);
  }
  bytes.push(value);
  return Buffer.from(bytes);
}
function readInt(buffer, offset) {
  let value = 0;
  let scale = 1;
  for (; offset < buffer.length; offset++) {
    const byte = buffer[offset];
    value += (byte & 127) * scale;
    if (byte < 128) return [value, offset + 1];
    scale *= 128;
  }
  throw new Error("Invalid fixture request");
}
function field(buffer, offset, expected) {
  if (buffer[offset++] !== expected) throw new Error("Unexpected fixture field");
  const [length, start] = readInt(buffer, offset);
  return [buffer.subarray(start, start + length), start + length];
}
function frame(flag, body) {
  const header = Buffer.alloc(5);
  header[0] = flag;
  header.writeUInt32BE(body.length, 1);
  return Buffer.concat([header, body]);
}
function compactTransactions(block) {
  const data = Buffer.from(block, "base64");
  const txs = [];
  let offset = 0;
  while (offset < data.length) {
    const [tag, start] = readInt(data, offset);
    if ((tag & 7) === 0) [, offset] = readInt(data, start);
    else if ((tag & 7) === 2) {
      const [length, bytes] = readInt(data, start);
      offset = bytes + length;
      if (tag === 58) txs.push(data.subarray(bytes, offset));
    } else throw new Error("Unexpected synthetic block field");
  }
  return txs;
}
const app = createServer(async (req, res) => {
  const path = req.url;
  if (mode === "paired-zcash") res.setHeader("Connection", "close");
  try {
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const raw = Buffer.concat(chunks);
    if (path === "/invite" && req.method === "POST") { invite = raw.toString(); return res.end(); }
    if (path === "/invite") return res.end(invite ?? "");
    if (path === "/number" && req.method === "POST") { number = raw.toString(); return res.end(); }
    if (path === "/number") return res.end(number ?? "");
    if (path === "/fund" && !funded) {
      const next = run({ op: "fund", fvk: raw.toString() });
      if (mode === "mempool-preview") {
        mempoolFunding = next;
        const txs = next.blocks.slice(chain.blocks.length).flatMap(compactTransactions);
        mempoolTransactions = [...txs, ...txs];
      } else chain = next;
      funded = true;
      return res.end();
    }
    if (path === "/mempool-mine" && mode === "mempool-preview" && mempoolFunding) {
      chain = mempoolFunding;
      return res.end();
    }
    if (path === "/apple-address" && req.method === "POST") {
      appleAddress = raw.toString();
      return res.end();
    }
    if (path === "/apple-address") return res.end(appleAddress ?? "");
    if (path === "/android-approval-checked" && mode === "android-initiated") {
      if (req.method === "POST") androidApprovalChecked = raw.toString() === "ready";
      return res.end(androidApprovalChecked ? "ready" : "");
    }
    if (path === "/android-recipient" && mode === "apple-initiated") {
      if (req.method === "POST") androidRecipient = raw.toString();
      return res.end(androidRecipient ?? "");
    }
    if (path === "/apple-confirmed" && req.method === "POST") {
      const txId = raw.toString();
      if (!submitted.has(txId)) throw new Error("Apple reported a transaction missing from the fixture chain");
      appleConfirmedTxId = txId;
      return res.end();
    }
    if (path === "/status") return res.end(JSON.stringify({ funded, submission, appleConfirmedTxId }));
    if (mode === "zec-names" && path === "/test-name-registry" && req.method === "POST") {
      nameRegistry = JSON.parse(raw);
      return res.end();
    }
    if (mode === "zec-names" && path === "/zns" && req.method === "GET") {
      res.setHeader("Content-Type", "application/json");
      return res.end(JSON.stringify({ network: "test", key: ZNS_KEY, synced: true, ...nameRegistry }));
    }
    if (path === "/payment-attempts" && ["zec-resend", "zec-renewal", "zec-deadline"].includes(mode)) {
      return res.end(String(paymentAttempts));
    }
    if (path === "/raw-receipt-mode" && mode === "zec-resend" && req.method === "POST") {
      const next = raw.toString();
      if (!["confirmed", "unmined", "changed"].includes(next)) throw new Error("Unknown raw receipt mode");
      rawReceiptMode = next;
      return res.end();
    }
    if (path === "/confirm-zec-spend" && mode === "zec-recovery" && req.method === "POST") {
      chain = run({ op: "grow", blocks: chain.blocks, count: 1 });
      return res.end();
    }
    if (path === "/advance-zec-deadline" && ["zec-deadline", "zec-repropose"].includes(mode) && req.method === "POST") {
      chain = run({ op: "deadline", blocks: chain.blocks, height: Number(raw.toString()) });
      return res.end();
    }
    if (path === "/expire-zec-payment" && ["zec-renewal", "wallet-replacement-renewal", "zec-send-hold", "zec-repropose"].includes(mode)
      && req.method === "POST") {
      const { height, fvk } = JSON.parse(raw);
      chain = run({ op: "advance", blocks: chain.blocks, height, fvk });
      return res.end();
    }
    if (path === "/verify-backup-report" && mode === "wallet-security" && req.method === "POST") {
      const { group, signingKey, report } = JSON.parse(raw.toString());
      const { by, sig, ...fields } = report;
      const payload = zcashEngine.docPayload(group, "setupstatus/1", 1, JSON.stringify(fields));
      const verified = by === 1 && await verifyMsg(signingKey, sig, payload);
      const received = readSetupReports([["1", report]], {
        n: 3, safety: report.safety, check: () => verified ? "yes" : "no",
      });
      if (received[1]?.zecChecked !== true || received[1]?.solChecked) throw new Error("Unverified backup progress");
      return res.end("verified");
    }
    if (path === "/tracked-request" && ["payment-requests", "network-messages"].includes(mode) && req.method === "POST") {
      const { record, link, walletId, payeeAddress } = JSON.parse(raw.toString());
      const decoded = decodePaymentRequest(new URL(link).hash.slice(9));
      if (Object.entries(decoded).some(([field, value]) => record[field] !== value)) {
        throw new Error("The Android link disagrees with its saved request.");
      }
      const incoming = { ...decoded, id: "e1".repeat(16), address: payeeAddress, amountAtomic: "100000" };
      incoming.memo = "Zigs request " + incoming.id;
      return res.end(JSON.stringify({
        proposalId: await requestProposalId(incoming, walletId),
        link: "https://wallet.example.invalid/#request/" + encodePaymentRequest(incoming),
      }));
    }
    if (path === "/mine-network-message" && mode === "network-messages" && req.method === "POST") {
      if (!pendingNetworkMessage) throw new Error("Missing synthetic network message");
      const { next, transaction } = pendingNetworkMessage;
      submitted.set(next.txid, { bytes: transaction, height: next.minedHeight });
      chain = next;
      return res.end("mined");
    }
    const confirmedZec = /^\/confirmed-zec\/([a-f0-9]{64})$/.exec(path);
    if (confirmedZec && req.method === "GET") {
      const mined = submitted.get(confirmedZec[1]);
      return res.end(JSON.stringify({ confirmed: mined?.height > 0 }));
    }
    if (path === "/swap-quote-mode" && req.method === "POST") {
      swapQuoteMode = raw.toString();
      return res.end();
    }
    if (liveSwap && path === "/swap-live-info") return res.end(JSON.stringify(liveSwap.info));
    if (liveSwap && path === "/swap-live-mode" && req.method === "POST") {
      liveSwap.setMode(raw.toString());
      return res.end();
    }
    if (liveSwap && path === "/swap-live-attach" && req.method === "POST") {
      liveSwap.attach(JSON.parse(raw.toString()));
      return res.end();
    }
    if (liveSwap && network === "mainnet" && path === "/swap-zec-payout" && req.method === "POST") {
      chain = run({ op: "swap-payout", blocks: chain.blocks, fvk: raw.toString() });
      return res.end(chain.txid);
    }
    if (liveSwap && path === "/swap-payout-mode" && req.method === "POST") {
      liveSwap.setPayoutMode(raw.toString());
      return res.end();
    }
    if (liveSwap && path === "/swap-payout-rpc" && req.method === "POST") {
      return res.end(JSON.stringify(liveSwap.payoutRpc(raw.toString())));
    }
    if (liveSwap && path === "/" && req.method === "GET") {
      return res.end('<html data-near-live="1" data-near-sol-usdc="1"></html>');
    }
    if (liveSwap && path.startsWith("/near/swap-") && req.method === "POST") {
      const quote = liveSwap.directQuote(path, raw.toString());
      if (quote) return res.end(JSON.stringify(quote));
    }
    if (path === "/near/quote" && req.method === "POST") {
      const { amount } = JSON.parse(raw.toString());
      const amountIn = swapQuoteMode === "mismatch" ? "1" : amount;
      const minAmountOut = swapQuoteMode === "bad-minimum" ? "1212500001" : "1206437500";
      res.setHeader("content-type", "application/json");
      return res.end(JSON.stringify({ amountIn, amountOut: "1212500000", minAmountOut }));
    }
    if (path === "/public-zec-wallet" && req.method === "POST") {
      publicZec.bind(JSON.parse(raw.toString()));
      return res.end();
    }
    if (path === "/public-zec-mode" && req.method === "POST") {
      publicZec.setMode(raw.toString());
      return res.end();
    }
    if (path === "/public-zec-web-approve" && req.method === "POST") {
      return res.end(publicZec.approveMove(JSON.parse(raw.toString()), chain.start + chain.blocks.length - 1));
    }
    if (path === "/public-zec-web-check-deposit" && req.method === "POST") {
      publicZec.checkPrivateDeposit(JSON.parse(raw.toString()));
      return res.end();
    }
    if (path === "/solana-owner" && req.method === "POST") { solana.setOwner(raw.toString()); return res.end(); }
    if (path === "/solana-wallet" && req.method === "POST") { solana.setWallet(JSON.parse(raw.toString())); return res.end(); }
    if (path === "/solana-shared-bind" && req.method === "POST") { solana.bindShared(JSON.parse(raw.toString())); return res.end(); }
    if (path === "/solana-operation" && req.method === "POST") {
      solana.setOperation(JSON.parse(raw.toString()));
      return res.end();
    }
    if (path === "/solana-reveal" && req.method === "POST") { solana.reveal(); return res.end(); }
    if (path === "/solana-check-session" && req.method === "POST") {
      verifyAndroidSession(JSON.parse(raw.toString()));
      return res.end();
    }
    if (path === "/solana-count") return res.end(String(solana.count()));
    if (path === "/solana-private-step" && req.method === "POST") {
      return res.end(JSON.stringify(await privateSolana.step(JSON.parse(raw.toString()))));
    }
    if (path === "/solana-private-backup" && req.method === "POST") {
      return res.end(JSON.stringify(privateSolana.checkBackup(JSON.parse(raw.toString()))));
    }
    if (path === "/solana-payment-step" && req.method === "POST") {
      return res.end(JSON.stringify(await privateSolana.payment(JSON.parse(raw.toString()))));
    }
    if (path === "/solana-paired-approval" && req.method === "POST") {
      return res.end(JSON.stringify(privateSolana.pairedPayment(JSON.parse(raw.toString()))));
    }
    if (path === "/solana-native-approval" && req.method === "POST") {
      return res.end(JSON.stringify(privateSolana.nativeRulePayment(JSON.parse(raw.toString()))));
    }
    if (path === "/solana-payment-mode" && req.method === "POST") {
      privateSolana.setPaymentState(raw.toString());
      return res.end();
    }
    if (path === "/solana-payment-rpc") return res.end(privateSolana.paymentRpc(raw, scan.chain));
    if (path === "/solana-scan-wallet" && req.method === "POST") {
      scan.bind(JSON.parse(raw.toString()));
      return res.end();
    }
    if (path === "/solana-scan-mode" && req.method === "POST") {
      scan.setMode(raw.toString());
      return res.end();
    }
    if (path === "/solana-scan-chain") return res.end(scan.chain(raw));
    if (path === "/solana-scan-indexer") return res.end(scan.indexer(raw));
    if (path === "/solana-scan-spends") return res.end(String(scan.spendReads()));
    if (path === "/solana-scan-web") return res.end(JSON.stringify(await scan.web()));
    if (path === "/solana-deposit-bind" && req.method === "POST") {
      deposit.bind(JSON.parse(raw.toString()));
      return res.end();
    }
    if (path === "/solana-deposit-mode" && req.method === "POST") {
      deposit.setMode(raw.toString());
      return res.end();
    }
    if (path === "/solana-deposit-rpc") return res.end(deposit.request(raw));
    if (path === "/solana-deposit-attempts") return res.end(String(deposit.attempts()));
    if (["/solana-private-programs", "/solana-private-missing", "/solana-private-wrong-network",
      "/solana-private-changed-prover"].includes(path)) {
      return res.end(privateSolana.rpc(raw, path.slice("/solana-private-".length)));
    }
    if (path === "/solana" || path === "/solana-wrong-network") {
      return res.end(solana.request(raw, path === "/solana-wrong-network"));
    }
    const msg = raw.subarray(5);
    const tip = chain.start + chain.blocks.length - 1;
    let frames;
    switch (path.split("/").at(-1)) {
      case "GetLightdInfo": frames = [Buffer.from([34,4,...Buffer.from(network === "mainnet" ? "main" : "test")])]; break;
      case "GetLatestBlock": frames = [Buffer.concat([Buffer.of(8), varint(tip)])]; break;
      case "GetTreeState": {
        if (msg[0] !== 8) throw new Error("Missing synthetic tree height");
        const [height] = readInt(msg, 1);
        const state = height === chain.start - 1 ? chain : run({ op: "tree", blocks: chain.blocks, height });
        frames = [Buffer.from(state.tree, "base64")];
        break;
      }
      case "GetAddressUtxos": frames = [publicZec.reply(msg, tip)]; break;
      case "GetMempoolTx": {
        if (!msg.equals(Buffer.from([26, 1, 4]))) throw new Error("Expected an Ironwood-only mempool request");
        frames = mempoolTransactions;
        break;
      }
      case "GetBlockRange": {
        const [startMsg, toOffset] = field(msg, 0, 10);
        const [lastMsg] = field(msg, toOffset, 18);
        const [from] = readInt(startMsg, 1);
        const [to] = readInt(lastMsg, 1);
        frames = chain.blocks.slice(from - chain.start, to - chain.start + 1).map(block => Buffer.from(block, "base64"));
        break;
      }
      case "GetBlock": {
        const [height] = readInt(msg, 1);
        const block = chain.blocks[height - chain.start];
        if (msg[0] !== 8 || !block) throw new Error("Missing synthetic block");
        frames = [Buffer.from(block, "base64")];
        break;
      }
      case "GetTransaction": {
        const [hash] = field(msg, 0, 26);
        const tx = submitted.get(Buffer.from(hash).reverse().toString("hex"));
        if (!tx) return res.end(frame(128, Buffer.from("grpc-status: 5\r\n")));
        const bytes = rawReceiptMode === "changed" ? Buffer.concat([tx.bytes, Buffer.of(0)]) : tx.bytes;
        const height = rawReceiptMode === "unmined" ? 0 : tx.height;
        frames = [Buffer.concat([Buffer.of(10), varint(bytes.length), bytes, Buffer.of(16), varint(height)])];
        break;
      }
      case "SendTransaction": {
        const [transaction] = field(msg, 0, 10);
        if (["zec-resend", "zec-renewal", "zec-deadline"].includes(mode)) paymentAttempts++;
        if (mode === "zec-deadline") {
          res.statusCode = 503;
          return res.end();
        }
        if (mode === "zec-resend") {
          if (!interruptedPayment) {
            interruptedPayment = transaction;
            res.statusCode = 503;
            return res.end();
          }
          if (!interruptedPayment.equals(transaction)) throw new Error("Changed retried transaction");
        }
        const next = run({ op: "submit", blocks: chain.blocks, tx: transaction.toString("hex") });
        if (submitted.has(next.txid)) throw new Error("Duplicate submission");
        if (submission && !next.transparentInputs && mode === "network-messages") {
          if (pendingNetworkMessage) throw new Error("Duplicate network message submission");
          pendingNetworkMessage = { next, transaction };
          res.statusCode = 503;
          return res.end();
        }
        if (next.transparentInputs) {
          if (network !== "mainnet") throw new Error("Unexpected synthetic public ZEC spend");
          publicZec.accept(next);
        } else {
          if (submission) throw new Error("Duplicate submission");
          publicZec.acceptPrivateDeposit(next);
          submission = true;
        }
        submitted.set(next.txid, { bytes: transaction, height: next.minedHeight });
        chain = next;
        if (mode === "paired-zcash") {
          res.statusCode = 503;
          return res.end();
        }
        const identity = Buffer.from(chain.txid, "ascii");
        frames = [Buffer.concat([Buffer.of(18), varint(identity.length), identity])];
        break;
      }
      default: res.statusCode = 404; return res.end();
    }
    res.setHeader("content-type", "application/grpc-web+proto");
    res.end(Buffer.concat([...frames.map(body => frame(0, body)), frame(128, Buffer.from("grpc-status: 0\r\n"))]));
  } catch (error) {
    if (path.startsWith("/solana")) {
      const reason = typeof error.message === "string" && /^[A-Za-z0-9 .:-]{1,120}$/.test(error.message)
        ? error.message : "The synthetic RPC could not process the request";
      console.error("Solana fixture:", reason);
    }
    res.statusCode = 500;
    res.end();
  }
});
app.listen(18808, "127.0.0.1", () => console.log("Isolated relay and chain fixture ready"));
process.on("SIGTERM", async () => {
  await mf.dispose();
  app.close(() => process.exit(0));
});
