package com.deepranjan.ai.core

import com.deepranjan.ai.core.planning.AreaWatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

class AreaWatchTest {
    private val rss = """<rss><channel>
        <item><title>Heavy traffic jam on Outer Ring Road after waterlogging - The Hindu</title><source url="x">The Hindu</source><pubDate>Sat, 02 Jan 2027 03:10:00 GMT</pubDate></item>
        <item><title><![CDATA[Old story about a festival &amp; fair - Times]]></title><source url="y">Times</source><pubDate>Fri, 01 Jan 2027 10:00:00 GMT</pubDate></item>
        <item><title>Protest near Silk Board, roads closed - Deccan Herald</title><source url="z">Deccan Herald</source><pubDate>Sat, 02 Jan 2027 02:50:00 GMT</pubDate></item>
    </channel></rss>"""
    private val now = ZonedDateTime.parse("2027-01-02T03:30:00Z")

    @Test fun theFeedIsReadNewestFirstWithoutTheSourceInTheHeadline() {
        val s = AreaWatch.parse(rss)
        assertEquals(listOf("Heavy traffic jam on Outer Ring Road after waterlogging", "Protest near Silk Board, roads closed", "Old story about a festival & fair"), s.map { it.title })
        assertEquals("The Hindu", s[0].source)
    }

    @Test fun onlyWhatIsNewAndRecentIsKept() {
        val s = AreaWatch.parse(rss)
        assertEquals(2, AreaWatch.fresh(s, emptySet(), now).size)                       // the old story is left out
        assertEquals(1, AreaWatch.fresh(s, setOf(AreaWatch.key(s[0])), now).size)      // and what was seen before
        assertTrue(AreaWatch.feedUrl("Bengaluru traffic").startsWith("https://news.google.com/rss/search?q=Bengaluru+traffic+when%3A3h"))
    }
}
