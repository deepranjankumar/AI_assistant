package com.deepranjan.ai.core

import com.deepranjan.ai.core.automation.AutomationEvent
import com.deepranjan.ai.core.automation.AutomationPlanner
import com.deepranjan.ai.core.automation.AutomationState
import com.deepranjan.ai.core.automation.ReminderPlanner
import com.deepranjan.ai.core.model.PlannerSettings
import com.deepranjan.ai.core.model.Reminder
import com.deepranjan.ai.core.model.Repeat
import com.deepranjan.ai.core.security.BackupCrypto
import com.deepranjan.ai.core.security.Checksums
import com.deepranjan.ai.core.security.WrongPasswordException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import kotlin.random.Random

class AutomationSecurityTest {
    private val s = PlannerSettings()

    @Test fun nextDailyTriggerIsAlwaysInTheFuture() {
        assertEquals(TODAY.atTime(6, 30), AutomationPlanner.next(AutomationEvent.MORNING_BRIEFING, s, TODAY.atTime(5, 0)))
        assertEquals(TODAY.plusDays(1).atTime(6, 30), AutomationPlanner.next(AutomationEvent.MORNING_BRIEFING, s, TODAY.atTime(6, 30)))
        assertEquals(TODAY.atTime(20, 30), AutomationPlanner.next(AutomationEvent.EVENING_REVIEW, s, TODAY.atTime(12, 0)))
        assertEquals(TODAY.plusDays(1).atTime(20, 30), AutomationPlanner.next(AutomationEvent.EVENING_REVIEW, s, TODAY.atTime(23, 0)))
    }

    @Test fun briefingMissedWhilePhoneWasOffIsCaughtUpAfterBoot() {
        val state = AutomationState(lastBriefingDate = TODAY.minusDays(1))
        assertTrue(AutomationPlanner.missed(s, state, TODAY.atTime(6, 0)).isEmpty())                 // not time yet
        val at9 = AutomationPlanner.missed(s, state, TODAY.atTime(9, 15))
        assertEquals(AutomationEvent.MORNING_BRIEFING, at9.single().event); assertTrue(at9.single().late)
        assertFalse(AutomationPlanner.missed(s, state, TODAY.atTime(6, 33)).single().late)
        // Already delivered today: nothing to do, even after several restarts.
        assertTrue(AutomationPlanner.missed(s, AutomationState(lastBriefingDate = TODAY), TODAY.atTime(9, 15)).isEmpty())
        // In the evening the morning briefing is no longer useful; the review prompt is.
        val at22 = AutomationPlanner.missed(s, state, TODAY.atTime(22, 0))
        assertEquals(listOf(AutomationEvent.EVENING_REVIEW), at22.map { it.event })
        assertTrue(AutomationPlanner.missed(s, state.copy(lastReviewDoneDate = TODAY), TODAY.atTime(22, 0)).isEmpty())
        assertTrue(AutomationPlanner.missed(s, state.copy(lastReviewPromptDate = TODAY), TODAY.atTime(22, 0)).isEmpty())
    }

    @Test fun oneOffReminderFiresOnceEvenIfLate() {
        val r = Reminder(1, "Call bank", TODAY.atTime(16, 0))
        assertEquals(TODAY.atTime(16, 0), ReminderPlanner.nextFire(r, NOW))
        assertTrue(ReminderPlanner.due(listOf(r), TODAY.atTime(15, 59)).isEmpty())
        val onTime = ReminderPlanner.due(listOf(r), TODAY.atTime(16, 0)).single(); assertFalse(onTime.late)
        val late = ReminderPlanner.due(listOf(r), TODAY.plusDays(1).atTime(9, 0)).single(); assertTrue(late.late)   // phone was off overnight
        assertNull(ReminderPlanner.nextFire(r.copy(lastFired = TODAY.atTime(16, 0)), TODAY.atTime(16, 1)))
        assertNull(ReminderPlanner.nextFire(r.copy(enabled = false), NOW))
    }

