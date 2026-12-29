package com.deepranjan.ai.core.security

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class WrongPasswordException : Exception("Wrong password, or the backup file is damaged")

/**
 * Password-based encryption for backups that leave the app's private storage.
 *
 * Format: magic "DRAIBK1", 16-byte salt, iteration count, then a sequence of chunks, each
 * encrypted with AES-256-GCM under a key derived with PBKDF2-HMAC-SHA256. Every chunk has its
 * own nonce and carries its index and a last-chunk flag as authenticated data, so truncating,
 * reordering or editing the file is detected.
 */
object BackupCrypto {
    private const val MAGIC = "DRAIBK1"
    const val ITERATIONS = 310_000
    private const val CHUNK = 64 * 1024
    private const val TAG_BITS = 128

    fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int = ITERATIONS): SecretKey {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(raw, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    fun encrypt(input: InputStream, output: OutputStream, password: CharArray, iterations: Int = ITERATIONS) {
        require(password.size >= 8) { "Backup password must be at least 8 characters" }
        val rnd = SecureRandom()
        val salt = ByteArray(16).also(rnd::nextBytes)
        val key = deriveKey(password, salt, iterations)
        val out = DataOutputStream(output)
        out.write(MAGIC.toByteArray(Charsets.US_ASCII))
        out.write(salt)
        out.writeInt(iterations)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val buf = ByteArray(CHUNK)
        var index = 0
        var n = readFully(input, buf)
        do {
            val next = ByteArray(CHUNK)
            val nextN = if (n < CHUNK) -1 else readFully(input, next)
            val last = nextN <= 0
            val nonce = ByteArray(12).also(rnd::nextBytes)
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(aad(index, last))
            val ct = cipher.doFinal(buf, 0, maxOf(n, 0))
            out.writeByte(if (last) 1 else 0)
            out.write(nonce)
            out.writeInt(ct.size)
            out.write(ct)
            if (last) break
            System.arraycopy(next, 0, buf, 0, nextN)
            n = nextN
            index++
        } while (true)
        out.flush()
    }

    fun decrypt(input: InputStream, output: OutputStream, password: CharArray) {
        val inp = DataInputStream(input)
        val magic = ByteArray(MAGIC.length)
        try {
            inp.readFully(magic)
        } catch (e: EOFException) {
            throw IllegalArgumentException("Not a backup file")
        }
        require(String(magic, Charsets.US_ASCII) == MAGIC) { "Not a backup file" }
        val salt = ByteArray(16).also(inp::readFully)
        val iterations = inp.readInt()
        require(iterations in 10_000..5_000_000) { "Backup file is damaged" }
        val key = deriveKey(password, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        var index = 0
        while (true) {
            val last = try { inp.readByte().toInt() == 1 } catch (e: EOFException) { throw WrongPasswordException() }
            val nonce = ByteArray(12)
            val ct: ByteArray
            try {
                inp.readFully(nonce)
                val len = inp.readInt()
                if (len < 16 || len > CHUNK + 16) throw WrongPasswordException()
                ct = ByteArray(len).also(inp::readFully)
            } catch (e: EOFException) {
                throw WrongPasswordException()
            }
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(aad(index, last))
            try {
                output.write(cipher.doFinal(ct))
            } catch (e: AEADBadTagException) {
                throw WrongPasswordException()
            }
            if (last) break
            index++
        }
        output.flush()
    }

    private fun aad(index: Int, last: Boolean) = byteArrayOf(
        (index ushr 24).toByte(), (index ushr 16).toByte(), (index ushr 8).toByte(), index.toByte(), if (last) 1 else 0
    )

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var off = 0
        while (off < buf.size) {
            val r = input.read(buf, off, buf.size - off)
            if (r < 0) break
            off += r
        }
        return off
    }
}

object Checksums {
    fun sha256(input: InputStream, onProgress: ((Long) -> Unit)? = null): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 20)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
            total += n
            onProgress?.invoke(total)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
