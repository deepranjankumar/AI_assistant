package com.deepranjan.ai.core

import com.deepranjan.ai.core.agent.ResultPick
import com.deepranjan.ai.core.agent.ResultPick.Item
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResultPickTest {
    // A search results screen as the accessibility service reads it: the search box first, then results.
    private val youtube = listOf(
        Item("अरीजीत सिंह के गाने", 80, editable = true),
        Item("Filters", 160),
        Item("Arijit Singh Hit Songs | Best of Arijit Singh 2026 | Sponsored", 260, sponsored = true),
        Item("Kesariya (Full Song) Arijit Singh | Brahmastra", 520),
        Item("Arijit Singh Top 20 Romantic Songs Jukebox", 900),
        Item("Shorts", 1300),
    )

    @Test fun theResultThatMatchesTheRequestNearestTheTopIsPressed() {
        assertEquals(3, ResultPick.best("अरीजीत सिंह के गाने", youtube))
        assertEquals(3, ResultPick.best("Arijit Singh songs", youtube))
    }

    @Test fun neverTheAppsOwnSuggestionForTheSearch() {
        // Seen on the phone: "Did you mean: अरिजीत सिंह" was pressed, which only searched again.
        val screen = listOf(Item("अरीजीत सिंह के गाने", 80, editable = true), Item("Did you mean: अरिजीत सिंह", 200), Item("Arijit Singh: Tum Hi Ho | Aashiqui 2", 480))
        assertEquals(2, ResultPick.best("अरीजीत सिंह के गाने", screen))
    }

    @Test fun neverAButtonThatChangesSomethingInsteadOfPlaying() {
        // Seen on the phone: Spotify's "Add … to My Library" was pressed and the playlist went into the user's library.
        val screen = listOf(Item("kishore kumar", 80, editable = true), Item("Add Golden Songs of Kishore Kumar to My Library", 380),
            Item("Golden Songs of Kishore Kumar", 390), Item("Download Kishore Kumar Hits", 600))
        assertEquals(2, ResultPick.best("किशोर कुमार के गाने", screen))
    }

    @Test fun neverAChannelWhichDoesNotPlay() {
        val screen = listOf(Item("कुमार सानू के गाने", 80, editable = true), Item("Kumar Sanu, Official Artist Channel", 300), Item("Kumar Sanu Hit Songs | 90s Jukebox", 600))
        assertEquals(2, ResultPick.best("कुमार सानू के गाने", screen))
    }

    @Test fun neverTheSearchBoxNorAnAdvertisement() {
        val onlyBoxAndAd = youtube.take(3)
        assertNull(ResultPick.best("अरीजीत सिंह के गाने", onlyBoxAndAd))
    }

    @Test fun aSongByNameIsFoundHoweverItIsWritten() {
        val spotify = listOf(Item("kesariya", 90, editable = true), Item("Songs", 300), Item("Kesariya Arijit Singh, Pritam", 420), Item("Kesariya Rap Version", 560))
        assertEquals(2, ResultPick.best("केसरिया", spotify))
        assertTrue(ResultPick.score("लता मंगेशकर", "Lata Mangeshkar Evergreen Hits") >= 1.0)
        assertEquals(0.0, ResultPick.score("Kishore Kumar", "Shorts"), 0.0)
    }

    @Test fun nothingInParticularAskedTakesTheFirstResultBelowTheSearchBox() {
        val screen = listOf(Item("songs", 80, editable = true), Item("All", 160), Item("Top Hindi songs this week", 400), Item("Party mix 2026", 700))
        assertEquals(2, ResultPick.best("गाने", screen))
        // Seen on the phone: with nothing in particular asked, Spotify's small player ("Now Playing Bar") was pressed.
        assertEquals(2, ResultPick.best("गाने", listOf(Item("songs", 80, editable = true), Item("Now Playing Bar", 150), Item("Top Hindi songs this week", 400))))
    }

    @Test fun nothingThatFitsIsNotPressed() {
        val screen = listOf(Item("Kishore", 80, editable = true), Item("No results found", 400))
        assertNull(ResultPick.best("Kishore Kumar ke gaane", screen))
    }
}
