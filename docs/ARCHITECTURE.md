# Architecture

## Principles

1. **Rules decide, the model words.** What is a priority, what fits in the day, which date "परसों"
   is, what happens to an unfinished task: all deterministic code with unit tests. The language
   model is used where language is the job: understanding a free-form sentence, answering from
   saved facts, summarising a meeting, writing a decision analysis.
2. **Nothing invented.** Plans are built only from saved records. Model answers are given only the
   user's own data and told to say when something is missing. Dates and times the user did not
   mention are discarded even if the model supplies them.
3. **Works without the model.** No model installed, model too slow, phone too hot: tasks,
   reminders, meetings, the plan, the briefing and the review still work.
4. **One model in memory at a time, and only while needed.** Loaded on demand, released when idle
   or when Android asks for memory.
5. **Same code on laptop and phone.** The native AI bridge compiles for both, so the inference
   path is tested with real models on a laptop.

## Modules

```
ANDROID APPLICATION (app)
        |
APPLICATION CORE (core)                         platform-independent Kotlin, no Android types
        |
        +---- LOCAL AI ENGINE      engine/  + app/ai/AiRuntime, ModelManager, ModelCatalog
        +---- PERSONAL MEMORY      core/memory + app/data (Room + SQLCipher) + app/ai/MemoryIndex
        +---- PLANNING ENGINE      core/planning  (PriorityEngine, DayScheduler, BriefingBuilder)
        +---- MEETING ENGINE       core/meeting + app/meeting (recording service, processor, diarizer)
        +---- VOICE ENGINE         engine/WhisperModel + app/voice (recorder, HindiSpeaker)
        +---- AUTOMATION ENGINE    core/automation + app/automation (alarms, receivers, workers)
        +---- REPORT GENERATOR     core/planning/BriefingRenderer, core/review, core/meeting, core/decision
        +---- SECURITY LAYER       core/security (backup crypto) + app/security (Keystore, NetworkGate)
```

| Module | Type | Contains |
|---|---|---|
| `core` | Kotlin/JVM library | Domain model; priority rules; day scheduler; briefing (English text + Hindi speech); Hindi/English/Hinglish date and time parser; intent interpretation and keyword fallback; evening review and carry-forward policy; meeting report and long-meeting summariser; hybrid retrieval; decision analysis; automation timing; backup encryption; audio chunk planning; all prompts and JSON schemas |
| `engine` | Kotlin/JVM library + C++ | `LlamaModel`, `LlamaEmbedder`, `WhisperModel`, `VoiceActivity`; JNI bridges `llm_jni.cpp`, `stt_jni.cpp`; one `CMakeLists.txt` for Android and desktop |
| `app` | Android application | Compose UI (10 sections), Room database on SQLCipher, settings, model manager and download worker, AI runtime, assistant orchestrator, voice, meeting recording and processing, alarms/receivers/workers, backup, network gate |

`core` and `engine` have no Android dependency. `app` depends on both.

## How a spoken command flows

```
microphone -> CommandRecorder (stops on pause) -> AiRuntime.transcribeCommand (whisper.cpp)
  -> Assistant.handle
       -> language model with a JSON-schema-constrained prompt     (if installed)
          or RuleIntentParser                                       (if not)
       -> IntentInterpreter: date/time from DateTimeParser override the model's
       -> action on the repository (task / meeting / reminder / memory / goal / completion)
          or an answer grounded in retrieved records
  -> English text on screen + Hindi sentence -> HindiSpeaker
```

Confirmations ("ठीक है दीपरंजन, ...") are Hindi templates filled with the real values, so what is
spoken always matches what was saved.

## Phone actions

```
"Hey Deep, reply him that I will come at five"
      │  WakePhrase.strip
      ▼
DeviceCommandParser (core, rules)  ──►  Reply(to = "", instruction = "I will come at five")
      │
DeviceAgent (app)
      ├─ MessageInbox.recent()          newest WhatsApp notification, held in memory
      ├─ draft: language model words the reply (or the instruction verbatim without a model)
      ├─ "Send it?"  ── pending, expires after 3 minutes ──►  yes / no / change
      └─ MessageInbox.reply()           RemoteInput into the notification's own reply action
```

`Assistant.respond` gives `DeviceAgent` the first look at every sentence. The agent answers only
when the sentence is a phone command or the answer to its own open question; everything else
falls through to the normal flow. What is recognised as a command is decided by rules in
`core/agent/DeviceActions.kt`, never by the model, so a model can neither invent a call nor be
talked into one by the text of a message it is summarising.

