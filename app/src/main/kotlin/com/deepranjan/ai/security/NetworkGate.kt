package com.deepranjan.ai.security

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class OfflineLockException : IOException("Offline lock is on. Turn it off in Settings > Privacy to download models.")

/**
 * The only place in the application that opens a network connection.
 *
 * Two uses only: downloading model files when the user asks for it (refused while the offline lock
 * is on, the default), and reading the Google News feed for "keep an eye on my area" while that is
 * switched on. A source-level test fails the build if any other file uses networking classes.
 */
object NetworkGate {
    /** Mirrors the user's setting; starts locked until settings have been read. */
    @Volatile var offlineLock: Boolean = true

    /** Hosts model files are published on, and the hosts their downloads redirect to. */
    private val allowedHosts = listOf("huggingface.co", "hf.co", "github.com", "githubusercontent.com")

    fun isAllowedHost(host: String): Boolean = allowedHosts.any { host == it || host.endsWith(".$it") }

    /** Mirrors "keep an eye on my area": the news feed may be read. Separate from the offline lock, which is about model downloads. */
    @Volatile var newsAllowed: Boolean = false
    private const val NEWS_HOST = "news.google.com"

    /**
     * Reads a news feed for "keep an eye on my area": only from Google News, only over HTTPS, only while the user has
     * that switched on. Nothing about the user is sent but the search words (their area or business) in the address.
     */
    @Throws(IOException::class)
    fun readNews(url: String): String {
        if (!newsAllowed) throw IOException("Keeping an eye on the area is switched off")
        val u = URL(url)
        if (u.protocol != "https" || u.host != NEWS_HOST) throw IOException("News is read only from $NEWS_HOST")
        val c = u.openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.connectTimeout = 15_000; c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "news-reader")
        try {
            if (c.responseCode != 200) throw IOException("News feed answered ${c.responseCode}")
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally { c.disconnect() }
    }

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
