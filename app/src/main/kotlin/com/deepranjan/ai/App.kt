package com.deepranjan.ai

import com.deepranjan.ai.agent.AndroidContacts
import com.deepranjan.ai.agent.AndroidDialer
import com.deepranjan.ai.agent.AndroidMail
import com.deepranjan.ai.agent.AndroidPhoneControl
import com.deepranjan.ai.agent.DeviceAgent
import com.deepranjan.ai.agent.QuickAgent
import com.deepranjan.ai.agent.MessageInbox
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import com.deepranjan.ai.ai.AiRuntime
import com.deepranjan.ai.ai.Assistant
import com.deepranjan.ai.ai.HeatProtection
import com.deepranjan.ai.ai.MemoryIndex
import com.deepranjan.ai.ai.ModelManager
import com.deepranjan.ai.ai.PlannerService
import com.deepranjan.ai.ai.ReviewService
import com.deepranjan.ai.automation.AutomationRunner
import com.deepranjan.ai.automation.AutomationScheduler
import com.deepranjan.ai.automation.Notifications
import com.deepranjan.ai.core.model.MeetingStatus
import com.deepranjan.ai.data.AppDatabase
import com.deepranjan.ai.data.Repository
import com.deepranjan.ai.data.SettingsStore
import com.deepranjan.ai.meeting.MeetingProcessor
import com.deepranjan.ai.meeting.MeetingRecordingService
import com.deepranjan.ai.security.BackupManager
import com.deepranjan.ai.security.DatabaseKey
import com.deepranjan.ai.security.NetworkGate
import com.deepranjan.ai.voice.CommandRecorder
import com.deepranjan.ai.voice.HindiSpeaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.io.File

/** Everything the app is made of, created once per process. */
class AppGraph(val context: Context, database: AppDatabase? = null) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** The time background work goes by. Tests replace it, so that nothing depends on the day they are run. */
    @Volatile var clock: () -> java.time.LocalDateTime = { java.time.LocalDateTime.now() }
    val settings = SettingsStore(context)
    private val passphrase: ByteArray? = if (database == null) DatabaseKey.get(context) else null
    var db: AppDatabase = database ?: AppDatabase.openEncrypted(context, passphrase!!)
        private set
    val repo = Repository(db)
    val models = ModelManager(context)
    /** Stops AI work when the phone is hotter than the limit in Settings. */
    val heat = HeatProtection.create(context, settings, scope)
    val ai = AiRuntime(context, models, settings, scope, heat)
    val memory = MemoryIndex(repo, ai, settings)
    val planner = PlannerService(repo, settings, ai)
    val scheduler = AutomationScheduler(context, repo, settings)
    val speaker = HindiSpeaker(context, models, settings)
    /** The last few spoken requests: what was heard, how it was understood, how long each step took. Kept in memory only. */
    val trace = java.util.concurrent.ConcurrentLinkedDeque<String>()
    fun note(line: String) {
        trace.addFirst(java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")) + "  " + line)
        while (trace.size > 24) trace.pollLast()
        android.util.Log.i("DEEP", line)            // the same record for a computer connected by USB: adb logcat -s DEEP
    }
    init { ai.note = ::note }
    val recorder = CommandRecorder(context)
    /** The phone's own speech recognition, where the phone has one that works on the device. */
    val phoneSpeech = com.deepranjan.ai.voice.PhoneSpeech(context) { recorder.showLevel(it) }
    val backup = BackupManager(context)
    /** Acts on the phone when told to (calls, message replies, email). Off until switched on in Settings. */
    val deviceAgent = DeviceAgent(AndroidContacts(context), AndroidDialer(context), MessageInbox.also { it.init(context) }, AndroidMail(context), ai, settings,
        locked = { context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked })
    /** Time, alarms, torch, opening apps: the everyday requests. */
    val quickAgent = QuickAgent(AndroidPhoneControl(context), settings)
    /** Drops every question that is still open: silence is never a yes. */
    fun cancelQuestions() { deviceAgent.cancelPending(); quickAgent.cancelPending() }
    val assistant = Assistant(repo, ai, memory, planner, settings, deviceAgent, quickAgent) { scheduler.scheduleReminders() }
    /** ChatGPT and Gemini in their own apps, for questions, plans and today's news. */
    val otherAi = com.deepranjan.ai.agent.OtherAi(context).also { o ->
        assistant.otherAi = o
        quickAgent.lookUp = { query ->
            o.anyApp(com.deepranjan.ai.core.agent.OtherAiAnswer.apps.getValue("gemini"))?.let { app ->
                o.ask(app, "$query\n(Answer in 2-3 short sentences in simple Hinglish, with today's figures if asked.)")?.let { answer ->
                    com.deepranjan.ai.ai.AssistantReply("${o.label(app)}: $answer", com.deepranjan.ai.core.agent.OtherAiAnswer.forSpeech(answer).take(700), endsTurn = true)
                }
            }
        }
        quickAgent.news = {
            o.anyApp(com.deepranjan.ai.core.agent.OtherAiAnswer.apps.getValue("gemini"))?.let { app ->
                o.ask(app, "आज भारत की 10 सबसे बड़ी खबरें बताओ: हर खबर एक छोटी लाइन में, numbered, आसान हिंदी में।")?.let { answer ->
                    com.deepranjan.ai.ai.AssistantReply("Today's news, from ${o.label(app)}:\n$answer", "आज की खबरें। " + com.deepranjan.ai.core.agent.OtherAiAnswer.forSpeech(answer).take(1200), endsTurn = true)
                }
            }
        }
    }
    val review = ReviewService(repo, ai, planner, settings) { scheduler.scheduleReminders() }

    fun databasePassphrase(): ByteArray = passphrase ?: ByteArray(0)

    /** Recordings whose processing was interrupted (phone restarted, process killed) are picked up again. */
    suspend fun resumeUnfinishedMeetings() {
        val recordingNow = MeetingRecordingService.state.value.recording
        for (m in repo.allMeetings()) when (m.status) {
            MeetingStatus.RECORDED, MeetingStatus.PROCESSING -> MeetingProcessor.enqueue(context, m.id)
            // A recording that was cut off by a crash or a dead battery still has its audio up to that point.
            MeetingStatus.RECORDING -> if (!recordingNow) {
                val audio = m.audioPath?.let(::File)
                if (audio != null && audio.isFile && audio.length() > 1024) {
                    repo.saveMeeting(m.copy(status = MeetingStatus.RECORDED), "The recording was interrupted; what was captured is being processed.")
                    MeetingProcessor.enqueue(context, m.id)
                } else repo.saveMeeting(m.copy(status = MeetingStatus.FAILED), "The recording was interrupted before any audio was saved.")
            }
            else -> {}
        }
    }

    /** Copies the small voice-activity model shipped inside the app to a path the native code can open. */
    fun installBundledAssets() {
        val target = ai.vadModel
        if (target.isFile && target.length() > 0) return
        runCatching {
            target.parentFile?.mkdirs()
            context.assets.open("ggml-silero-v6.2.0.bin").use { input -> target.outputStream().use { input.copyTo(it) } }
        }
    }
}

