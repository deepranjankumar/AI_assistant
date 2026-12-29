package com.deepranjan.ai.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import com.deepranjan.ai.core.security.StreamCrypto

/**
 * Encryption with a key that lives in the Android Keystore: generated on the device, held in
 * secure hardware where available (StrongBox, else TEE), never readable by this or any other app.
 * Everything sensitive at rest (database passphrase, meeting recordings) is protected by it.
 */
object KeystoreCrypto {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "deepranjan.master.v1"
    private const val TRANSFORM = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        fun generate(strongBox: Boolean): SecretKey {
            val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setIsStrongBoxBacked(strongBox)
                .build()
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
        }
        return try { generate(true) } catch (e: StrongBoxUnavailableException) { generate(false) } catch (e: Exception) { generate(false) }
    }

    /** Output: 1 byte IV length, IV, ciphertext with tag. */
    fun encrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val ct = c.doFinal(plain)
        return byteArrayOf(c.iv.size.toByte()) + c.iv + ct
    }

    fun decrypt(blob: ByteArray): ByteArray {
        val ivLen = blob[0].toInt()
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 1, ivLen)) }
        return c.doFinal(blob, 1 + ivLen, blob.size - 1 - ivLen)
    }

    /**
     * Stream encryption for meeting recordings, as an envelope: each file gets its own random
     * AES-256 key, stored at the start of the file encrypted by the Keystore key. The audio is
     * then encrypted in software with that file key (see [StreamCrypto]), because hardware
     * keystores, StrongBox especially, are far too slow for a continuous audio stream.
     */
    fun recordingOutput(out: OutputStream): OutputStream {
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val wrapped = encrypt(raw)
        val header = DataOutputStream(out)
        header.write(MAGIC)
        header.writeShort(wrapped.size)
        header.write(wrapped)
        header.flush()
        return StreamCrypto.Encryptor(out, SecretKeySpec(raw, "AES"))
    }

    fun recordingInput(input: InputStream): StreamCrypto.Decryptor {
        val header = DataInputStream(input)
        val magic = ByteArray(MAGIC.size).also(header::readFully)
        require(magic.contentEquals(MAGIC)) { "Not an encrypted recording" }
        val wrapped = ByteArray(header.readUnsignedShort()).also(header::readFully)
        return StreamCrypto.Decryptor(input, SecretKeySpec(decrypt(wrapped), "AES"))
    }

    private val MAGIC = "DRREC1".toByteArray(Charsets.US_ASCII)
}

/** The database passphrase: random, created once, stored only in Keystore-encrypted form. */
object DatabaseKey {
    private const val FILE = "db.key"

    @Synchronized
    fun get(context: Context): ByteArray {
        val f = File(context.filesDir, FILE)
        if (f.isFile) return KeystoreCrypto.decrypt(f.readBytes())
        val pass = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val tmp = File(context.filesDir, "$FILE.tmp")
        tmp.writeBytes(KeystoreCrypto.encrypt(pass))
        check(tmp.renameTo(f)) { "Could not store the database key" }
        return pass
    }

    fun exists(context: Context) = File(context.filesDir, FILE).isFile

    /** Used when restoring a backup: the restored database's passphrase is locked to this phone's Keystore. */
    @Synchronized
    fun replace(context: Context, passphrase: ByteArray) {
        require(passphrase.size == 32) { "Unexpected database key length" }
        val tmp = File(context.filesDir, "$FILE.tmp")
        tmp.writeBytes(KeystoreCrypto.encrypt(passphrase))
        check(tmp.renameTo(File(context.filesDir, FILE))) { "Could not store the database key" }
    }
}
