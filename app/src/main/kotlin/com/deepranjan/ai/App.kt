package com.deepranjan.ai

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import com.deepranjan.ai.ai.AiRuntime
import com.deepranjan.ai.ai.Assistant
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
    val settings = SettingsStore(context)
    private val passphrase: ByteArray? = if (database == null) DatabaseKey.get(context) else null
    var db: AppDatabase = database ?: AppDatabase.openEncrypted(context, passphrase!!)
        private set
    val repo = Repository(db)
    val models = ModelManager(context)
    val ai = AiRuntime(context, models, settings, scope)
    val memory = MemoryIndex(repo, ai, settings)
    val planner = PlannerService(repo, settings, ai)
    val scheduler = AutomationScheduler(context, repo, settings)
    val speaker = HindiSpeaker(context, models, settings)
    val recorder = CommandRecorder(context)
    val backup = BackupManager(context)
    val assistant = Assistant(repo, ai, memory, planner, settings) { scheduler.scheduleReminders() }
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

    override fun onCreate() {
        super.onCreate()
        com.deepranjan.ai.engine.NativeLibs.backendDir = applicationInfo.nativeLibraryDir.orEmpty()
        Notifications.createChannels(this)
        graph = createGraph()
        // The offline lock follows the user's setting from the first moment.
        graph.settings.flow.onEach { NetworkGate.offlineLock = it.offlineLock }.launchIn(graph.scope)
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
        // The app has left the screen or the system wants memory back: release idle models rather than be killed.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) graph.ai.onMemoryPressure()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        graph.ai.onMemoryPressure()
    }
}