open class App : Application() {
    lateinit var graph: AppGraph
        protected set

    /** Replaced in JVM tests, where the hardware keystore and the SQLCipher library do not exist. */
    protected open fun createGraph(): AppGraph = AppGraph(this)
    protected open val runStartupWork: Boolean = true

    /** Whether one of the app's screens is showing. Android allows opening another app's screen only then. */
    @Volatile var inForeground: Boolean = false
        private set
    private var startedActivities = 0

    override fun onCreate() {
        super.onCreate()
        com.deepranjan.ai.engine.NativeLibs.backendDir = applicationInfo.nativeLibraryDir.orEmpty()
        Notifications.createChannels(this)
        graph = createGraph()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) { startedActivities++; inForeground = true }
            override fun onActivityStopped(a: android.app.Activity) { startedActivities = (startedActivities - 1).coerceAtLeast(0); inForeground = startedActivities > 0 }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
        // Which apps' message notifications may be read follows the setting.
        graph.scope.launch { graph.settings.flow.collect { s -> MessageInbox.allowedApps = s.messageApps.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet() } }
        // The offline lock follows the user's setting from the first moment.
        graph.settings.flow.onEach { NetworkGate.offlineLock = it.offlineLock; NetworkGate.newsAllowed = it.watchAround }.launchIn(graph.scope)
        if (runStartupWork) graph.scope.launch(Dispatchers.IO) {
            graph.installBundledAssets()
            graph.models.importDir              // creates the folder that scripts/install-models pushes into
            graph.scheduler.scheduleAll()
            AutomationRunner(this@App, graph).catchUp(maySpeak = false)
            graph.resumeUnfinishedMeetings()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) graph.ai.onLeftScreen()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        graph.ai.onMemoryPressure()
    }
}
