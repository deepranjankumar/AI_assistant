package com.deepranjan.ai.core.security

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Chunked AES-256-GCM for data that is written continuously, such as a meeting recording.
 *
 * Each chunk is authenticated on its own and bound to its position in the stream, so:
 *  - a file that was cut short (battery died, process killed) is still readable up to the last
 *    complete chunk;
 *  - chunks cannot be reordered, and a damaged chunk ends the stream instead of yielding bad data.
 *
 * Chunk layout: 12-byte nonce, 4-byte length, ciphertext with tag.
 */
object StreamCrypto {
    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val MAX_CHUNK = 16 * 1024 * 1024

    private fun aad(index: Long): ByteArray = ByteBuffer.allocate(8).putLong(index).array()

    class Encryptor(out: OutputStream, private val key: SecretKey, private val chunkSize: Int = 64 * 1024) : OutputStream() {
        private val out = DataOutputStream(out)
        private val buf = ByteArray(chunkSize)
        private var n = 0
        private var index = 0L
        private val random = SecureRandom()

        override fun write(b: Int) { buf[n++] = b.toByte(); if (n == chunkSize) seal() }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off; var left = len
            while (left > 0) {
                val take = minOf(left, chunkSize - n)
                System.arraycopy(b, o, buf, n, take)
                n += take; o += take; left -= take
                if (n == chunkSize) seal()
            }
        }

        private fun seal() {
            if (n == 0) return
            val nonce = ByteArray(12).also(random::nextBytes)
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
            c.updateAAD(aad(index))
            val ct = c.doFinal(buf, 0, n)
            out.write(nonce)
            out.writeInt(ct.size)
            out.write(ct)
            n = 0; index++
        }

        /** Seals what has been written so far. Call periodically so that little is lost on a crash. */
        override fun flush() { seal(); out.flush() }
        override fun close() { flush(); out.close() }
    }

    class Decryptor(input: InputStream, private val key: SecretKey) : InputStream() {
        private val inp = DataInputStream(input)
        private var cur = ByteArray(0)
        private var pos = 0
        private var done = false
        private var index = 0L

        /** True when reading stopped at a chunk that failed authentication (damage or tampering). */
        var damaged = false
            private set

        private fun fill(): Boolean {
            if (done) return false
            try {
                val nonce = ByteArray(12).also(inp::readFully)
                val len = inp.readInt()
                if (len < 16 || len > MAX_CHUNK) { done = true; damaged = true; return false }
                val ct = ByteArray(len).also(inp::readFully)
                val c = Cipher.getInstance(TRANSFORM)
                c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce))
                c.updateAAD(aad(index))
                cur = c.doFinal(ct); pos = 0; index++
                return true
            } catch (e: EOFException) {
                done = true                 // clean end, or a final chunk that was never completed
                return false
            } catch (e: AEADBadTagException) {
                done = true; damaged = true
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
