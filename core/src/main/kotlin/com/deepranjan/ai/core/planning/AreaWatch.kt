package com.deepranjan.ai.core.planning

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Keeping an eye on what is happening around the user: the latest news about their area (traffic, disturbances,
 * events) and their business, read every half hour. Which of it matters enough to be told is decided by the model
 * ([com.deepranjan.ai.core.llm.Prompts.watchSystem]); this reads the news feed and keeps only what is new.
 */
object AreaWatch {
    data class Story(val title: String, val source: String, val published: ZonedDateTime?)

    private val item = Regex("<item>(.*?)</item>", RegexOption.DOT_MATCHES_ALL)
    private fun tag(xml: String, name: String) = Regex("<$name[^>]*>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)
        ?.replace("<![CDATA[", "")?.replace("]]>", "")?.replace("&amp;", "&")?.replace("&quot;", "\"")?.replace("&#39;", "'")?.replace("&lt;", "<")?.replace("&gt;", ">")?.trim()

    /** The stories of an RSS feed (Google News), newest first. */
    fun parse(rss: String): List<Story> = item.findAll(rss).mapNotNull { m ->
        val x = m.groupValues[1]
        val full = tag(x, "title") ?: return@mapNotNull null
        val source = tag(x, "source").orEmpty()
        // Google News puts " - Source" after the headline.
        val title = if (source.isNotBlank() && full.endsWith(" - $source")) full.removeSuffix(" - $source") else full
        val published = tag(x, "pubDate")?.let { runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME) }.getOrNull() }
        Story(title.trim(), source, published)
    }.sortedByDescending { it.published }.toList()

    /** The stories from the last [maxAgeMinutes] that were not seen before ([seen] holds their keys). */
    fun fresh(stories: List<Story>, seen: Set<String>, now: ZonedDateTime, maxAgeMinutes: Long = 120): List<Story> =
        stories.filter { s -> key(s) !in seen && (s.published == null || !s.published.isBefore(now.minusMinutes(maxAgeMinutes))) }.distinctBy { key(it) }.take(12)

    fun key(s: Story) = s.title.lowercase().filter { it.isLetterOrDigit() }.take(80)

    /** The news feed searched for [query] over the last hours, in Hindi and English results for India. */
    fun feedUrl(query: String): String =
        "https://news.google.com/rss/search?q=" + encode("$query when:3h") + "&hl=en-IN&gl=IN&ceid=IN:en"

    /** Form encoding of search words (spaces as "+"), kept here so that nothing outside the network gate uses networking classes. */
    private fun encode(s: String): String = buildString {
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xff
            when {
                c == ' '.code -> append('+')
                c.toChar().isLetterOrDigit() && c < 0x80 || c.toChar() in "-_.*" -> append(c.toChar())
                else -> append('%').append("%02X".format(c))
            }
        }
    }
}
