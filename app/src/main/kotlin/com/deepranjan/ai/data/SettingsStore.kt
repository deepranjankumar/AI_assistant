package com.deepranjan.ai.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.deepranjan.ai.core.automation.AutomationState
import com.deepranjan.ai.core.model.PlannerSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.LocalTime

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore("settings")

enum class TtsEngineChoice(val label: String) {
    AUTO("Automatic"), SYSTEM("Phone's offline Hindi voice"), BUNDLED("Built-in Hindi voice (Piper)")
}

enum class MemoryMode(val label: String) { AUTO("Automatic"), SAVER("Memory saver"), FAST("Faster, more RAM") }

/** All user preferences. Nothing here is sensitive; personal data lives in the encrypted database. */
data class AppSettings(
    val onboarded: Boolean = false,
    val planner: PlannerSettings = PlannerSettings(),
    val speakReplies: Boolean = true,
    val speakBriefing: Boolean = true,
    val speakReminders: Boolean = true,
    val aiRecommendations: Boolean = true,
    val ttsEngine: TtsEngineChoice = TtsEngineChoice.AUTO,
    val ttsVoiceId: String = "",
    /** "auto" (Hindi or English), "hi" or "en". */
    val sttLanguage: String = "auto",
    val llmId: String = "",
    val embedId: String = "",
    val sttId: String = "",
    val threads: Int = 0,
    val contextSize: Int = 4096,
    val memoryMode: MemoryMode = MemoryMode.AUTO,
    val idleUnloadSeconds: Int = 90,
    /** While on, the app refuses to open any network connection, including model downloads. */
    val offlineLock: Boolean = true,
    val wifiOnlyDownloads: Boolean = true,
    val keepRecordings: Boolean = true,
    val speakerLabels: Boolean = true,
    val darkTheme: String = "system",
    val automation: AutomationState = AutomationState()
)

class SettingsStore(private val context: Context) {
    private object K {
        val onboarded = booleanPreferencesKey("onboarded")
        val userName = stringPreferencesKey("userName")
        val userNameHi = stringPreferencesKey("userNameHi")
        val workStart = stringPreferencesKey("workStart")
        val workEnd = stringPreferencesKey("workEnd")
        val briefingTime = stringPreferencesKey("briefingTime")
        val reviewTime = stringPreferencesKey("reviewTime")
        val defaultTaskMinutes = intPreferencesKey("defaultTaskMinutes")
        val bufferMinutes = intPreferencesKey("bufferMinutes")
        val speakReplies = booleanPreferencesKey("speakReplies")
        val speakBriefing = booleanPreferencesKey("speakBriefing")
        val speakReminders = booleanPreferencesKey("speakReminders")
        val aiRecommendations = booleanPreferencesKey("aiRecommendations")
        val ttsEngine = stringPreferencesKey("ttsEngine")
        val ttsVoiceId = stringPreferencesKey("ttsVoiceId")
        val sttLanguage = stringPreferencesKey("sttLanguage")
        val llmId = stringPreferencesKey("llmId")
        val embedId = stringPreferencesKey("embedId")
        val sttId = stringPreferencesKey("sttId")
        val threads = intPreferencesKey("threads")
        val contextSize = intPreferencesKey("contextSize")
        val memoryMode = stringPreferencesKey("memoryMode")
        val idleUnload = intPreferencesKey("idleUnloadSeconds")
        val offlineLock = booleanPreferencesKey("offlineLock")
        val wifiOnly = booleanPreferencesKey("wifiOnlyDownloads")
        val keepRecordings = booleanPreferencesKey("keepRecordings")
        val speakerLabels = booleanPreferencesKey("speakerLabels")
        val darkTheme = stringPreferencesKey("darkTheme")
        val lastBriefing = stringPreferencesKey("lastBriefingDate")
        val lastReviewPrompt = stringPreferencesKey("lastReviewPromptDate")
        val lastReviewDone = stringPreferencesKey("lastReviewDoneDate")
    }

    private fun time(p: Preferences, k: Preferences.Key<String>, d: LocalTime) = p[k]?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: d
    private fun date(p: Preferences, k: Preferences.Key<String>) = p[k]?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    val flow: Flow<AppSettings> = context.dataStore.data.map(::decode)

