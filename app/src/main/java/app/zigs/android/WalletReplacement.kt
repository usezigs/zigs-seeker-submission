package app.zigs.android

import org.json.JSONArray
import org.json.JSONObject

internal data class WalletReplacement(val id: String, val name: String?, val checkedAddress: String?)
internal data class PendingWalletReplacement(val id: String, val name: String)

internal enum class ReplacementAddressStatus(val problem: String? = null) {
    VerifiedLocally,
    Matched,
    NeedsComparison("Check the replacement wallet address."),
    Mismatch("The payment address does not match the replacement wallet."),
    LinkChanged("The replacement wallet link changed."),
}

private const val pendingReplacementField = "replacementLinkPending"

internal fun JSONObject.replacementPredecessor(): String? = if (isNull("movedFrom")) null else
    text("movedFrom")?.takeIf(walletIdPattern::matches)
        ?: throw WalletFlowError("The original wallet reference could not be verified.")

internal fun JSONObject.hasPendingReplacementLink(): Boolean = opt(pendingReplacementField) == true

internal fun JSONObject.prepareReplacementLink(source: String): JSONObject {
    require(walletIdPattern.matches(source) && text("group") != source && opt("creating") == true)
    return put("movedFrom", source).put(pendingReplacementField, true)
}

internal fun JSONObject.finishReplacementLink(): JSONObject = copyDoc().put(pendingReplacementField, false)

internal fun JSONObject.replacementId(): String? = if (isNull("movedTo")) null else
    text("movedTo")?.takeIf(walletIdPattern::matches)
        ?: throw WalletFlowError("The replacement wallet record could not be verified.")

/** Use the address verified by this device. The relay's address claim cannot substitute for it. */
internal fun JSONObject.checkedReplacementAddress(id: String, network: WalletNetwork): String? {
    if (text("group") != id || WalletRules.fromSaved(this).network != network) return null
    val local = optJSONObject("local") ?: return null
    val checked = local.text("checkedWallet") ?: return null
    val payload = runCatching { JSONArray(checked) }.getOrNull() ?: return null
    if (payload.length() != 5 || payload.opt(0) != "zigs-doc-v1" || payload.opt(1) != id ||
        payload.opt(2) != "meta/wallet" || payload.optInt(3) != 1) return null
    val wallet = payload.optJSONObject(4) ?: return null
    val address = wallet.text("address") ?: return null
    if (wallet.text("network") != network.wire || !address.startsWith(network.addressPrefix)) return null
    val canonical = runCatching { RustEngine.call("payeeAddress", address) }.getOrNull() ?: return null
    return canonical.takeIf { it.startsWith(network.addressPrefix) }
}

internal suspend fun linkWalletReplacement(source: SharedWallet, target: SharedWallet) {
    require(source.fileSetup == null && target.fileSetup == null && target.index == 1 &&
        source.group == target.replacementPredecessor && source.group != target.group &&
        source.rules.network == target.rules.network && source.relayAddress == target.relayAddress) {
        "Create the replacement on the original wallet’s network and relay."
    }
    source.relay.awaitSnapshot()
    val initial = checkNotNull(source.relay.observeRoot().first)
    checkReplacementSource(initial, source, target.group)
    target.relay.awaitSnapshot()
    val (targetRoot, targetRevision) = target.relay.observeRoot()
    if (targetRoot == null) {
        require(target.creating) { "The saved replacement wallet root could not be found." }
        target.relay.write("", target.newWalletRoot(), observedRevision = targetRevision)
    } else {
        require(WalletRules.from(targetRoot) == target.rules && targetRoot.replacementPredecessor() == source.group &&
            targetRoot.text("createdBy") == target.local.text("uid")) { "The saved replacement wallet could not be verified." }
    }
    val (latest, revision) = source.relay.observeRoot()
    val root = checkNotNull(latest)
    checkReplacementSource(root, source, target.group)
    if (root.replacementId() == null) {
        source.relay.write("", doc("movedTo" to target.group, "movedAt" to nowMillis()), merge = true,
            observedRevision = revision)
    }
}

private fun checkReplacementSource(root: JSONObject, source: SharedWallet, target: String) {
    require(WalletRules.from(root) == source.rules && (root.replacementId() == null || root.replacementId() == target)) {
        "The original wallet already has a different replacement or its details changed."
    }
}

internal suspend fun cancelWalletReplacement(source: SharedWallet, expected: String,
    hasPendingMove: (WalletRecords) -> Boolean,
) {
    require(source.fileSetup == null && walletIdPattern.matches(expected))
    source.relay.awaitSnapshot()
    val (root, revision) = source.relay.observeRoot()
    require(root != null && WalletRules.from(root) == source.rules && root.replacementId() == expected) {
        "The replacement wallet link changed. Refresh and review it again."
    }
    require(!hasPendingMove(source.records())) { "Finish or cancel the pending ZEC move first." }
    source.relay.write("", doc("movedTo" to null, "movedAt" to null), merge = true, observedRevision = revision)
}
