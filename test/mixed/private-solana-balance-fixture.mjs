import { spawnSync } from "node:child_process";
import { readFileSync } from "node:fs";
import * as W from "../../../web/sol/wasm/sol_wasm.js";
import * as sdk from "../../../web/sol/zolana.bundle.js";
import { CLUSTERS } from "../../../web/sol/clusters.js";

const encode = JSON.stringify;
const bytes = hex => Uint8Array.from(Buffer.from(hex, "hex"));

async function initializeWebHasher() {
  const before = globalThis.fetch;
  const folder = new URL("../../../web/sol/", import.meta.url);
  const files = ["light_wasm_hasher_bg.wasm", "hasher_wasm_simd_bg.wasm"]
    .map(name => new URL(name, folder).href);
  globalThis.fetch = async (input, ...options) => {
    const url = String(input);
    if (!files.includes(url)) return before(input, ...options);
    return new Response(readFileSync(new URL(url)), { headers: { "content-type": "application/wasm" } });
  };
  try { await sdk.initializePoseidon(); }
  finally { globalThis.fetch = before; }
}

export function privateSolanaBalanceFixture(binary, network) {
  const cluster = network === "mainnet" ? "mainnet" : "devnet";
  let notes;
  let scope;
  let slot = 36;
  let extra = [];
  let mode = "funded";
  let spendReads = 0;

  function generate(input) {
    const native = spawnSync(binary, { input: encode(input), encoding: "utf8" });
    if (native.status !== 0) throw new Error("The isolated note generator failed");
    return JSON.parse(native.stdout);
  }

  function bind(input) {
    notes = generate(input);
    scope = input;
    mode = "funded";
    slot = 36;
    extra = [];
    spendReads = 0;
  }

  function addDeposit(output) {
    extra.push(output);
    notes = generate({ ...scope, extra });
    slot = Math.max(slot, output.slot);
  }

  function chain(raw) {
    const { id, method, params } = JSON.parse(raw.toString());
    const tip = mode === "spent-at-execution" ? Math.max(slot, 44) : slot;
    const context = { slot: tip, blockTime: 0 };
    let result;
    if (method === "getGenesisHash") result = CLUSTERS[cluster].genesis;
    else if (method === "getSlot" && params[0].commitment === "finalized") result = tip;
    else if (method === "getAccountInfo" && params[0] === notes.registry && params[1].minContextSlot === tip) {
      const value = mode === "bad-registry" ? { ...notes.account, owner: sdk.SOL_MINT } : notes.account;
      result = { context, value };
    } else throw new Error("Unexpected synthetic chain read");
    return encode({ jsonrpc: "2.0", id, result });
  }

  function indexer(raw) {
    const { id, method, params } = JSON.parse(raw.toString());
    const spent = mode === "spent" || mode === "spent-at-execution";
    const context = { slot: mode === "spent-at-execution" ? Math.max(slot, 44) : slot, blockTime: 0 };
    if (method === "getMerkleProofs" || method === "getNonInclusionProofs") {
      const proof = method === "getMerkleProofs" ? notes.proofs.state : notes.proofs.exclusion;
      if (params.treeAccount !== proof.merkleContext.tree || params.leaves.join(",") !== proof.leaf) {
        throw new Error("Unexpected synthetic spend-proof request");
      }
      const selected = mode === "wrong-proof" ? { ...proof, leaf: "11111111111111111111111111111111" } : proof;
      return encode({ jsonrpc: "2.0", id, result: { context, proofs: [selected] } });
    }
    const isSpend = method === "getShieldedTransactionsByNullifiers";
    if (isSpend) spendReads++;
    let matching;
    if (mode === "empty") matching = [];
    else if (method === "getEncryptedUtxosByTags") {
      matching = notes.deposits.filter(row => row.outputs.some(out => params.tags.includes(out.outputSlot.viewTag)));
    } else if (method === "getShieldedTransactionsByTags") {
      const tagged = mode === "change" || spent ? [...notes.transactions, notes.spends[0]] : notes.transactions;
      matching = tagged.filter(row =>
        row.events.some(event => event.outputSlots.some(output => params.tags.includes(output.viewTag))));
    } else if (isSpend) {
      const spends = spent ? notes.spends : mode === "change" ? notes.spends.slice(0, 1) : [];
      matching = spends.filter(row => row.events.some(event =>
        event.nullifiers.some(nullifier => params.nullifiers.includes(nullifier))));
    } else throw new Error("Unexpected synthetic indexer read");
    if (mode === "stuck-cursor" && params.paginationToken) {
      return encode({ jsonrpc: "2.0", id, result: { context, data: [], paginationToken: params.paginationToken } });
    }
    const filter = params.filters?.slot;
    if (filter?.lte !== undefined) matching = matching.filter(row => row.slot <= filter.lte);
    if (filter?.gt !== undefined) matching = matching.filter(row => row.slot > filter.gt);
    const after = params.paginationToken?.split(":")[1];
    if (after !== undefined) matching = matching.filter(row => row.slot > Number(after));
    const data = matching.slice(0, 1);
    const paginationToken = matching.length > 1 ? `1:${data[0].slot}:${data[0].signature}` : null;
    return encode({ jsonrpc: "2.0", id, result: {
      context: mode === "lagged" ? { ...context, slot: slot - 1 } : context, data, paginationToken,
    } });
  }

  async function web() {
    W.initSync({ module: readFileSync(new URL("../../../web/sol/wasm/sol_wasm_bg.wasm", import.meta.url)) });
    await initializeWebHasher();
    const client = await sdk.createSprClient({
      solanaRpcUrl: "http://127.0.0.1:18808",
      indexerUrl: "http://127.0.0.1:18808/v1/spr",
      proverUrl: "http://127.0.0.1:18808",
      proofDataSource: "client",
      fetch: async (_url, init) => new Response(indexer(Buffer.from(init.body)), {
        headers: { "content-type": "application/json" },
      }),
    });
    const { label, seed, group } = scope;
    const roles = JSON.parse(W.sol_roles(seed, group));
    const pda = JSON.parse(W.sol_pda_roles(label, seed, group));
    const viewing = sdk.ViewingKey.fromBytes(bytes(roles.viewing_sk));
    async function read(identity, secret) {
      const nullifierKey = sdk.NullifierKey.fromSecret(bytes(secret));
      const parts = { address: identity, viewingKeys: [viewing], nullifierKey };
      const keys = sdk.LocalKeys.fromKeys(parts, client.proofService);
      const wallet = new sdk.Wallet({ identity });
      wallet.registerAsset(7n, notes.mint);
      await sdk.syncWallet({ client, wallet, keys });
      const usdc = wallet.utxos().filter(entry => !entry.spent && entry.utxo.asset === notes.mint)
        .reduce((total, entry) => total + entry.utxo.amount, 0n);
      return { lamports: wallet.balance(sdk.SOL_MINT).amount.toString(), usdc: usdc.toString() };
    }
    const current = await read(sdk.ShieldedAddress.fromBytes(bytes(pda.address)), pda.nullifier_secret);
    const legacy = await read(sdk.ShieldedAddress.fromBytes(bytes(roles.address)), roles.nullifier_secret);
    return { ...current, legacyLamports: legacy.lamports };
  }

  return { bind, addDeposit, chain, indexer, web, setMode(value) { mode = value; }, spendReads: () => spendReads };
}
