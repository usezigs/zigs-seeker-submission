import { createPublicKey, verify } from "node:crypto";
import { readFileSync } from "node:fs";
import * as W from "../../../web/sol/wasm/sol_wasm.js";
import { CLUSTERS } from "../../../web/sol/clusters.js";
import { base58 } from "../../../web/sol/docs.js";
import { bytesOf, intentHex, pinsHex } from "../../../web/sol/intent.js";

const loader = "BPFLoaderUpgradeab1e11111111111111111111111";
const system = "11111111111111111111111111111111";
const fee = 5_000;
const context = { slot: 38 };
const slot = 38;
const blockhash = "34".repeat(32);
const spki = Buffer.from("302a300506032b6570032100", "hex");

export function privateSolanaDepositFixture(network, scan) {
  const cluster = network === "mainnet" ? "mainnet" : "devnet";
  let state = "review";
  let deposit;
  let config;
  let receipt;
  let attempts = 0;
  let simulations = 0;

  function bind(input) {
    W.initSync({ module: readFileSync(new URL("../../../web/sol/wasm/sol_wasm_bg.wasm", import.meta.url)) });
    config = { ...input, payer: base58(input.fee), pool: JSON.parse(W.sol_pool_wallet(cluster)).program.split(":")[1] };
    const roles = JSON.parse(W.sol_roles(input.seed, input.group));
    const pda = JSON.parse(W.sol_pda_roles(input.label, input.seed, input.group));
    const pins = pinsHex({ cluster: input.label, groupKey: input.group, nullifierPk: roles.nullifier_pk,
      viewingPk: roles.viewing_pk, pdaNullifierPk: pda.nullifier_pk }, input.fee, CLUSTERS[cluster].genesis);
    const intent = intentHex("shield", { blockhash, amount: BigInt(input.amount), held: BigInt(input.held) });
    deposit = Buffer.from(W.compile_message(bytesOf(intent), bytesOf(pins), new Uint8Array(0)));
  }

  function checkSigned(transaction) {
    const raw = Buffer.from(transaction, "base64");
    const body = raw.subarray(0, -64);
    const signature = raw.subarray(-64);
    const key = createPublicKey({ key: Buffer.concat([spki, Buffer.from(config.fee, "hex")]), format: "der", type: "spki" });
    if (!deposit.equals(body) || !verify(null, body, key, signature)) {
      throw new Error("The deposit differs from the signed browser message");
    }
    return base58(signature.toString("hex"));
  }

  function request(raw) {
    const { id, method, params } = JSON.parse(raw.toString());
    let result;
    switch (method) {
      case "getGenesisHash": result = CLUSTERS[cluster].genesis; break;
      case "getLatestBlockhash": result = { context, value: {
        blockhash: base58(blockhash), lastValidBlockHeight: 50,
      } }; break;
      case "getBlockHeight": result = state === "expired" ? 51 : 38; break;
      case "getMultipleAccounts": {
        const accounts = params[0].map(address => {
          if (address === config.payer) {
            return { owner: system, executable: false, data: ["", "base64"], lamports: 2_000_000_000 };
          }
          if ([config.pool, CLUSTERS[cluster].program].includes(address)) {
            return { owner: loader, executable: true, data: ["", "base64"], lamports: 1 };
          }
          throw new Error("Unexpected synthetic deposit account read");
        });
        result = { context, value: accounts };
        break;
      }
      case "getFeeForMessage":
        if (!deposit.equals(Buffer.from(params[0], "base64"))) throw new Error("The deposit quote differs from the web message");
        result = { context, value: state === "changed-fee" ? fee + 1 : fee };
        break;
      case "simulateTransaction":
        if (params[1].sigVerify !== true || params[1].replaceRecentBlockhash !== false) {
          throw new Error("Expected simulation of the signed deposit");
        }
        checkSigned(params[0]);
        simulations++;
        result = { context, value: { err: state === "reject-simulation" ? "synthetic refusal" : null } };
        break;
      case "sendTransaction": {
        const txId = checkSigned(params[0]);
        if (!simulations) throw new Error("The deposit was not simulated");
        if (receipt && receipt.txId !== txId) throw new Error("The retry changed the deposit signature");
        receipt = { txId, transaction: params[0] };
        attempts++;
        if (state === "lost-response") throw new Error("Synthetic deposit response lost");
        result = txId;
        break;
      }
      case "getTransaction":
        if (params[1].commitment !== "finalized" || params[1].maxSupportedTransactionVersion !== 1) {
          throw new Error("Expected finalized versioned transaction evidence");
        }
        result = receipt?.txId === params[0] && ["wrong-receipt", "finalized", "indexed"].includes(state) ? {
          slot, meta: { err: null, fee },
          transaction: [state === "wrong-receipt" ? "AA==" : receipt.transaction, "base64"],
        } : null;
        break;
      case "getSignatureStatuses":
        result = { context, value: [receipt?.txId === params[0][0] && state === "accepted" && attempts >= 2
          ? { slot, confirmationStatus: "processed", err: null } : null] };
        break;
      default: throw new Error("Unexpected synthetic deposit RPC method");
    }
    return JSON.stringify({ jsonrpc: "2.0", id, result });
  }

  function setMode(value) {
    state = value;
    if (value === "wrong-note") scan.addDeposit({
      signature: base58("bd".repeat(64)), slot: slot - 1, amount: Number(config.amount),
    });
    if (value === "indexed") scan.addDeposit({
      signature: receipt.txId, slot, amount: Number(config.amount),
    });
  }

  return { bind, request, setMode, attempts: () => attempts };
}
