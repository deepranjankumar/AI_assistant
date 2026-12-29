package com.deepranjan.ai

import android.Manifest
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.deepranjan.ai.data.AppDatabase
import org.robolectric.Shadows.shadowOf
import java.time.LocalDateTime

/** The real application wired to an in-memory database, with no start-up side effects. */
class TestApp : App() {
    override fun createGraph(): AppGraph = AppGraph(this, AppDatabase.inMemoryForTests(this))
    override val runStartupWork: Boolean = false

    override fun onCreate() {
        WorkManagerTestInitHelper.initializeTestWorkManager(this, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        shadowOf(this).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        super.onCreate()
        // Background work in tests goes by the fixed test time, never by the day the tests happen to run.
        graph.clock = { NOW }
    }
}

fun testApp(): TestApp = ApplicationProvider.getApplicationContext()

/** Tuesday 29 December 2026, 08:00. */
val NOW: LocalDateTime = LocalDateTime.of(2026, 12, 29, 8, 0)
