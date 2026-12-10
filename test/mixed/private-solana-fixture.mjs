import { createPrivateKey, createPublicKey, sign, verify } from "node:crypto";
import { readFileSync } from "node:fs";
import { spawnSync } from "node:child_process";
import * as Z from "../../../web/pkg/zigs_engine.js";
import * as W from "../../../web/sol/wasm/sol_wasm.js";
import { agreement, reactCeremony } from "../../../web/sol/ceremony.js";
import { CLUSTERS } from "../../../web/sol/clusters.js";
import { base58, filterSol, keyOfBase58 } from "../../../web/sol/docs.js";
import { chainHex, decodeIntent, intentHex, paymentHex, pinsHex, readVerdict, snapshotHex } from "../../../web/sol/intent.js";
import { provesLocally } from "../../../web/sol/localprove.js";
import { readSolSession, signPart } from "../../../web/sol/sessions.js";
import { readDeviceBackup } from "../../../web/device-backup.js";

const loader = "BPFLoaderUpgradeab1e11111111111111111111111";
const spki = Buffer.from("302a300506032b6570032100", "hex");
const encode = JSON.stringify;
const bytes = hex => Uint8Array.from(Buffer.from(hex, "hex"));

export function privateSolanaFixture(network, paymentBinary) {
  const cluster = network === "mainnet" ? "mainnet" : "devnet";
  const peers = new Map();
  const payments = new Map();
  let observed;
  let nativeDraft;
  let submittedDraft;
  let execution;
  let publicTarget;
  let paymentState = "ready";
  let initialized = false;
  const initialize = () => {
    if (initialized) return;
    Z.initSync({ module: readFileSync(new URL("../../../web/pkg/zigs_engine_bg.wasm", import.meta.url)) });
    W.initSync({ module: readFileSync(new URL("../../../web/sol/wasm/sol_wasm_bg.wasm", import.meta.url)) });
    initialized = true;
  };

  function signAsPeer(group, held, path, by, fields) {
    const key = createPrivateKey({ key: Buffer.from(held.signSk, "base64"), format: "der", type: "pkcs8" });
    const payload = Buffer.from(Z.docPayload(group, path, by, encode(fields)));
    return { ...fields, by, sig: sign(null, payload, key).toString("base64") };
  }

  async function step({ group, safety, seats, records, peer }) {
    initialize();
    const wallet = { ...JSON.parse(W.sol_pool_wallet(cluster)), cluster, mode: "pool" };
    // The test has already checked the peer's Zcash share. Its bytes stay on the phone.
    const held = peers.get(group) ?? { ...peer, keyPackage: true };
    peers.set(group, held);
    const raw = {};
    for (const [path, value] of Object.entries(records)) {
      const [collection, id] = path.split("/");
      if (id) (raw[collection] ??= {})[id] = value;
    }
    const payload = (path, by, fields) => Buffer.from(Z.docPayload(group, path, by, encode(fields)));
    const check = (path, by, signature, fields, need) => {
      if (by !== need || !seats[by]) return "no";
      const key = createPublicKey({
        key: Buffer.concat([spki, Buffer.from(seats[by].signPk, "hex")]), format: "der", type: "spki",
      });
      return verify(null, payload(path, by, fields), key, Buffer.from(signature, "base64")) ? "yes" : "no";
    };
    const filtered = filterSol(raw, check, () => {});
    if (filtered.bad) throw new Error("The web refused a ceremony signature");
    const writes = {};
    const work = [];
    const base = "groups/" + group;
    const host = {
      Z, state: { gid: group, g: { n: 2, t: 2 }, seats }, groupVersion: () => 3,
      localSeats: () => [2], seatIds: () => [1, 2], canWriteAs: i => i === 2,
      network: () => network, netConfirmed: () => network,
      solMode: () => network === "mainnet" ? "private" : null,
      seatCheck: () => true, safetyNo: () => safety, confirmedNo: () => safety,
      log() {}, showBanner() {}, takeStored() {}, sec: () => held,
      putSec: async (_g, _i, patch) => (Object.assign(held, patch), true),
      exclusive: (_key, fn) => fn(), once: (_key, fn) => work.push(fn()),
      signedDoc: async (_g, path, by, fields) => signAsPeer(group, held, path, by, fields),
      sdb: { doc: path => ({
        acquire: async () => ({ acquired: true }),
        set: async value => { writes[path.slice(base.length + 1)] = value; },
      }) },
    };
    const c = { ...filtered, W, host, gid: group, base, wallet, loaded: { solstart: true, solfee: true } };
    reactCeremony(c);
    await Promise.all(work);
    const result = agreement(c);
    const done = result.state === "agree" ? result.done : null;
    const address = done?.pdaAddress && (cluster === "mainnet" ? "solana-mainnet:" + done.pdaAddress : done.pdaAddress);
    const phase = held.sol?.doneSent ? "done" : held.sol?.keyPackage ? "share" :
      held.sol?.r2secret ? "round 2" : held.sol?.r1secret ? "round 1" : "waiting";
    return { writes, address, phase, localProving: provesLocally(c) };
  }

  function paymentRpc(raw, fromScan) {
    const { id, method, params } = JSON.parse(raw.toString());
    const response = result => encode({ jsonrpc: "2.0", id, result });
    const envelope = value => ({ context: { slot: 38 }, value });
    if (method === "getBalance") {
      const observed = execution?.submissions === 1 && paymentState === "execution-finalized" && params[0] === publicTarget
        ? decodeIntent(execution.entry.fields.intent) : null;
      return response(envelope(observed?.kind === "withdraw" ? Number(observed.amount) : 0));
    }
    if (method === "getFeeForMessage") return response(envelope(5_000));
    if (method === "getMinimumBalanceForRentExemption") return response(900_000);
    if (method === "getBlockHeight") return response(100);
    if (method === "getMultipleAccounts" && params[0][0] &&
        [nativeDraft?.payer, execution?.payer].includes(params[0][0])) {
      if (paymentState === "execution-unfunded") return response(envelope([null]));
      return response(envelope([{ owner: "11111111111111111111111111111111",
        data: ["", "base64"], executable: false, lamports: 10_000_000 }]));
    }
    if (method === "getMultipleAccounts" ||
        (method === "getAccountInfo" && params[0] === "CMV9fRyA66cwi1ce4bynyXR9zDU7f99gXZWCUNesp8xr")) {
      return rpc(raw, "ready");
    }
    if (method === "getLatestBlockhash") {
      return response(envelope({ blockhash: "11111111111111111111111111111112", lastValidBlockHeight: 140 }));
    }
    if (method === "simulateTransaction" && nativeDraft?.transaction === params[0]) {
      return response(envelope({ err: null }));
    }
    if (method === "simulateTransaction" && execution) {
      const wire = Buffer.from(params[0], "base64");
      const message = wire.subarray(0, -64);
      const feeSignature = wire.subarray(-64).toString("hex");
      const blockhash = keyOfBase58("11111111111111111111111111111112");
      const { fields, pins, snapshot } = execution.entry;
      const withdrawal = fields.intent.startsWith("0a");
      const intent = bytes(intentHex("execute", { expiry: fields.expiry,
        rentRecipient: fields.body.slice(144, 208), signature: execution.signature, blockhash,
        recipient: withdrawal ? keyOfBase58(publicTarget) : undefined }));
      const verdict = W.check_message(message, intent, pins, snapshot, BigInt(Math.floor(Date.now() / 1000)));
      if (!verdict.startsWith("accepted") ||
          !W.sol_fee_verify(execution.payerKey ?? nativeDraft.payerKey, message, feeSignature)) {
        throw new Error("The web refused the Android execution: " + verdict);
      }
      execution.wire = params[0];
      execution.txId = base58(feeSignature);
      execution.simulations++;
      return response(envelope({ err: paymentState === "execution-refused" ? "Synthetic rejection" : null }));
    }
    if (method === "sendTransaction" && nativeDraft?.transaction === params[0]) {
      if (submittedDraft) throw new Error("Android submitted the proposal twice");
      submittedDraft = nativeDraft;
      throw new Error("Synthetic proposal creation response lost");
    }
    if (method === "sendTransaction" && execution?.wire === params[0]) {
      if (execution.submissions++) throw new Error("Android submitted the execution twice");
      throw new Error("Synthetic execution response lost");
    }
    if (method === "getSignaturesForAddress" && execution && params[0] === base58(execution.entry.fields.account)) {
      if (params[1]?.commitment !== "finalized" || params[1]?.limit !== 16) {
        throw new Error("The native recovery lookup must use bounded finalized proposal history");
      }
      const history = submittedDraft ? [{ signature: submittedDraft.txId, slot: 38, err: null }] : [];
      if (execution.submissions && paymentState === "execution-finalized") {
        history.push({ signature: execution.txId, slot: 44, err: null });
      }
      return response(history);
    }
    if (method === "getTransaction" && execution?.submissions && execution.txId === params[0]) {
      if (paymentState === "execution-pending") return response(null);
      if (params[1]?.encoding === "jsonParsed") return response(parsedSwapDeposit());
      const slot = paymentState === "execution-wrong-slot" ? 45 : 44;
      return response({ slot, blockTime: Math.floor(Date.now() / 1000), meta: { err: null }, transaction: [
        paymentState === "execution-substituted" ? "AAAA" : execution.wire, "base64",
      ] });
    }
    if (method === "getTransaction" && submittedDraft?.txId === params[0]) {
      if (paymentState === "creation-pending") return response(null);
      return response({ slot: 38, blockTime: Math.floor(Date.now() / 1000), meta: { err: null }, transaction: [
        paymentState === "creation-substituted" ? "AAAA" : submittedDraft.transaction, "base64",
      ] });
    }
    const address = params[0];
    if (method === "getAccountInfo" && execution?.submissions && address === base58(execution.entry.fields.account) &&
        ["execution-history-creation-only", "execution-finalized"].includes(paymentState)) return response(envelope(null));
    if (method === "getAccountInfo" && publicTarget === address) return response(envelope(null));
    if (method === "getAccountInfo" && submittedDraft?.address === address) {
      return response(envelope({ owner: observed.owner,
        data: [Buffer.from(submittedDraft.accountData, "hex").toString("base64"), "base64"],
        executable: false, lamports: 900_000 }));
    }
    if (method !== "getAccountInfo" || !observed || ![observed.key, observed.tree].includes(address)) {
      return fromScan(raw);
    }
    const header = Buffer.alloc(16);
    header[0] = 1;
    header.writeBigUInt64LE(BigInt(observed.fee), 8);
    const value = address === observed.tree
      ? { owner: observed.pool, data: [header.toString("base64"), "base64"] }
      : { owner: observed.owner, data: [observed.data, "base64"] };
    if (address === observed.tree && params[1].dataSlice?.length !== header.length) {
      throw new Error("The client read an unexpected tree layout");
    }
    if (paymentState === "wrong-owner" && address === observed.key) value.owner = observed.pool;
    return encode({ jsonrpc: "2.0", id, result: { context: { slot: 38 },
      value: { ...value, executable: false, lamports: 1 } } });
  }

  function parsedSwapDeposit() {
    const { fields } = execution.entry;
    const intent = decodeIntent(fields.intent);
    if (intent?.kind !== "withdraw") throw new Error("Expected a swap withdrawal");
    const sysvar = "Sysvar1nstructions1111111111111111111111111";
    const proposal = paymentState === "execution-wrong-proposal" ? base58("19".repeat(32)) : base58(fields.account);
    const keys = [nativeDraft.payer, proposal, base58("21".repeat(32)), base58("22".repeat(32)),
      base58(fields.body.slice(144, 208)), sysvar, publicTarget];
    const before = [10_000_000, 900_000, 1, 0, 900_000, 1, 0];
    const after = [9_995_000, 0, 1, 0, 1_800_000, 1, Number(intent.amount)];
    return { slot: 44, blockTime: Math.floor(Date.now() / 1000), transaction: {
      signatures: [execution.txId], message: { accountKeys: keys.map(pubkey => ({ pubkey })),
        instructions: [{ programId: observed.owner, accounts: keys, data: base58("01a0b0c0") }] },
    }, meta: { err: null, preBalances: before, postBalances: after } };
  }

  function buildPayment(sol, payer, now) {
    const run = spawnSync(paymentBinary, { encoding: "utf8", input: encode({
      label: sol.cluster, seed: sol.solSeed, group: sol.groupKey, payer, now,
    }) });
    if (run.status !== 0) throw new Error("Could not build the isolated private payment.");
    observed = JSON.parse(run.stdout);
    paymentState = "ready";
    return observed;
  }

  function checkNativeDraft(sol, fields, transaction, payer, accountData) {
    const own = JSON.parse(W.sol_roles(sol.solSeed, sol.groupKey));
    const pda = JSON.parse(W.sol_pda_roles(sol.cluster, sol.solSeed, sol.groupKey));
    const pins = privatePins(sol, payer, own, pda);
    const snapshot = bytes(snapshotHex({ ...own, nullifier_secret: pda.nullifier_secret }, {
      fee: observed.fee,
      inputs: [{ mint: "00".repeat(32), amount: 1_250_000_000, blinding: "1e".repeat(32) }],
    }));
    const request = bytes(paymentHex(fields.intent, fields));
    const recipientRead = fields.intent.startsWith("0a") ? { account: null, rentMin: 900_000 } : null;
    const checked = W.check_payment(request, pins, snapshot, bytes(chainHex(null, recipientRead)),
      BigInt(Math.floor(Date.now() / 1000)));
    if (!checked.startsWith("accepted")) throw new Error("The web refused the Android draft: " + checked);
    const result = readVerdict(checked);
    if (result.proposal !== fields.account || result.body !== fields.body) {
      throw new Error("The web rebuilt another proposal account");
    }
    const wire = Buffer.from(transaction, "base64");
    const sig = wire.subarray(-64).toString("hex");
    if (!W.sol_fee_verify(payer, wire.subarray(0, -64), sig)) throw new Error("The web refused the creation signature");
    if (base58(sig) !== fields.createTx || !accountData.startsWith("01") || accountData.slice(4) !== fields.body) {
      throw new Error("The proposed test account does not match the transaction");
    }
    nativeDraft = { transaction, accountData, address: base58(fields.account), payer: base58(payer),
      payerKey: payer, txId: fields.createTx, proposal: request, pins, snapshot, digest: result.digest };
    submittedDraft = null;
    paymentState = "creation-pending";
    return { digest: result.digest, amount: (result.paid[0]?.amount ?? result.withdrawn).toString() };
  }

  function privatePins(sol, payer, own, pda) {
    return bytes(pinsHex({ ...sol, pdaNullifierPk: pda.nullifier_pk,
      nullifierPk: own.nullifier_pk, viewingPk: own.viewing_pk }, payer, CLUSTERS[cluster].genesis));
  }

  function nativeSingleApproval({ group, id, scope, publication, seatKeys, commit, share, feeRecord, packageKey, executor, payer }) {
    const path = "solsessions/" + id;
    const verifySeat = (relative, by, sig, fields) => {
      const raw = seatKeys[by];
      if (!/^[0-9a-f]{64}$/.test(raw ?? "") || typeof sig !== "string") return false;
      const key = createPublicKey({ key: Buffer.concat([spki, Buffer.from(raw, "hex")]),
        format: "der", type: "spki" });
      return verify(null, Buffer.from(Z.docPayload(group, relative, by, encode(fields))),
        key, Buffer.from(sig, "base64"));
    };
    const read = readSolSession(id, publication, (_part, by, sig, fields) =>
      verifySeat(path, by, sig, fields) ? "yes" : "no");
    const session = read.ss;
    if (session?.by !== 1 || session.createTx !== nativeDraft?.txId || !session.signature
        || session.signers?.length !== 1 || session.signers[0] !== executor) {
      throw new Error("The web refused the one-approval proposal records.");
    }
    const digest = W.sol_approval_digest(scope.label, session.account, session.body);
    const { by, sig, ...fee } = feeRecord;
    if (by !== executor || fee.cluster !== scope.label || fee.key !== payer ||
        !verifySeat("solfee/" + executor, by, sig, fee)) {
      throw new Error("The executing device's fee account was not verified.");
    }
    for (const [collection, row] of [["commits", commit], ["shares", share]]) {
      const { by, sig, ...fields } = row;
      if (by !== executor || fields.digest !== digest || !verifySeat(path + "/" + collection + "/" + by, by, sig, fields)) {
        throw new Error("The web refused a signed approval record.");
      }
    }
    const commitments = { [executor]: commit.commitments };
    const shares = { [executor]: share.share };
    const aggregate = W.sol_aggregate(bytes(digest), encode(packageKey), encode(commitments), encode(shares));
    if (session.package !== encode(commitments) || session.digest !== digest || aggregate !== session.signature) {
      throw new Error("The web assembled a different one-approval signature.");
    }
    const chain = bytes(chainHex({ account: { owner: keyOfBase58(observed.owner), data: nativeDraft.accountData } }));
    if (!W.check_payment(nativeDraft.proposal, nativeDraft.pins, nativeDraft.snapshot, chain,
      BigInt(Math.floor(Date.now() / 1000))).startsWith("accepted")) {
      throw new Error("The web refused the confirmed one-approval proposal.");
    }
    const sol = { cluster: scope.label, solSeed: scope.seed, groupKey: scope.group };
    const own = JSON.parse(W.sol_roles(scope.seed, scope.group));
    const pda = JSON.parse(W.sol_pda_roles(scope.label, scope.seed, scope.group));
    const pins = privatePins(sol, payer, own, pda);
    execution = { entry: { fields: session, pins, snapshot: nativeDraft.snapshot }, signature: aggregate,
      payer: base58(payer), payerKey: payer, simulations: 0, submissions: 0 };
    paymentState = "execution-pending";
    return { digest };
  }

  function nativeRulePayment(request) {
    initialize();
    if (request.action === "verify-one-approval") return nativeSingleApproval(request);
    return pairedPayment(request);
  }

  function pairedPayment({ action, group, id, scope, payer, publication, signerKey,
    commitments, shares, packageKey, fields, transaction, accountData }) {
    initialize();
    const sol = { cluster: scope.label, solSeed: scope.seed, groupKey: scope.group };
    if (action === "propose") {
      const fixture = buildPayment(sol, payer, Math.floor(Date.now() / 1000));
      return fixture.fields;
    }
    if (action === "draft-target") {
      buildPayment(sol, payer, Math.floor(Date.now() / 1000));
      const { address } = JSON.parse(W.sol_roles("35".repeat(32), "22".repeat(32)));
      return { recipient: (cluster === "mainnet" ? "solana-mainnet:" : "") + address };
    }
    if (action === "check-native-draft") return checkNativeDraft(sol, fields, transaction, payer, accountData);
    if (action === "execution-status") return { simulations: execution.simulations, submissions: execution.submissions };
    if (action !== "verify") throw new Error("Unknown paired payment action");
    const path = "solsessions/" + id;
    const key = createPublicKey({ key: Buffer.concat([spki, Buffer.from(signerKey, "hex")]),
      format: "der", type: "spki" });
    const read = readSolSession(id, publication, (_part, by, sig, part) => {
      const payload = Buffer.from(Z.docPayload(group, path, by, encode(part)));
      return by === 1 && verify(null, payload, key, Buffer.from(sig, "base64")) ? "yes" : "no";
    });
    const accountMatches = nativeDraft
      ? nativeDraft.txId === read.ss?.createTx && nativeDraft.address === base58(read.ss.account)
      : observed.fields.account === read.ss?.account;
    if (!read.ss || !accountMatches || !read.ss.signature) {
      throw new Error("The web refused the paired payment records.");
    }
    const digest = W.sol_approval_digest(scope.label, read.ss.account, read.ss.body);
    const aggregate = W.sol_aggregate(bytes(digest), encode(packageKey), encode(commitments), encode(shares));
    if (aggregate !== read.ss.signature) throw new Error("The web assembled a different paired signature.");
    if (nativeDraft) {
      const chain = bytes(chainHex({ account: {
        owner: keyOfBase58(observed.owner), data: nativeDraft.accountData,
      } }));
      if (!W.check_payment(nativeDraft.proposal, nativeDraft.pins, nativeDraft.snapshot, chain,
        BigInt(Math.floor(Date.now() / 1000))).startsWith("accepted")) {
        throw new Error("The web refused the confirmed paired proposal.");
      }
      execution = { entry: { fields: read.ss, pins: nativeDraft.pins, snapshot: nativeDraft.snapshot },
        signature: aggregate, simulations: 0, submissions: 0 };
      paymentState = "execution-pending";
    }
    return { digest };
  }

  async function payment({ group, id, action, commitment, share, duplicateId, fields, transaction, payer,
    accountData, publication, signerKey, signature, target }) {
    const held = peers.get(group);
    const sol = held.sol;
    const path = "solsessions/" + id;
    const signed = (relative, fields) => signAsPeer(group, held, relative, 2, fields);
    const part = async (name, fields, relative = path) => ({ ...fields,
      ...await signPart(name, fields, body => signed(relative, body)) });
    if (action === "draft-target") {
      const { address } = JSON.parse(W.sol_roles("35".repeat(32), "22".repeat(32)));
      publicTarget = target ?? base58(sol.groupKey);
      return { recipient: (cluster === "mainnet" ? "solana-mainnet:" : "") + address, publicRecipient: publicTarget };
    }
    if (action === "check-native-draft") return checkNativeDraft(sol, fields, transaction, payer, accountData);
    if (action === "accept-native-proposal") {
      const key = createPublicKey({ key: Buffer.concat([spki, Buffer.from(signerKey, "hex")]),
        format: "der", type: "spki" });
      const read = readSolSession(id, publication, (_part, by, sig, fields) => {
        const payload = Buffer.from(Z.docPayload(group, path, by, encode(fields)));
        return by === 1 && verify(null, payload, key, Buffer.from(sig, "base64")) ? "yes" : "no";
      });
      if (!read.ss || read.ss.createTx !== nativeDraft.txId) throw new Error("The web refused the signed proposal");
      const readRecipient = read.ss.intent.startsWith("0a") ? { account: null, rentMin: 900_000 } : null;
      const chain = bytes(chainHex({ account: { owner: keyOfBase58(observed.owner), data: nativeDraft.accountData } },
        readRecipient));
      const { proposal, pins, snapshot, digest } = nativeDraft;
      const checked = W.check_payment(proposal, pins, snapshot, chain, BigInt(Math.floor(Date.now() / 1000)));
      if (!checked.startsWith("accepted")) throw new Error("The web refused the confirmed Android proposal");
      const nonce = JSON.parse(W.sol_nonces(encode(sol.keyPackage), digest));
      payments.set(id, { group, fields: read.ss, digest, nonce, proposal, pins, snapshot, chain });
      return { digest, swap: read.ss.swap,
        commit: signed(path + "/commits/2", { digest, commitments: nonce.commitments, at: Date.now() }) };
    }
    if (action === "propose") {
      const now = Math.floor(Date.now() / 1000);
      const payer = JSON.parse(W.sol_fee_key(encode(sol.keyPackage))).public;
      const fixture = buildPayment(sol, payer, now);
      const fields = fixture.fields;
      const digest = W.sol_approval_digest(sol.cluster, fields.account, fields.body);
      const own = JSON.parse(W.sol_roles(sol.solSeed, sol.groupKey));
      const pda = JSON.parse(W.sol_pda_roles(sol.cluster, sol.solSeed, sol.groupKey));
      const pins = bytes(pinsHex({ ...sol, pdaNullifierPk: pda.nullifier_pk,
        nullifierPk: own.nullifier_pk, viewingPk: own.viewing_pk }, payer, CLUSTERS[cluster].genesis));
      const snapshot = bytes(snapshotHex({ ...own, nullifier_secret: pda.nullifier_secret }, {
        fee: fixture.fee,
        inputs: [{ mint: "00".repeat(32), amount: 1_250_000_000, blinding: "1e".repeat(32) }],
      }));
      const chain = bytes(chainHex({ account: { owner: keyOfBase58(fixture.owner),
        data: Buffer.from(fixture.data, "base64").toString("hex") } }));
      const proposal = bytes(paymentHex(fields.intent, fields));
      if (!W.check_payment(proposal, pins, snapshot, chain, BigInt(now)).startsWith("accepted")) {
        throw new Error("The web refused the isolated private payment");
      }
      const nonce = JSON.parse(W.sol_nonces(encode(sol.keyPackage), digest));
      payments.set(id, { group, fields, digest, nonce, proposal, pins, snapshot, chain });
      return { withProposal: await part("proposal", fields), digest,
        withCommitment: signed(path + "/commits/2", { digest, commitments: nonce.commitments, at: Date.now() }) };
    }
    const entry = payments.get(id);
    if (entry.group !== group) throw new Error("Wrong fixture group");
    if (action === "enable-execution") {
      execution = { entry, signature, simulations: 0, submissions: 0 };
      paymentState = "execution-pending";
      return { ready: true };
    }
    if (action === "execution-status") {
      return { simulations: execution.simulations, submissions: execution.submissions };
    }
    if (action === "duplicate") return {
      withProposal: await part("proposal", entry.fields, "solsessions/" + duplicateId),
    };
    if (action === "wrong-package") return { withPackage: await part("package", {
      package: encode({ 1: entry.nonce.commitments, 2: entry.nonce.commitments }),
      signers: [1, 2], digest: entry.digest,
    }) };
    if (action === "package") {
      const commits = { 1: commitment, 2: entry.nonce.commitments };
      entry.packet = commits;
      const round = { cluster: sol.cluster, keyPackage: sol.keyPackage, nonces: entry.nonce.nonces,
        now: Math.floor(Date.now() / 1000), commitments: commits };
      const made = JSON.parse(W.sol_approval_share(entry.proposal, entry.pins, entry.snapshot, entry.chain,
        encode(round)));
      entry.peerShare = made.share;
      return { withPackage: await part("package", { package: encode(commits), signers: [1, 2], digest: entry.digest }),
        withPeerShare: signed(path + "/shares/2", { ...made, at: Date.now() }) };
    }
    if (action === "aggregate") {
      const signature = W.sol_aggregate(bytes(entry.digest), encode(sol.publicKeyPackage),
        encode(entry.packet), encode({ 1: share, 2: entry.peerShare }));
      return { withSignature: await part("signed", { signature }) };
    }
    throw new Error("Unknown synthetic payment action");
  }

  function rpc(raw, state) {
    initialize();
    const { id, method, params } = JSON.parse(raw.toString());
    const config = CLUSTERS[cluster];
    if (method === "getGenesisHash") return encode({ jsonrpc: "2.0", id,
      result: CLUSTERS[state === "wrong-network" ? (cluster === "mainnet" ? "devnet" : "mainnet") : cluster].genesis });
    const pool = JSON.parse(W.sol_pool_wallet(cluster)).program.split(":")[1];
    if (method === "getAccountInfo" && params[0] === "CMV9fRyA66cwi1ce4bynyXR9zDU7f99gXZWCUNesp8xr" &&
        params[1].dataSlice?.offset === 4 && params[1].dataSlice?.length === 8) {
      const data = Buffer.alloc(8);
      const expected = cluster === "mainnet" ? 467_127_839n : 520_179_383n;
      data.writeBigUInt64LE(expected + (state === "changed-prover" ? 1n : 0n));
      return encode({ jsonrpc: "2.0", id, result: { context: { slot: 1 }, value: {
        executable: false, owner: loader, data: [data.toString("base64"), "base64"], lamports: 1,
      } } });
    }
    if (method !== "getMultipleAccounts" || params[0].join(",") !== [config.program, pool].join(",")) {
      throw new Error("Unexpected private Solana program request");
    }
    const program = { executable: true, owner: loader, data: ["", "base64"], lamports: 1 };
    return encode({ jsonrpc: "2.0", id, result: { context: { slot: 1 }, value: [
      state === "missing" ? null : program, program,
    ] } });
  }

  function checkBackup({ content, passphrase }) {
    initialize();
    const body = readDeviceBackup(JSON.parse(Z.backupOpen(passphrase, content)));
    return { cluster: body.solana.cluster, seat: body.solana.seat, proveLocal: body.solana.proveLocal === true };
  }
  return { step, rpc, checkBackup, payment, pairedPayment, nativeRulePayment, paymentRpc,
    setPaymentState(value) { paymentState = value; } };
}