    private fun decode(p: Preferences): AppSettings {
        val d = AppSettings()
        return AppSettings(
            onboarded = p[K.onboarded] ?: false,
            planner = PlannerSettings(
                userName = p[K.userName] ?: d.planner.userName,
                userNameHi = p[K.userNameHi] ?: d.planner.userNameHi,
                workStart = time(p, K.workStart, d.planner.workStart),
                workEnd = time(p, K.workEnd, d.planner.workEnd),
                morningBriefingTime = time(p, K.briefingTime, d.planner.morningBriefingTime),
                eveningReviewTime = time(p, K.reviewTime, d.planner.eveningReviewTime),
                defaultTaskMinutes = p[K.defaultTaskMinutes] ?: d.planner.defaultTaskMinutes,
                bufferMinutes = p[K.bufferMinutes] ?: d.planner.bufferMinutes
            ),
            speakReplies = p[K.speakReplies] ?: d.speakReplies,
            speakBriefing = p[K.speakBriefing] ?: d.speakBriefing,
            speakReminders = p[K.speakReminders] ?: d.speakReminders,
            aiRecommendations = p[K.aiRecommendations] ?: d.aiRecommendations,
            ttsEngine = TtsEngineChoice.entries.firstOrNull { it.name == p[K.ttsEngine] } ?: d.ttsEngine,
            ttsVoiceId = p[K.ttsVoiceId] ?: "",
            sttLanguage = p[K.sttLanguage] ?: d.sttLanguage,
            llmId = p[K.llmId] ?: "",
            embedId = p[K.embedId] ?: "",
            sttId = p[K.sttId] ?: "",
            threads = p[K.threads] ?: 0,
            contextSize = p[K.contextSize] ?: d.contextSize,
            memoryMode = MemoryMode.entries.firstOrNull { it.name == p[K.memoryMode] } ?: d.memoryMode,
            idleUnloadSeconds = p[K.idleUnload] ?: d.idleUnloadSeconds,
            offlineLock = p[K.offlineLock] ?: d.offlineLock,
            wifiOnlyDownloads = p[K.wifiOnly] ?: d.wifiOnlyDownloads,
            keepRecordings = p[K.keepRecordings] ?: d.keepRecordings,
            speakerLabels = p[K.speakerLabels] ?: d.speakerLabels,
            darkTheme = p[K.darkTheme] ?: d.darkTheme,
            automation = AutomationState(date(p, K.lastBriefing), date(p, K.lastReviewPrompt), date(p, K.lastReviewDone))
        )
    }

    suspend fun get(): AppSettings = flow.first()

    suspend fun update(block: (AppSettings) -> AppSettings) {
        context.dataStore.edit { p ->
            val s = block(decode(p))          // the values being edited, read inside the same transaction
            p[K.onboarded] = s.onboarded
            p[K.userName] = s.planner.userName
            p[K.userNameHi] = s.planner.userNameHi
            p[K.workStart] = s.planner.workStart.toString()
            p[K.workEnd] = s.planner.workEnd.toString()
            p[K.briefingTime] = s.planner.morningBriefingTime.toString()
            p[K.reviewTime] = s.planner.eveningReviewTime.toString()
            p[K.defaultTaskMinutes] = s.planner.defaultTaskMinutes
            p[K.bufferMinutes] = s.planner.bufferMinutes
            p[K.speakReplies] = s.speakReplies
            p[K.speakBriefing] = s.speakBriefing
            p[K.speakReminders] = s.speakReminders
            p[K.aiRecommendations] = s.aiRecommendations
            p[K.ttsEngine] = s.ttsEngine.name
            p[K.ttsVoiceId] = s.ttsVoiceId
            p[K.sttLanguage] = s.sttLanguage
            p[K.llmId] = s.llmId
            p[K.embedId] = s.embedId
            p[K.sttId] = s.sttId
            p[K.threads] = s.threads
            p[K.contextSize] = s.contextSize
            p[K.memoryMode] = s.memoryMode.name
            p[K.idleUnload] = s.idleUnloadSeconds
            p[K.offlineLock] = s.offlineLock
            p[K.wifiOnly] = s.wifiOnlyDownloads
            p[K.keepRecordings] = s.keepRecordings
            p[K.speakerLabels] = s.speakerLabels
            p[K.darkTheme] = s.darkTheme
            fun put(k: Preferences.Key<String>, d: LocalDate?) { if (d == null) p.remove(k) else p[k] = d.toString() }
            put(K.lastBriefing, s.automation.lastBriefingDate)
            put(K.lastReviewPrompt, s.automation.lastReviewPromptDate)
            put(K.lastReviewDone, s.automation.lastReviewDoneDate)
        }
    }

    suspend fun clear() { context.dataStore.edit { it.clear() } }
}
