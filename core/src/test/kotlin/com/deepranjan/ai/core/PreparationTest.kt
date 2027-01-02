package com.deepranjan.ai.core

import com.deepranjan.ai.core.planning.Preparation
import com.deepranjan.ai.core.planning.Preparation.Item
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class PreparationTest {
    private val now = LocalDateTime.of(2027, 1, 2, 8, 20)
    private val office = Item("task:1@09:00", "9 बजे office जाना है, Rapido book करना है", now.withHour(9).withMinute(0))
    private val lunch = Item("task:2@13:00", "Lunch with Verma", now.withHour(13).withMinute(0))

    @Test fun somethingWithinHalfAnHourIsGotReadyForOnce() {
        assertEquals(listOf(office), Preparation.due(listOf(office, lunch), emptySet(), now.withMinute(31)))
        assertEquals(emptyList<Item>(), Preparation.due(listOf(office, lunch), setOf(office.key), now.withMinute(31)))
        assertEquals(emptyList<Item>(), Preparation.due(listOf(office, lunch), emptySet(), now))          // 40 minutes ahead: not yet
    }

    @Test fun theNextLookIsHalfAnHourBeforeTheNextThing() {
        assertEquals(now.withMinute(30), Preparation.nextAt(listOf(office, lunch), emptySet(), now))
        assertEquals(now.withHour(12).withMinute(30), Preparation.nextAt(listOf(office, lunch), setOf(office.key), now))
        assertNull(Preparation.nextAt(listOf(office), emptySet(), now.withHour(9).withMinute(5)))
    }
}

class DoesNotKnowTest {
    @Test fun anAnswerThatSaysItCannotKnowIsRecognised() {
        // Seen on the phone, for "बिहार में क्या चल रहा है".
        org.junit.Assert.assertTrue(com.deepranjan.ai.core.assistant.DoesNotKnow.saysSo("दीपरंजन, मैं अभी बिहार में क्या चल रहा है, यह सटीक जानकारी नहीं दे सकता क्योंकि मेरे पास लाइव न्यूज़ एक्सेस नहीं है।"))
        org.junit.Assert.assertTrue(com.deepranjan.ai.core.assistant.DoesNotKnow.saysSo("Sorry, I don't have real-time access to prices."))
        org.junit.Assert.assertFalse(com.deepranjan.ai.core.assistant.DoesNotKnow.saysSo("भारत की राजधानी नई दिल्ली है।"))
    }
}
