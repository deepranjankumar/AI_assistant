package com.deepranjan.ai.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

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
     * Stream that encrypts in independent authenticated chunks. A recording that is cut short
     * (battery dies, process killed) stays readable up to the last complete chunk.
     */
    class ChunkedOutputStream(out: OutputStream, private val chunkSize: Int = 64 * 1024) : OutputStream() {
        private val out = DataOutputStream(out)
        private val buf = ByteArray(chunkSize)
        private var n = 0
        private val key = key()

        override fun write(b: Int) { buf[n++] = b.toByte(); if (n == chunkSize) flushChunk() }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off; var left = len
            while (left > 0) {
                val take = minOf(left, chunkSize - n)
                System.arraycopy(b, o, buf, n, take)
                n += take; o += take; left -= take
                if (n == chunkSize) flushChunk()
            }
        }

        private fun flushChunk() {
            if (n == 0) return
            val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key) }
            val ct = c.doFinal(buf, 0, n)
            out.writeByte(c.iv.size)
            out.write(c.iv)
            out.writeInt(ct.size)
            out.write(ct)
            n = 0
        }

        /** Seals what has been written so far; call periodically so little is lost on a crash. */
        override fun flush() { flushChunk(); out.flush() }
        override fun close() { flush(); out.close() }
    }

    class ChunkedInputStream(input: InputStream) : InputStream() {
        private val inp = DataInputStream(input)
        private var cur = ByteArray(0)
        private var pos = 0
        private var done = false
        private val key = key()

        private fun fill(): Boolean {
            if (done) return false
            try {
                val ivLen = inp.readUnsignedByte()
                val iv = ByteArray(ivLen).also(inp::readFully)
                val len = inp.readInt()
                if (len < 16 || len > 16 * 1024 * 1024) { done = true; return false }
                val ct = ByteArray(len).also(inp::readFully)
                val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)) }
                cur = c.doFinal(ct); pos = 0
                return true
            } catch (e: EOFException) {
                done = true            // clean end, or a final chunk that was never completed
                return false
            }
        }

        override fun read(): Int {
            while (pos >= cur.size) if (!fill()) return -1
            return cur[pos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (pos >= cur.size) if (!fill()) return -1
            val take = minOf(len, cur.size - pos)
            System.arraycopy(cur, pos, b, off, take)
            pos += take
            return take
        }

        override fun close() = inp.close()
    }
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
}
