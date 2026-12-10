package app.zigs.android.seeker

import app.zigs.android.SolanaSetupMode
import app.zigs.android.WalletPage

internal fun WalletPage.fundTargets(): List<FundTarget> = buildList {
    publicSolana?.identity?.address?.let { add(FundTarget("This wallet · Solana", it, SeekerNetwork.Mainnet)) }
    privateSolana?.privateIdentity?.let {
        val network = if (it.mode == SolanaSetupMode.PrivateDevnet) SeekerNetwork.Devnet else SeekerNetwork.Mainnet
        add(FundTarget("This wallet · private Solana fees", it.feeAddress, network))
    }
}
