// Read-only verification. Inputs are public values from the user's own demo receipt.
const [signature, sender, recipient, amount] = process.argv.slice(2);
if (![signature, sender, recipient].every(v => /^[1-9A-HJ-NP-Za-km-z]+$/.test(v ?? "")) ||
    !/^[1-9][0-9]*$/.test(amount ?? "") || !Number.isSafeInteger(Number(amount))) {
  throw Error("Usage: node scripts/verify-devnet-transfer.mjs SIGNATURE SENDER RECIPIENT LAMPORTS");
}
async function rpc(method, params) {
  const response = await fetch("https://api.devnet.solana.com", {
    method: "POST", headers: { "content-type": "application/json" },
    body: JSON.stringify({ jsonrpc: "2.0", id: 1, method, params }), signal: AbortSignal.timeout(15000),
  });
  if (!response.ok) throw Error("The Devnet RPC is unavailable. Try again later.");
  const body = await response.json();
  if (body.error) throw Error("Devnet could not return the requested record.");
  return body.result;
}
if (await rpc("getGenesisHash", []) !== "EtWTRABZaYq6iMfeYKouRu166VU2xqa1wcaWoxPkrZBG")
  throw Error("Unexpected cluster.");
const tx = await rpc("getTransaction", [signature,
  { commitment: "finalized", encoding: "jsonParsed", maxSupportedTransactionVersion: 0 }]);
if (!tx || !tx.meta || tx.meta.err !== null) throw Error("No successful finalized transaction yet.");
const msg = tx.transaction.message;
const payer = msg.accountKeys[0];
const ix = msg.instructions[0];
const detail = ix?.parsed?.info;
if (tx.transaction.signatures[0] !== signature || !payer.signer || payer.pubkey !== sender ||
    msg.instructions.length !== 1 || ix.program !== "system" ||
    ix.programId !== "11111111111111111111111111111111" || ix.parsed.type !== "transfer" ||
    detail.source !== sender || detail.destination !== recipient || detail.lamports !== Number(amount)) {
  throw Error("The finalized transaction does not match the expected funding transfer.");
}
console.log(`Finalized on Solana Devnet. Transferred ${amount} lamports. Network fee ${tx.meta.fee} lamports.`);
