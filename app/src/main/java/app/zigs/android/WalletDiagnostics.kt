package app.zigs.android

internal data class DiagnosticFact(val label: String, val value: String)

internal fun walletDiagnosticFacts(page: WalletPage, androidApi: Int): List<DiagnosticFact> = buildList {
    add(DiagnosticFact("Android API", androidApi.toString()))
    add(DiagnosticFact("Device protection", when (page.protection) {
        DeviceProtection.Unprotected -> "Off"
        DeviceProtection.Locked -> "Locked"
        DeviceProtection.Unlocked -> "Unlocked"
    }))
    if (!page.started || page.protection == DeviceProtection.Locked) return@buildList
    add(DiagnosticFact("Network", page.rules.network.label))
    add(DiagnosticFact("Approval rule", "${page.rules.approvals} of ${page.rules.devices} devices"))
    add(DiagnosticFact("Devices joined", page.setup.joined.toString()))
    val walletReady = page.setup.wallet != null && page.address != null && page.connectionError == null
    add(DiagnosticFact("Wallet address check", if (walletReady) "Verified" else "Waiting for verification"))
    add(DiagnosticFact("Zcash sync", zcashSyncFact(page)))
    add(DiagnosticFact("Solana account", solanaAccountFact(page)))
    add(DiagnosticFact("Incoming Zcash memos", page.incomingMemoScope.label))
    if (page.zcashHistoryCurrent && page.connectionError == null) {
        add(DiagnosticFact("Zcash payments waiting for your approval", page.payments.count { it.canApprove }.toString()))
    }
    if (page.solanaHistoryRead && page.connectionError == null) {
        add(DiagnosticFact("Public Solana payments waiting for your approval",
            page.solanaPayments.count { it.needsApproval }.toString()))
    }
    page.security?.local?.get(BackupChain.Zcash)?.let {
        add(DiagnosticFact("This device’s Zcash recovery file", backupFact(it)))
    }
    page.security?.local?.get(BackupChain.Solana)?.let {
        add(DiagnosticFact("This device’s Solana recovery file", backupFact(it)))
    }
}

private fun zcashSyncFact(page: WalletPage): String = when {
    page.fileSetup != null -> "Offline setup"
    page.connectionError != null -> "Unavailable"
    page.zcashHistoryCurrent -> page.balance?.whole("height")?.takeIf { it > 0 }?.let { "Synced to block $it" } ?: "Synced"
    page.balance != null -> "Catching up"
    else -> "Waiting for sync"
}

private fun solanaAccountFact(page: WalletPage): String = when {
    page.connectionError != null -> "Unavailable"
    page.privateSolana?.privateIdentity != null || page.fileSetup?.solana?.privateIdentity != null -> "Private address verified"
    page.publicSolana?.identity != null -> "Public address verified"
    page.publicSolana != null || page.privateSolana != null -> "Waiting for verification"
    page.solanaNotConfigured -> "Not added"
    else -> "Not read yet"
}

internal fun walletDiagnosticReport(facts: List<DiagnosticFact>): String = buildString {
    appendLine("Zigs diagnostics")
    appendLine("Made on this Android device. Zigs sends nothing.")
    for (fact in facts) {
        appendLine("${fact.label}: ${fact.value}")
    }
}.trimEnd()

private fun backupFact(progress: BackupProgress): String = when (progress) {
    BackupProgress.Missing -> "Needs a check"
    BackupProgress.Saved -> "Saved"
    BackupProgress.Checked -> "Checked"
}
