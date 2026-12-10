package app.zigs.android.seeker

import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.solanamobile.seedvault.Bip44DerivationPath
import com.solanamobile.seedvault.BipLevel
import com.solanamobile.seedvault.SeedVault
import com.solanamobile.seedvault.Wallet
import com.solanamobile.seedvault.WalletContractV1
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

// The Seeker's recovery key. Seed Vault signs a fixed Zigs message with a Zigs-only account
// (m/44'/501'/49177'/0'), which ordinary dApps connected through Mobile Wallet Adapter never use, so a
// signature they phish cannot open a Zigs recovery file. The key only replaces the recovery passphrase:
// the file still holds just this device's signing share, and spending still needs the wallet's approvals.
internal object SeekerRecoveryKey {
    const val account = 49_177
    val message = "Zigs Seeker recovery key v1\nThis unlocks a Zigs recovery file. It cannot move funds."
        .encodeToByteArray()
    val path by lazy {
        Bip44DerivationPath.newBuilder().setAccount(BipLevel(account, true)).setChange(BipLevel(0, true)).build().toUri()
    }

    fun passphrase(signature: ByteArray): String {
        require(signature.size == 64) { "Seed Vault returned an unexpected signature." }
        val key = hkdf(signature, "zigs-seeker-recovery-v1".encodeToByteArray(), "recovery-passphrase".encodeToByteArray())
        return try { "seeker-v1." + Base64.getUrlEncoder().withoutPadding().encodeToString(key) } finally { key.fill(0) }
    }

    internal fun hkdf(input: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
        val extract = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(salt, "HmacSHA256")) }.doFinal(input)
        return try {
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(extract, "HmacSHA256")) }.doFinal(info + 1)
        } finally {
            extract.fill(0)
        }
    }

    fun available(context: Context) = runCatching { SeedVault.isAvailable(context, true) }.getOrDefault(false)

    fun authorizedToken(context: Context): Long? = runCatching {
        Wallet.getAuthorizedSeeds(context, arrayOf(WalletContractV1.AUTHORIZED_SEEDS_AUTH_TOKEN,
            WalletContractV1.AUTHORIZED_SEEDS_AUTH_PURPOSE))?.use { cursor ->
            generateSequence { if (cursor.moveToNext()) cursor.getLong(0) to cursor.getInt(1) else null }
                .firstOrNull { it.second == WalletContractV1.PURPOSE_SIGN_SOLANA_TRANSACTION }?.first
        }
    }.getOrNull()
}

// Returns null when this phone has no Seed Vault. Otherwise the returned action asks Seed Vault to approve
// (fingerprint and double-tap on a Seeker) and hands the derived passphrase to [onKey].
@Composable
internal fun rememberSeekerRecoveryKey(onKey: (String) -> Unit, onError: (String) -> Unit): (() -> Unit)? {
    val context = LocalContext.current
    if (!SeekerRecoveryKey.available(context)) return null
    val sign = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val signature = runCatching {
            Wallet.onSignMessagesResult(result.resultCode, result.data).single().signatures.single()
        }.getOrNull()
        if (signature == null) onError("Seed Vault did not approve. Nothing changed.")
        else try { onKey(SeekerRecoveryKey.passphrase(signature)) } finally { signature.fill(0) }
    }
    fun signWith(token: Long) = runCatching {
        sign.launch(Wallet.signMessage(context, token, SeekerRecoveryKey.path, SeekerRecoveryKey.message))
    }.onFailure { onError("Seed Vault is not available right now. Try again.") }
    val authorize = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        runCatching { Wallet.onAuthorizeSeedResult(result.resultCode, result.data) }
            .onSuccess { signWith(it) }.onFailure { onError("Seed Vault access was not allowed. Nothing changed.") }
    }
    fun start() {
        val token = SeekerRecoveryKey.authorizedToken(context)
        if (token != null) signWith(token)
        else runCatching { authorize.launch(Wallet.authorizeSeed(context, WalletContractV1.PURPOSE_SIGN_SOLANA_TRANSACTION)) }
            .onFailure { onError("Seed Vault is not available right now. Try again.") }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) start() else onError("Allow Zigs to use Seed Vault to protect recovery with your Seeker.")
    }
    return {
        if (context.checkSelfPermission(WalletContractV1.PERMISSION_ACCESS_SEED_VAULT) == PackageManager.PERMISSION_GRANTED) start()
        else permission.launch(WalletContractV1.PERMISSION_ACCESS_SEED_VAULT)
    }
}
