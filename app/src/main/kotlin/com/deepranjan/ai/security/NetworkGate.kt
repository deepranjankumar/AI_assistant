package com.deepranjan.ai.security

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class OfflineLockException : IOException("Offline lock is on. Turn it off in Settings > Privacy to download models.")

/**
 * The only place in the application that opens a network connection.
 *
 * The assistant's features never need the network; the single legitimate use is downloading
 * model files when the user asks for it. While the offline lock is on (the default) even that is
 * refused. A source-level test fails the build if any other file uses networking classes.
 */
object NetworkGate {
    /** Mirrors the user's setting; starts locked until settings have been read. */
    @Volatile var offlineLock: Boolean = true

    /** Hosts model files are published on, and the hosts their downloads redirect to. */
    private val allowedHosts = listOf("huggingface.co", "hf.co", "github.com", "githubusercontent.com")

    fun isAllowedHost(host: String): Boolean = allowedHosts.any { host == it || host.endsWith(".$it") }

    @Throws(IOException::class)
    fun open(url: String, rangeFrom: Long = 0): HttpURLConnection {
        if (offlineLock) throw OfflineLockException()
        var current = URL(url)
        repeat(6) {
            if (current.protocol != "https") throw IOException("Only HTTPS downloads are allowed")
            if (!isAllowedHost(current.host)) throw IOException("Downloads from ${current.host} are not allowed")
            val c = current.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false           // every hop is checked against the allow-list
            c.connectTimeout = 20_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "model-downloader")
            if (rangeFrom > 0) c.setRequestProperty("Range", "bytes=$rangeFrom-")
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: throw IOException("Redirect without a location")
                c.disconnect()
                current = URL(current, loc)
                return@repeat
            }
            return c
        }
        throw IOException("Too many redirects")
    }
}