    @Test fun repeatingRemindersRollForward() {
        val daily = Reminder(1, "Medicine", TODAY.minusDays(10).atTime(21, 0), Repeat.DAILY, lastFired = TODAY.minusDays(1).atTime(21, 0))
        assertEquals(TODAY.atTime(21, 0), ReminderPlanner.nextFire(daily, NOW))
        // Phone off for three days: only the most recent occurrence within the grace window is delivered, not a backlog.
        val stale = daily.copy(lastFired = TODAY.minusDays(4).atTime(21, 0))
        assertEquals(TODAY.atTime(21, 0), ReminderPlanner.nextFire(stale, TODAY.atTime(12, 0)))
        assertEquals(TODAY.minusDays(1).atTime(21, 0), ReminderPlanner.nextFire(stale, TODAY.atTime(1, 0)))

        val weekly = Reminder(2, "Sales review", LocalDateTime.of(2026, 12, 7, 10, 0), Repeat.WEEKLY, lastFired = LocalDateTime.of(2026, 12, 28, 10, 0))
        assertEquals(LocalDateTime.of(2027, 1, 4, 10, 0), ReminderPlanner.nextFire(weekly, NOW))

        // Weekdays: Friday -> Monday.  1 Jan 2027 is a Friday.
        val wd = Reminder(3, "Stock check", LocalDateTime.of(2026, 12, 28, 9, 0), Repeat.WEEKDAYS, lastFired = LocalDateTime.of(2027, 1, 1, 9, 0))
        assertEquals(LocalDateTime.of(2027, 1, 4, 9, 0), ReminderPlanner.nextFire(wd, LocalDateTime.of(2027, 1, 1, 9, 1)))

        assertEquals(TODAY.atTime(21, 0), ReminderPlanner.nextAlarm(listOf(daily, weekly, wd.copy(enabled = false)), NOW))
        assertNull(ReminderPlanner.nextAlarm(emptyList(), NOW))
    }

    // ---------------------------------------------------------------- backup encryption

    private val password = "correct horse battery".toCharArray()
    private fun enc(data: ByteArray, pw: CharArray = password): ByteArray =
        ByteArrayOutputStream().also { BackupCrypto.encrypt(ByteArrayInputStream(data), it, pw, iterations = 10_000) }.toByteArray()
    private fun dec(data: ByteArray, pw: CharArray = password): ByteArray =
        ByteArrayOutputStream().also { BackupCrypto.decrypt(ByteArrayInputStream(data), it, pw) }.toByteArray()

    @Test fun backupRoundTripsForEverySizeAroundChunkBoundaries() {
        for (size in listOf(0, 1, 1000, 65535, 65536, 65537, 131072, 200_000)) {
            val data = Random(size).nextBytes(size)
            assertArrayEquals("size $size", data, dec(enc(data)))
        }
    }

    @Test fun backupDoesNotContainPlaintextAndIsDifferentEachTime() {
        val secret = "Verma Traders gets 45 days credit ".repeat(50).toByteArray()
        val a = enc(secret); val b = enc(secret)
        assertFalse(String(a, Charsets.ISO_8859_1).contains("Verma"))
        assertFalse(a.contentEquals(b))
    }

    @Test fun wrongPasswordTamperingAndTruncationAreDetected() {
        val data = Random(7).nextBytes(150_000)
        val file = enc(data)
        assertThrows(WrongPasswordException::class.java) { dec(file, "wrong password!".toCharArray()) }
        val flipped = file.copyOf().also { it[file.size / 2] = (it[file.size / 2].toInt() xor 1).toByte() }
        assertThrows(WrongPasswordException::class.java) { dec(flipped) }
        assertThrows(WrongPasswordException::class.java) { dec(file.copyOf(file.size - 20)) }
        // Dropping the final chunk entirely must not pass as a shorter valid backup.
        val firstChunkEnd = 7 + 16 + 4 + 1 + 12 + 4 + 65536 + 16
        assertThrows(WrongPasswordException::class.java) { dec(file.copyOf(firstChunkEnd)) }
        assertThrows(IllegalArgumentException::class.java) { dec("hello world, not a backup".toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { enc(data, "short".toCharArray()) }
    }

    @Test fun sha256MatchesKnownVector() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Checksums.sha256(ByteArrayInputStream("abc".toByteArray())))
    }
}

