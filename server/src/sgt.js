import { getSeekerGenesisTokens } from "@solana-mobile/skr-genesis-token";
import { address, createSolanaRpc } from "@solana/kit";

// Seeker Genesis Tokens exist only on Solana mainnet, whatever network the wallet uses.
// RPC failures throw so an outage is never read as "no Seeker".
export async function seekerMints(env, owner) {
  const rpc = createSolanaRpc(env.SOLANA_MAINNET_RPC_URL);
  const tokens = await getSeekerGenesisTokens(rpc, address(owner));
  return tokens.map((token) => String(token.mint));
}
