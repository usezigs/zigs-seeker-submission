import { createPublicKey, verify } from "node:crypto";
import { readFileSync } from "node:fs";
import { docPayload, initSync } from "../../../web/pkg/zigs_engine.js";
import { base58 } from "../../../web/sol/docs.js";
import { filterSessions } from "../../../web/sol/plain/sessions.js";
import { plainPins, shieldSolIntent } from "../../../web/sol/plain/intent.js";
import { sharedWalletOf } from "../../../web/sol/wallet.js";
import { CLUSTERS } from "../../../web/sol/clusters.js";
import * as W from "../../../web/sol/wasm/sol_wasm.js";

const SYSTEM = "11111111111111111111111111111111";
const TOKEN = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA";
const GENESIS = "5eykt4UsFv8P8NJdTREpY1vzqKqZKvdpKuc147dw2N9d";
const MINT = Buffer.from("c6fa7af3bedbad3a3d65f36aabc97431b1bbe4c2d2f6e0e47ca60203452f5d61", "hex");
const SPKI = Buffer.from("302a300506032b6570032100", "hex");
const FIRST_V1_ACCOUNT = 42; // version, header, config mask, lifetime and the two counts
const context = { slot: 1 };
const rents = new Map([[0, 650_240], [80, 1_056_640], [165, 1_488_440]]);
const account = (owner, data, lamports) => ({ owner, data: [data.toString("base64"), "base64"], lamports, executable: false });

function signerKey(hex) {
  return createPublicKey({ key: Buffer.concat([SPKI, Buffer.from(hex, "hex")]), format: "der", type: "spki" });
}

export function verifyAndroidSession(input) {
  initSync({ module: readFileSync(new URL("../../../web/pkg/zigs_engine_bg.wasm", import.meta.url)) });
  const { group, id, seats, session, commits, shares } = input;
  const check = (path, by, signature, fields, need) => {
    if (!seats[by] || (need !== undefined && need !== null && need !== by)) return "no";
    const text = docPayload(group, path, by, JSON.stringify(fields));
    return verify(null, Buffer.from(text), signerKey(seats[by]), Buffer.from(signature, "base64")) ? "yes" : "no";
  };
  const incoming = { solsessions: { [id]: session }, solcommits: { [id]: commits }, solshares: { [id]: shares } };
  const result = filterSessions(incoming, check, () => {});
  const saved = result.sessions[0];
  const expected = Object.keys(seats).length === 2 ? "1,2" : "1,3";
  if (result.bad !== 0 || saved?.status !== "sent" || saved.signers.join(",") !== expected
    || saved.swap !== session.swap || Object.keys(result.commits[id]).length !== 2
    || Object.keys(result.shares[id]).length !== 2) {
    throw new Error("The web reader did not verify the synthetic Android session");
  }
}