| Piece | Where | Notes |
|---|---|---|
| `Translit` | core | Rough Devanagari to Latin with schwa deletion, so one rule set covers Hindi, Hinglish and English and names match across scripts |
| `NameMatcher` | core | Phonetic key plus consonant frame; relation words (papa, father, dad); honorifics ignored; "unique" requires a strong match with no close rival |
| `DeviceAgent` | app | The confirmation rules; phone access behind four small interfaces so tests replace the phone |
| `AndroidContacts`, `AndroidDialer`, `AndroidMail` | app | ContactsContract; `TelecomManager.placeCall` (works from the background); `mailto:` intent, or a notification to tap when the app is not on screen |
| `MessageListener`, `MessageInbox` | app | `NotificationListenerService`; parses `MessagingStyle`; replies through the notification's `RemoteInput` action |

Opening it like the phone's assistant (`assist/`): `DeepVoiceInteractionService`,
`DeepSessionService` and a stub `RecognitionService` are what Android requires before an app can be
chosen as the "digital assistant app". When the assistant gesture fires, the session starts
`AssistActivity` (a translucent bottom sheet, also reachable through `ACTION_ASSIST`,
`ACTION_VOICE_COMMAND` and a quick-settings tile). The sheet runs one `VoiceTurn`: beep, record
until the speaker pauses, transcribe, `Assistant.handle`, speak, and listen again if the answer
was a question. `VoiceTurn` is plain Kotlin with hearing, answering and speaking passed in, so
its rules (no answer is never a yes; at most four rounds) are unit-tested with a scripted
conversation and shared with the wake-word listener. No service runs between requests.

"Hey Deep", optional (`voice/WakeWordService`, `core/agent/WakeWord.kt`):

1. `WakeCapture` follows the microphone in 20 ms frames and finds utterances by loudness against
   the room's noise level. Silence costs nothing.
2. The first 2.4 s of each utterance go to **Whisper tiny** with the spelling hint "Hey Deep,";
   `WakeGate.matches` compares what it wrote with the phrase by sound. One check per utterance.
3. If it matches, the utterance is captured to its end and transcribed by the main speech model.
   `WakeDecision` then decides: wake words only (ask for the request), a request, or a false alarm
   (ignored unless it is an unmistakable phone command).
4. The request goes through `Assistant.handle` like any other; the answer is spoken; if the
   assistant asked a question the service beeps and listens once more.

A dedicated keyword-spotting model was tried first and rejected on measurement; see
MODEL_SELECTION.md.

## Planning

`PriorityEngine.rank` scores every open task and records a reason for every point:

| Signal | Effect |
|---|---|
| Deadline | Overdue > due today > tomorrow > this week > later |
| Importance (1-5, set by user) | Proportional |
| User-set priority | Critical / high raise, low lowers |
| Commitment to someone | Raises; named in the reason |
| Linked to an active goal | Raises; more if the goal is near-term |
| Other tasks wait on it | Raises, and it inherits their urgency |
| Postponed before | Raises with each carry-over |
| Planned for today | Raises |

Each task also lands in an urgent/important quadrant. `DayScheduler.plan` then places fixed blocks
(meetings, routines), finds free time inside working hours, and fits tasks in rank order while
respecting dependencies and timed deadlines. It splits long tasks across slots and reports meeting
overlaps, deadlines that cannot be met, tasks that did not fit and tasks that cannot start.

`BriefingBuilder` combines both into the daily briefing; `BriefingRenderer` produces the English
text and the Hindi speech script.

## Memory and retrieval

- Structured data: Room entities in a SQLCipher-encrypted SQLite file.
- Each remembered fact has an embedding (EmbeddingGemma, computed on device) stored as a BLOB.
- Search is exact cosine over all facts (a personal store is thousands of items, not millions),
  blended 70/30 with IDF-weighted keyword overlap so names and amounts still match.
- EmbeddingGemma gives unrelated text a cosine of about 0.6-0.7, so the raw value is rescaled over
  the measured band (0.62-0.90) and a threshold applied. Unrelated questions return nothing and the
  assistant says it has nothing saved.
- Editing a fact clears its embedding; switching embedding model re-embeds. Without an embedding
  model, search falls back to keywords.
- `ContextBuilder` assembles the "saved information" block for the model: memory hits tagged
  confirmed/unconfirmed, open tasks, meetings, goals and decisions, within a token budget.

## Meeting pipeline

```
MeetingRecordingService (foreground, microphone type, user-started, permanent notification)
  -> 16 kHz mono PCM, encrypted in 64 KB authenticated chunks as it is written
     (per-file AES-256 key, itself encrypted by the Android Keystore key)
MeetingProcessor (WorkManager, foreground)
  -> decrypt in ~5 minute windows cut at quiet moments   (never the whole recording in memory or plain on disk)
  -> voice-activity detection (Silero, via whisper.cpp)  -> utterance-sized chunks (<= 12 s)
  -> whisper.cpp per chunk                                -> transcript segments with times
  -> optional speaker labels (pyannote segmentation + speaker embeddings, matched across windows)
  -> progress saved after every window                     (an interrupted run continues, it does not start over)
  -> transcript saved
  -> MeetingSummarizer: one pass if it fits the context, else notes per part then a combined report
  -> report saved, notification
```

