import { createHash, generateKeyPairSync, sign } from "node:crypto";
import { nearBase58, nearSignedPayload } from "../../../web/near-quote-signature.js";
import { CLUSTERS } from "../../../web/sol/clusters.js";

const assets = {
  zec: "nep141:zec.omft.near", sol: "nep141:sol.omft.near",
  usdc: "nep141:sol-5ce3bf3a31af18be40ba30f721101b4341690186.omft.near",
};
const routes = {
  "/near/swap-zec": ["zec", "sol"], "/near/swap-sol-group": ["sol", "zec"],
  "/near/swap-sol-usdc": ["sol", "usdc"],
};
const sol = byte => nearBase58(Buffer.alloc(32, byte));
const digest = value => createHash("sha256").update(value).digest();
function zec(byte) {
  const body = Buffer.concat([Buffer.from([0x1c, 0xbd]), Buffer.alloc(20, byte)]);
  return nearBase58(Buffer.concat([body, digest(digest(body)).subarray(0, 4)]));
}
const unified = "u1ddnjsdcpm36r6aq79n3s68shjweksnmwtdltrh046s8m6xcws9ygyawalxx8n6hg6vegk0wh8zjnafxgh6"
  + "msppjsljvyt0ynece3lvm0";

export function liveSwapFixture() {
  const key = generateKeyPairSync("ed25519");
  const publicKey = nearBase58(key.publicKey.export({ type: "spki", format: "der" }).subarray(-32));
  const solDeposit = () => nearBase58(generateKeyPairSync("ed25519").publicKey
    .export({ type: "spki", format: "der" }).subarray(-32));
  const zecRouteDeposit = solDeposit();
  const usdcRouteDeposit = solDeposit();
  const held = new Map();
  const payoutSignatures = [nearBase58(Buffer.alloc(64, 81)), nearBase58(Buffer.alloc(64, 82))];
  let mode = "ready";
  let payoutMode = "ready";
  let deposit;
  function signQuote(quote) {
    const data = nearBase58(digest(nearSignedPayload(quote)));
    quote.signature = "ed25519:" + nearBase58(sign(null, Buffer.from(data), key.privateKey));
    return quote;
  }
  function open(ask) {
    const from = ask.originAsset === assets.zec ? "zec" : "sol";
    const to = Object.keys(assets).find(asset => assets[asset] === ask.destinationAsset);
    const depositAddress = from === "zec" ? zec(88) : (to === "usdc" ? usdcRouteDeposit : zecRouteDeposit);
    const quote = { depositAddress, amountIn: ask.amount, amountOut: "133000000", minAmountOut: "131670000",
      timeEstimate: 135, deadline: ask.deadline, amountOutUsd: "1.5", refundFee: "105", withdrawFee: "128" };
    const quoteRequest = { ...ask, depositMode: "SIMPLE", quoteWaitingTimeMs: 2000, referral: "demo/fixture" };
    if (mode === "foreign-fee") quoteRequest.appFees = [{ fee: 100, recipient: "fixture" }];
    const timestamp = new Date(Date.now() - (mode === "stale" ? 700_000 : 0)).toISOString();
    const result = signQuote({ quoteRequest, quote, timestamp });
    if (mode === "tampered") result.quote.amountOut = "133000001";
    held.set(depositAddress, result);
    return result;
  }
  function status(depositAddress) {
    const saved = held.get(depositAddress);
    if (!saved) return Response.json({}, { status: 404 });
    const quoteResponse = structuredClone(saved);
    if (mode === "status-substituted") {
      quoteResponse.quote.minAmountOut = "131670001";
      signQuote(quoteResponse);
    }
    if (mode === "status-wrong-payout") {
      quoteResponse.quoteRequest.recipient = sol(74);
      signQuote(quoteResponse);
    }
    const linked = deposit?.address === depositAddress ? deposit : null;
    return Response.json({ quoteResponse, status: mode === "paid" ? "SUCCESS" : "PENDING_DEPOSIT",
      swapDetails: mode === "paid" ? {
        originChainTxHashes: [{ hash: linked?.txId ?? "ab".repeat(32) }],
        destinationChainTxHashes: (linked?.destinationTxs ?? (linked ? payoutSignatures : ["cd".repeat(32)]))
          .map(hash => ({ hash })),
      } : {} });
  }
  function payoutRpc(raw) {
    const { id, method, params } = JSON.parse(raw);
    const reply = result => ({ jsonrpc: "2.0", id, result });
    if (method === "getGenesisHash") return reply(CLUSTERS[payoutMode === "wrong-network" ? "devnet" : "mainnet"].genesis);
    const index = payoutSignatures.indexOf(params[0]);
    if (method !== "getTransaction" || index < 0 || params[1]?.commitment !== "finalized" ||
      params[1]?.encoding !== "jsonParsed" || !deposit) throw new Error("Unexpected synthetic payout read");
    if (payoutMode === "lagged" && index === 1) return reply(null);
    const saved = held.get(deposit.address);
    const recipient = payoutMode === "wrong-recipient" ? sol(75) : saved.quoteRequest.recipient;
    const lamports = payoutMode === "below-minimum" ? 11_000_000 : [100_000_000, 32_000_000][index];
    const meta = { err: null, preBalances: [1_000_000_000, 10_000_000],
      postBalances: [1_000_000_000 - lamports, 10_000_000 + lamports] };
    if (saved.quoteRequest.destinationAsset === assets.usdc) {
      const token = (owner, amount) => ({ accountIndex: 1, owner,
        mint: payoutMode === "wrong-mint" ? sol(70) : "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v",
        programId: "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA", uiTokenAmount: { amount: String(amount), decimals: 6 } });
      meta.preTokenBalances = [token(payoutMode === "changed-owner" ? sol(77) : recipient, 100000)];
      meta.postTokenBalances = [token(recipient, 100000 + lamports)];
    }
    return reply({ slot: 900 + index, blockTime: Math.floor(Date.now() / 1000), transaction: {
      signatures: [payoutMode === "wrong-signature" ? nearBase58(Buffer.alloc(64, 83)) : params[0]],
      message: { accountKeys: [{ pubkey: sol(76) },
        { pubkey: recipient, source: index ? "lookupTable" : "transaction" }] },
    }, meta });
  }
  function directQuote(path, raw) {
    const pair = routes[path];
    if (!pair) return null;
    const [from, to] = pair;
    const ask = JSON.parse(raw);
    const request = { ...ask, dry: false, swapType: "EXACT_INPUT", slippageTolerance: ask.slippageBps,
      originAsset: assets[from], destinationAsset: assets[to], depositType: "ORIGIN_CHAIN",
      recipientType: "DESTINATION_CHAIN", refundType: "ORIGIN_CHAIN",
      deadline: new Date(Date.now() + 6 * 3_600_000).toISOString() };
    const signedQuote = open(request);
    const { depositAddress, deadline, amountIn, amountOut, minAmountOut } = signedQuote.quote;
    return { signedQuote, depositAddress, deadline, amountIn, minAmountOut,
      amountOut: mode === "flattened" ? "133000002" : amountOut,
      recipient: ask.recipient, refundTo: ask.refundTo, confidentiality: ask.confidentiality };
  }
  return {
    open, status, directQuote, payoutRpc,
    info: { publicKey, recipients: { zec: unified, sol: sol(71), usdc: sol(72) },
      refunds: { zec: zec(11), sol: sol(73) } },
    setMode(value) { mode = value; },
    setPayoutMode(value) { payoutMode = value; },
    attach(value) { deposit = value; },
  };
}