export function solanaFixture(scan) {
  let owner;
  let wallet;
  let operation;
  let nonce = null;
  let tokenReady = false;
  let hide = false;
  let count = 0;
  let shared;
  let publicLamports = 1_000_000_000;
  const simulated = new Set();
  const receipts = new Map();
  const tokenAccount = () => {
    if (!/^[0-9a-f]{64}$/.test(owner)) throw new Error("Missing synthetic owner");
    const data = Buffer.alloc(165);
    MINT.copy(data);
    Buffer.from(owner, "hex").copy(data, 32);
    data.writeBigUInt64LE(2_500_000n, 64);
    data[108] = 1;
    return account(TOKEN, data, rents.get(165));
  };
  const nonceAccount = () => {
    const data = Buffer.alloc(80);
    data.writeUInt32LE(1, 0);
    data.writeUInt32LE(1, 4);
    Buffer.from(owner, "hex").copy(data, 8);
    nonce.copy(data, 40);
    data.writeBigUInt64LE(5000n, 72);
    return account(SYSTEM, data, rents.get(80));
  };
  const accountAt = address => {
    if (address === wallet?.nonce) return nonce ? nonceAccount() : null;
    if (address === wallet?.usdc) return tokenReady ? tokenAccount() : null;
    if (address === wallet?.group) return account(SYSTEM, Buffer.alloc(0), publicLamports);
    if (address === wallet?.payer) return account(SYSTEM, Buffer.alloc(0), 1_000_000_000);
    return null;
  };
  function signatures(encoded) {
    const raw = Buffer.from(encoded, "base64");
    const count = ["send-sol", "send-token", "shield-sol"].includes(operation) ? 2 : 1;
    if (raw[0] !== 0x81 || raw[1] !== count) throw new Error("Incorrect Solana v1 signer count");
    const message = raw.subarray(0, raw.length - count * 64);
    const keys = [wallet.payerKey, owner];
    for (let i = 0; i < count; i++) {
      const signature = raw.subarray(message.length + i * 64, message.length + (i + 1) * 64);
      const key = Buffer.from(keys[i], "hex");
      const start = FIRST_V1_ACCOUNT + i * 32;
      if (!message.subarray(start, start + 32).equals(key)) throw new Error("Incorrect Solana signer");
      const publicKey = signerKey(keys[i]);
      if (!verify(null, message, publicKey, signature)) throw new Error("Invalid Solana signature");
    }
    if (operation === "shield-sol") {
      const browserPins = plainPins(shared.wallet, owner, wallet.payerKey);
      const intent = shieldSolIntent(0, nonce.toString("hex"), BigInt(shared.amount));
      if (!message.equals(Buffer.from(W.plain_compile_message(intent, browserPins)))) {
        throw new Error("The move is different from the web wallet’s private deposit");
      }
    }
    return base58(raw.subarray(message.length, message.length + 64).toString("hex"));
  }
  function request(raw, wrongNetwork) {
    const { id, method, params } = JSON.parse(raw.toString());
    let result;
    switch (method) {
      case "getGenesisHash": result = wrongNetwork ? "different-genesis" : shared?.genesis ?? GENESIS; break;
      case "getBalance": result = { context, value: shared && params[0] === wallet?.group ? publicLamports : 1_234_000_000 }; break;
      case "getAccountInfo": result = { context, value: shared ? null : tokenAccount() }; break;
      case "getLatestBlockhash":
        result = { context, value: { blockhash: base58("34".repeat(32)), lastValidBlockHeight: 40 } };
        break;
      case "getBlockHeight": result = 1; break;
      case "getMultipleAccounts": result = { context, value: params[0].map(accountAt) }; break;
      case "getMinimumBalanceForRentExemption": result = rents.get(params[0]); break;
      case "getSignatureStatuses":
        result = { context, value: params[0].map(txId => receipts.get(txId) ?? null) };
        break;
      case "simulateTransaction": {
        signatures(params[0]);
        if (params[1].sigVerify !== true || params[1].replaceRecentBlockhash !== false) {
          throw new Error("Simulation flags did not match");
        }
        simulated.add(params[0]);
        result = { context, value: { err: null } };
        break;
      }
      case "sendTransaction": {
        const txId = signatures(params[0]);
        if (!simulated.delete(params[0]) || receipts.has(txId)) throw new Error("Duplicate or unsimulated send");
        count++;
        if (operation === "create-nonce" || operation.startsWith("send-")) nonce = Buffer.alloc(32, count + 40);
        if (operation === "shield-sol") {
          publicLamports -= shared.amount;
          scan.addDeposit({ signature: txId, amount: shared.amount, slot: 38 });
          nonce = Buffer.alloc(32, count + 40);
        }
        if (operation === "enable-token") tokenReady = true;
        if (hide) {
          receipts.set(txId, null);
          return JSON.stringify({ jsonrpc: "2.0", id, error: { code: -32603, message: "Synthetic interrupted response" } });
        }
        receipts.set(txId, { slot: operation === "shield-sol" ? 38 : count, confirmationStatus: "confirmed", err: null });
        result = txId;
        break;
      }
      default: throw new Error("Unknown synthetic Solana request");
    }
    return JSON.stringify({ jsonrpc: "2.0", id, result });
  }
  return {
    request,
    setOwner: value => { owner = value; },
    setWallet: value => { wallet = value; },
    bindShared: input => {
      W.initSync({ module: readFileSync(new URL("../../../web/sol/wasm/sol_wasm_bg.wasm", import.meta.url)) });
      const browser = sharedWalletOf(W, input.cluster);
      const keys = JSON.parse(W.sol_pda_roles(browser.label, input.seed, input.group));
      shared = { wallet: { ...browser, privateNk: keys.nullifier_pk }, genesis: CLUSTERS[input.cluster].genesis, amount: input.amount };
      scan.bind({ label: browser.label, seed: input.seed, group: input.group });
    },
    setOperation: value => { operation = value.kind; hide = value.hide === true; },
    reveal: () => {
      for (const [txId, seen] of receipts) {
        if (seen === null) receipts.set(txId, { slot: count, confirmationStatus: "confirmed", err: null });
      }
      hide = false;
    },
    count: () => count,
  };
}