Utterance-sized chunks are deliberate: the recogniser can write about 220 tokens per piece, which
Hindi in Devanagari reaches after 15-20 seconds, and the Hindi-tuned model stops after the first
sentence it hears.

## Automation

| Mechanism | Used for |
|---|---|
| `AlarmManager.setExactAndAllowWhileIdle` | Morning briefing, evening review, next reminder. Falls back to inexact if exact alarms are not permitted. |
| `BootReceiver` (boot, app update, time and time-zone change) | Re-arm alarms, catch up on anything missed, resume interrupted meeting processing |
| Periodic `WorkManager` job (6 h) | Safety net: re-arm and catch up even if an alarm was lost |
| App start / resume | Same catch-up |
| Foreground services | Meeting recording (microphone), speaking a briefing aloud (media playback), long downloads and meeting processing |

`AutomationPlanner.missed` decides what is still worth delivering late: a morning briefing until
the evening review time, an evening review prompt until midnight, a one-off reminder always
(marked late), a repeating reminder only its latest occurrence.

**Limits.** Android does not guarantee background execution. A phone that is switched off or an
app that has been force-stopped runs nothing; delivery resumes when the phone is on and, for a
force-stopped app, after it is opened again. After a reboot Android does not allow starting audio
from the background, so anything missed is delivered as a notification, not spoken. Manufacturer
battery managers can delay work unless the app's battery use is set to unrestricted.

## Model lifecycle and performance

`AiRuntime`:

- loads the language model or the speech model on first use and never both (the other is released
  first); the small embedding model can coexist;
- releases after an idle period (default 5 minutes), at once when the app leaves the screen, and
  on `onLowMemory`;
- is warmed up when the Assistant screen opens: the model is loaded and reads the fixed command
  instructions then, so the first request is not the slow one;
- runs all heavy work under the heat guard (`core/device/Heat.kt`, wired in `HeatProtection`):
  work is not started when the battery is at or above the limit set in Settings (default 42 °C)
  or Android reports severe thermal status; while work runs the reading is checked every three
  seconds, and at the limit the native abort flag is set (repeatedly, because work made of several
  steps clears it at each step), the caller gets `DeviceTooHotException` instead of a partial
  result, and every model is unloaded. Work resumes 3 °C below the limit. If the native code has
  not returned ten seconds after the abort, the app kills its own process (not during a meeting
  recording). Alarms are unaffected by that. The battery temperature is used because it is the
  only temperature an ordinary app can read; processor sensors are not accessible;
- drops to two threads when Android reports moderate thermal status;
- uses half the cores, between 2 and 4, by default (phones mix fast and slow cores); "Tune for
  this phone" in Settings, which the acceptance run also performs, measures the loaded model at
  2, 3, 4, 6 and 8 threads and keeps the fastest;
- chooses "memory saver" loading when free RAM is under 3 GB: weights stay memory-mapped from the
  file instead of being re-packed into private memory, and batches are smaller;
- keeps the evaluated prompt prefix between calls, so a repeated system prompt is not re-read.
  Prompts are laid out for this: fixed instructions first, then whatever changes (the date and
  time, saved information, the user's sentence). On a phone a few hundred prompt tokens cost as
  much time as the whole answer.

Context is 4096 tokens by default. CPU only: predictable memory, no GPU-driver dependency.

On Android the CPU backend is built once per ARM instruction-set level (armv8.0 to armv9.2) and
the best one the phone supports is chosen at run time.

## Target SDK

The app compiles against Android 17 (API 37.2) and targets API 36 behaviour. It runs on Android 17;
targeting 36 means the system applies the behaviour the app was written and tested against rather
than Android 17's newest behaviour changes, which could not be tested without a device.

## Decisions and alternatives

| Decision | Why | Alternative considered |
|---|---|---|
| llama.cpp + GGUF via own JNI | Runs the newest small models, grammar-constrained JSON, one codebase for phone and laptop | Ollama (not an Android runtime); MediaPipe/LiteRT (fewer models, no shared desktop test path) |
| whisper.cpp with a Hindi-tuned small model | Measured 12.7% word error on real Hindi vs 59% for stock small, same size and speed | Stock small (too inaccurate), large-v3-turbo (accurate, about 4x slower) |
| Phone TTS first, bundled Piper voice as fallback | Phone voice is higher quality where installed; fallback guarantees offline Hindi | Bundled only (larger app, lower quality) |
| Exact vector search in Kotlin | Enough for a personal store, no extra native dependency | sqlite-vec / FAISS |
| SQLCipher for the whole database | All tables encrypted, no per-field handling to get wrong | Field-level encryption |
| Manual dependency wiring (`AppGraph`) | Small graph, no annotation processing | Hilt |
| R8 shrinking off | JNI and prebuilt libraries; a shrink mistake would only show on a device, which was not available | Shrinking on |
