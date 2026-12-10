package app.zigs.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

internal class WalletVault(context: Context, private val alias: String = "zigs-android-testnet-wallet-v1") {
    private val file = AtomicFile(File(context.noBackupFilesDir, "$alias.sealed"))
    private val label = alias.encodeToByteArray()
    private val protectedAlias = "$alias.protection"
    private val wrapLabel = "$alias.v2.vault-key".encodeToByteArray()
    private var unlockedKey: ByteArray? = null

    fun isProtected(): Boolean = record()?.let { format(it) == 2 } ?: false

    @Synchronized
    fun lock() {
        unlockedKey?.fill(0)
        unlockedKey = null
    }

    // The operation must be returned by the platform credential prompt before use.
    fun protectionCipher(unlock: Boolean): Cipher {
        val saved = record()
        require((saved != null && format(saved) == 2) == unlock)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (unlock) {
            cipher.init(Cipher.DECRYPT_MODE, key(protectedAlias, create = false, credential = true),
                iv(saved!!, 1))
        } else {
            cipher.init(Cipher.ENCRYPT_MODE, key(protectedAlias, create = true, credential = true))
        }
        return cipher
    }

    fun finishProtection(unlock: Boolean, cipher: Cipher) {
        val held = record()
        require((held != null && format(held) == 2) == unlock)
        cipher.updateAAD(wrapLabel)
        val keyBytes = if (unlock) cipher.doFinal(held!!, 13, wrappedKeySize)
            else randomBytes(32)
        try {
            val secret = SecretKeySpec(keyBytes, "AES")
            if (unlock) {
                readRecord(held!!, secret)
            } else {
                val data = held?.let { readRecord(it, key(alias, create = false)) }
                    ?: doc("format" to 2, "wallets" to JSONObject())
                val header = byteArrayOf(2) + cipher.iv + cipher.doFinal(keyBytes)
                check(header.size == wrappedHeaderSize)
                writeRecord(data, secret, header)
                // Older local snapshots must not depend on a key retained by this app.
                runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias) }
            }
            hold(keyBytes)
        } finally {
            keyBytes.fill(0)
        }
    }

    private fun record(): ByteArray? {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
        return file.readFully()
    }

    private fun format(record: ByteArray): Int {
        if (record.size >= 29 && record[0] == 1.toByte()) return 1
        if (record.size >= wrappedHeaderSize + 28 && record[0] == 2.toByte()) return 2
        throw WalletFlowError("The wallet file is unreadable.")
    }

    fun read(): JSONObject? {
        val record = record() ?: return null
        val secret = if (format(record) == 1) key(alias, create = false) else unlockedSecret()
        return readRecord(record, secret)
    }

    private fun readRecord(record: ByteArray, secret: SecretKey): JSONObject {
        val headerSize = if (format(record) == 1) 1 else wrappedHeaderSize
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret, iv(record, headerSize))
        cipher.updateAAD(label)
        if (headerSize != 1) cipher.updateAAD(record, 0, headerSize)
        val start = headerSize + 12
        val plaintext = cipher.doFinal(record, start, record.size - start)
        try {
            return JSONObject(plaintext.decodeToString(throwOnInvalidSequence = true))
        } finally {
            plaintext.fill(0)
        }
    }

    fun write(data: JSONObject) {
        val held = record()
        if (held != null && format(held) == 2) {
            writeRecord(data, unlockedSecret(), held.copyOf(wrappedHeaderSize))
        } else {
            writeRecord(data, key(alias, create = true), byteArrayOf(1))
        }
    }

    @Synchronized
    private fun hold(key: ByteArray) {
        lock()
        unlockedKey = key.copyOf()
    }

    @Synchronized
    private fun unlockedSecret(): SecretKey {
        val key = unlockedKey ?: throw WalletFlowError("Unlock Zigs to open your saved wallets.")
        return SecretKeySpec(key, "AES")
    }

    private fun iv(bytes: ByteArray, start: Int) = GCMParameterSpec(128, bytes, start, 12)

    private fun writeRecord(data: JSONObject, secret: SecretKey, header: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret)
        check(cipher.iv.size == 12)
        cipher.updateAAD(label)
        if (header.size != 1) cipher.updateAAD(header)
        val plaintext = data.toString().encodeToByteArray()
        val record = try {
            header + cipher.iv + cipher.doFinal(plaintext)
        } finally {
            plaintext.fill(0)
        }
        val output = file.startWrite()
        try {
            output.write(record)
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
        check(file.readFully().contentEquals(record)) { "The wallet file could not be saved." }
    }

    private fun key(alias: String, create: Boolean, credential: Boolean = false): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val held = store.getKey(alias, null) as? SecretKey
        if (held != null) return held
        check(create) { "This device cannot unlock its saved wallet." }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
            if (credential) spec.setUserAuthenticationRequired(true).setUserAuthenticationParameters(
                0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
            init(spec.build())
            generateKey()
        }
    }

    private companion object {
        const val wrappedKeySize = 32 + 16
        const val wrappedHeaderSize = 1 + 12 + wrappedKeySize
    }
}
