package com.deepranjan.ai

import android.Manifest
import android.media.AudioManager
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.deepranjan.ai.assist.AssistActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** The assistant sheet opens, pauses other sound while it is up, and gives the sound back when it closes. */
@RunWith(AndroidJUnit4::class)
class AssistSheetTest {
    @Test fun theSheetOpensTakesTheSoundAndGivesItBack() {
        // The orb never stops moving; frames must follow the clock, or the simulated screen never comes to rest.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val app = testApp()
        runBlocking { app.graph.settings.clear() }
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val audio = shadowOf(app.getSystemService(AudioManager::class.java))
        val c = Robolectric.buildActivity(AssistActivity::class.java).setup()
        var waited = 0
        while (audio.lastAudioFocusRequest == null && waited++ < 100) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)); Thread.sleep(20) }
        assertNotNull("other sound was not paused", audio.lastAudioFocusRequest)
        assertTrue(AssistActivity.showing)
        c.pause().stop()
        assertNotNull("the sound was not given back", audio.lastAbandonedAudioFocusRequest)
        assertFalse(AssistActivity.showing)
        c.destroy()
    }
}
