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
import com.deepranjan.ai.core.device.HeatPolicy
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
    /** Every half hour, the news of the user's area and business is read, and what matters is told (the only network use besides model downloads). */
    val watchAround: Boolean = true,
    /** The user's area for that, as they wrote it; empty: taken from the phone's location when allowed. */
    val watchArea: String = "",
    /** What matters to the user there (their business), in their words. */
    val watchAbout: String = "",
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
    /** How long an unused model stays in memory. It is released earlier when the phone is short of memory. */
    val idleUnloadSeconds: Int = 300,
    /** Battery temperature in °C at which AI work is stopped; 0 leaves only Android's own heat level in force. */
    val heatLimitC: Int = HeatPolicy.DEFAULT_LIMIT_C,
    /** While on, the app refuses to open any network connection, including model downloads. */
    val offlineLock: Boolean = true,
    val wifiOnlyDownloads: Boolean = true,
    val keepRecordings: Boolean = true,
    val speakerLabels: Boolean = true,
    val darkTheme: String = "system",
    /** Master switch for acting on the phone: calling, reading and answering messages, preparing email. Off until the user turns it on. */
    val phoneActions: Boolean = false,
    /** Listen for "Hey Jeno" in the background (a visible, always-on microphone service). */
    val wakeWord: Boolean = false,
    /** Spoken tasks, meetings and facts in the usual wording are saved at once, in the user's own words, without waiting for the language model. */
    val instantDictation: Boolean = true,
    /** Use the phone's own on-device speech recognition for spoken requests when the phone has it. */
    val phoneSpeech: Boolean = true,
    /** After an answer, listen a few seconds more for the next request. */
    val followUps: Boolean = true,
    /** Let the assistant sheet work on a locked phone without unlocking first. */
    val assistWhenLocked: Boolean = false,
    /** Ask "Shall I call ...?" even when the name is unambiguous. */
    val askBeforeCalling: Boolean = false,
    /** Apps whose message notifications may be read and answered, comma separated package names. */
    val messageApps: String = DEFAULT_MESSAGE_APPS,
    /** What the user calls people, one "spoken name=contact name" per line ("papa=Ramesh Kumar"). */
    val people: String = "",
    val automation: AutomationState = AutomationState()
)

const val DEFAULT_MESSAGE_APPS = "com.whatsapp,com.whatsapp.w4b"

/** The user's own names for people: spoken name (lower case) to the contact's name as saved. */
fun AppSettings.peopleMap(): Map<String, String> = people.lines().mapNotNull { l ->
    val i = l.indexOf('='); if (i <= 0) null else l.take(i).trim().lowercase() to l.drop(i + 1).trim()
}.filter { it.first.isNotBlank() && it.second.isNotBlank() }.toMap()

fun AppSettings.withPerson(spoken: String, contact: String): AppSettings =
    copy(people = (peopleMap() + (spoken.trim().lowercase() to contact.trim())).entries.joinToString("\n") { "${it.key}=${it.value}" })

fun AppSettings.withoutPerson(spoken: String): AppSettings =
    copy(people = (peopleMap() - spoken.trim().lowercase()).entries.joinToString("\n") { "${it.key}=${it.value}" })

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
        val watchAround = booleanPreferencesKey("watchAround")
        val watchArea = stringPreferencesKey("watchArea")
        val watchAbout = stringPreferencesKey("watchAbout")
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
        val heatLimit = intPreferencesKey("heatLimitC")
        val offlineLock = booleanPreferencesKey("offlineLock")
        val wifiOnly = booleanPreferencesKey("wifiOnlyDownloads")
        val keepRecordings = booleanPreferencesKey("keepRecordings")
        val speakerLabels = booleanPreferencesKey("speakerLabels")
        val darkTheme = stringPreferencesKey("darkTheme")
        val phoneActions = booleanPreferencesKey("phoneActions")
        val wakeWord = booleanPreferencesKey("wakeWord")
        val askBeforeCalling = booleanPreferencesKey("askBeforeCalling")
        val followUps = booleanPreferencesKey("followUps")
        val phoneSpeech = booleanPreferencesKey("phoneSpeech")
        val instantDictation = booleanPreferencesKey("instantDictation")
        val assistWhenLocked = booleanPreferencesKey("assistWhenLocked")
        val messageApps = stringPreferencesKey("messageApps")
        val people = stringPreferencesKey("people")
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
            watchAround = p[K.watchAround] ?: d.watchAround,
            watchArea = p[K.watchArea] ?: d.watchArea,
            watchAbout = p[K.watchAbout] ?: d.watchAbout,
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
            heatLimitC = p[K.heatLimit] ?: d.heatLimitC,
            offlineLock = p[K.offlineLock] ?: d.offlineLock,
            wifiOnlyDownloads = p[K.wifiOnly] ?: d.wifiOnlyDownloads,
            keepRecordings = p[K.keepRecordings] ?: d.keepRecordings,
            speakerLabels = p[K.speakerLabels] ?: d.speakerLabels,
            darkTheme = p[K.darkTheme] ?: d.darkTheme,
            phoneActions = p[K.phoneActions] ?: d.phoneActions,
            wakeWord = p[K.wakeWord] ?: d.wakeWord,
            askBeforeCalling = p[K.askBeforeCalling] ?: d.askBeforeCalling,
            followUps = p[K.followUps] ?: d.followUps,
            phoneSpeech = p[K.phoneSpeech] ?: d.phoneSpeech,
            instantDictation = p[K.instantDictation] ?: d.instantDictation,
            assistWhenLocked = p[K.assistWhenLocked] ?: d.assistWhenLocked,
            messageApps = p[K.messageApps] ?: d.messageApps,
            people = p[K.people] ?: d.people,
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
            p[K.watchAround] = s.watchAround
            p[K.watchArea] = s.watchArea
            p[K.watchAbout] = s.watchAbout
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
            p[K.heatLimit] = s.heatLimitC
            p[K.offlineLock] = s.offlineLock
            p[K.wifiOnly] = s.wifiOnlyDownloads
            p[K.keepRecordings] = s.keepRecordings
            p[K.speakerLabels] = s.speakerLabels
            p[K.darkTheme] = s.darkTheme
            p[K.phoneActions] = s.phoneActions
            p[K.wakeWord] = s.wakeWord
            p[K.askBeforeCalling] = s.askBeforeCalling
            p[K.followUps] = s.followUps
            p[K.phoneSpeech] = s.phoneSpeech
            p[K.instantDictation] = s.instantDictation
            p[K.assistWhenLocked] = s.assistWhenLocked
            p[K.messageApps] = s.messageApps
            p[K.people] = s.people
            fun put(k: Preferences.Key<String>, d: LocalDate?) { if (d == null) p.remove(k) else p[k] = d.toString() }
            put(K.lastBriefing, s.automation.lastBriefingDate)
            put(K.lastReviewPrompt, s.automation.lastReviewPromptDate)
            put(K.lastReviewDone, s.automation.lastReviewDoneDate)
        }
    }

    suspend fun clear() { context.dataStore.edit { it.clear() } }
}