class StreamCryptoTest {
    private val key = javax.crypto.spec.SecretKeySpec(kotlin.random.Random(3).nextBytes(32), "AES")
    private fun enc(data: ByteArray, flushAt: Int = -1): ByteArray = java.io.ByteArrayOutputStream().also { bytes ->
        com.deepranjan.ai.core.security.StreamCrypto.Encryptor(bytes, key).use { o ->
            if (flushAt in 1 until data.size) { o.write(data, 0, flushAt); o.flush(); o.write(data, flushAt, data.size - flushAt) } else o.write(data)
        }
    }.toByteArray()
    private fun dec(file: ByteArray, k: javax.crypto.SecretKey = key) = com.deepranjan.ai.core.security.StreamCrypto.Decryptor(java.io.ByteArrayInputStream(file), k)

    @Test fun recordingStreamRoundTripsAndHidesItsContent() {
        for (size in listOf(0, 1, 65535, 65536, 65537, 300_000)) {
            val data = kotlin.random.Random(size).nextBytes(size)
            assertArrayEquals("size $size", data, dec(enc(data, flushAt = size / 3)).use { it.readBytes() })
        }
        val speech = "meeting audio ".repeat(5000).toByteArray()
        assertFalse(String(enc(speech), Charsets.ISO_8859_1).contains("meeting audio"))
        assertFalse(enc(speech).contentEquals(enc(speech)))
    }

    /** Battery dies mid-recording: everything up to the last sealed chunk is still there. */
    @Test fun aRecordingCutShortIsReadableUpToTheLastCompleteChunk() {
        val data = kotlin.random.Random(9).nextBytes(300_000)
        val file = enc(data)
        val d = dec(file.copyOf(file.size - 5000))
        val got = d.use { it.readBytes() }
        assertEquals(4 * 65536, got.size)
        assertArrayEquals(data.copyOf(got.size), got)
        assertFalse(d.damaged)
    }

    @Test fun damagedReorderedOrWronglyKeyedDataIsNeverReturned() {
        val data = kotlin.random.Random(5).nextBytes(200_000)
        val file = enc(data)
        val chunk = 12 + 4 + 65536 + 16
        // A flipped bit in the second chunk: the first chunk is returned, then reading stops and says why.
        val flipped = file.copyOf().also { it[chunk + 100] = (it[chunk + 100].toInt() xor 1).toByte() }
        val d = dec(flipped); val got = d.use { it.readBytes() }
        assertArrayEquals(data.copyOf(65536), got); assertTrue(d.damaged)
        // Swapping the first two chunks is detected at once.
        val swapped = file.copyOfRange(chunk, 2 * chunk) + file.copyOfRange(0, chunk) + file.copyOfRange(2 * chunk, file.size)
        val s = dec(swapped); assertEquals(0, s.use { it.readBytes() }.size); assertTrue(s.damaged)
        // A different key yields nothing.
        val other = javax.crypto.spec.SecretKeySpec(kotlin.random.Random(4).nextBytes(32), "AES")
        val w = dec(file, other); assertEquals(0, w.use { it.readBytes() }.size); assertTrue(w.damaged)
    }

    @Test fun savedTranscriptionProgressRoundTrips() {
        val segs = listOf(
            com.deepranjan.ai.core.meeting.TranscriptSegment(30, 6010, "चलिए शुरू करते हैं", 0),
            com.deepranjan.ai.core.meeting.TranscriptSegment(6470, 13140, "tab\tand\nnewline inside", 1),
            com.deepranjan.ai.core.meeting.TranscriptSegment(13640, 18140, "no speaker known", -1))
        val back = com.deepranjan.ai.core.meeting.TranscriptCodec.decode(com.deepranjan.ai.core.meeting.TranscriptCodec.encode(segs))
        assertEquals(3, back.size)
        assertEquals(segs[0], back[0]); assertEquals("tab and newline inside", back[1].text); assertEquals(-1, back[2].speaker)
        assertTrue(com.deepranjan.ai.core.meeting.TranscriptCodec.decode("").isEmpty())
        assertTrue(com.deepranjan.ai.core.meeting.TranscriptCodec.decode("garbage").isEmpty())
    }
}
