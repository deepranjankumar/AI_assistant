# Test results

Every result here says where it ran. Three places are possible:

| Where | What it means |
|---|---|
| **Laptop** | The development machine: x86-64 Linux, JVM. Real logic, and for the AI tests the real models through the app's own native code compiled for x86-64. Not Android hardware. |
| **Emulator** | Android 17 system image (x86-64) in the Android emulator. A real Android system; not the phone's processor. |
| **Phone** | The Nothing Phone (2a) Plus. |

## Summary

| Suite | Where | Result |
|---|---|---|
| Core logic (`:core:test`) | Laptop | **63 passed**, 0 failed |
| Android layer on a simulated framework (`:app:testDebugUnitTest`, Robolectric) | Laptop | **18 passed**, 0 failed |
| Speech output parsing (`:engine:test`) | Laptop | **1 passed** |
| Real models through the native bridge (`:engine:test` with models) | Laptop | **12 passed**, 0 failed |
| Android build: debug APK (arm64 + x86-64), release APK (arm64, signed) | Laptop | **Builds** |
| On-device suite (`DeviceTest`) | Emulator (Android 17, x86-64) | **9 passed**, 0 failed |
| Anything | **Phone** | **Not run. No physical device was available.** |

## What each suite covers

### Core logic: 63 tests, laptop

| Area | Examples of what is checked |
|---|---|
| Priority rules | Overdue beats due-today beats undated; commitments and goal links add weight with a stated reason; a blocker inherits the urgency of what waits on it; the user's own priority wins; circular dependencies do not hang |
| Day scheduling | Tasks placed around meetings inside working hours; overlapping meetings reported; dependents after blockers; timed deadlines met or flagged; over-capacity days list what did not fit; long tasks split; undated backlog never reported as "missed" |
| Briefing | Three actionable priorities (never a blocked task); every required field present; Hindi script contains greeting, priorities, meetings, commitments; an empty day says so instead of inventing tasks; planning tomorrow uses tomorrow's data |
| Dates and times | कल / परसों / आज; "कल" as yesterday only with past tense; weekdays in Hindi, English, Hinglish; अगले सोमवार; 5 January, 5 जनवरी, 15/01/2027, 5 tarikh; 3 din baad; शाम 6 बजे, साढ़े चार, sava paanch, paune 6, 4 pm, 15:45; Devanagari digits; what a speech recogniser writes (पाँच जनवरी, फ्राइडे, पीएम) |
| Understanding commands | Spoken date overrides the model's arithmetic; a date or time the user never mentioned is discarded; "chat" corrected to a decision request; keyword fallback covers each intent; fuzzy task matching acts only when unambiguous |
| Evening review | Completed tasks matched; unclear ones asked; stale tasks not carried silently (six cases); commitments and tomorrow's targets created without duplicates; report has every section; no lessons invented without a model |
| Meetings | Speaker assignment by overlap; report has every required section; short meeting in one pass; long meeting in parts within the context limit; chunker loses nothing |
| Memory search | Vectors survive storage; hybrid ranking; unrelated queries return nothing; context block marks confirmed/unconfirmed and respects its budget |
| Decision support | Confirmed facts, user assumptions and AI suggestions in separate sections, in that order |
| Automation timing | Next trigger always in the future; missed briefing caught up after a restart, once; one-off reminder fires once even if late; repeating reminders roll forward without a backlog |
| Encryption | Backup round-trip at chunk boundaries; no plaintext; wrong password, bit-flip, truncation, dropped chunk detected; recording stream readable up to the last complete chunk; reordering and wrong key yield nothing |
| Audio | Speech regions become utterance-sized chunks; over-long speech cut at the quietest moment; loudness-based fallback |

### Android layer: 18 tests, laptop (Robolectric)

These run the real application classes against Robolectric's simulation of the Android framework,
with an unencrypted in-memory or file database (the SQLCipher library and the hardware keystore do
not exist on a JVM).

| Test | What it shows |
|---|---|
| Database persistence | Every kind of record, including Hindi text, embeddings bit-for-bit and task dependencies, is intact after the database is closed and reopened |
| Data consistency | Editing a memory clears its stale embedding; deleting a project detaches its tasks; a regenerated briefing replaces the old one; "delete all" leaves nothing |
| Alarm scheduling | Briefing, review and next-reminder alarms armed at the right times, waking the device; no duplicates; changing a time re-arms |
| Recovery after reboot | With all alarms cleared, the boot receiver restores them |
| Morning briefing | Built from saved data, notification posted, Hindi script produced, delivered once per day |
| Catch-up | Briefing and a reminder missed while "off" are delivered late and marked so; nothing is delivered twice; evening prompt once |
| Repeating reminder | Fires, records it, and is armed for the next day |
| Assistant without a model | Hindi/Hinglish/English requests become a task, a meeting, a reminder, a memory; a reminder with no time is asked about, a past time refused; agenda questions answered from the database; reasoning requests say a model is needed |
| Completing tasks | Clear match completed; ambiguous match asked; "नहीं" changes nothing; "haan" completes exactly one |
| Evening review | Tasks updated, stale task asked about, report and tomorrow's plan saved |
| Network | Offline lock refuses everything; non-HTTPS and unknown hosts refused; no source file outside `NetworkGate` uses networking classes; no telemetry SDK in the build |
| Models | Catalogue well-formed; a file with the wrong checksum is rejected and not left behind; an imported model is stored with its checksum and can be removed; an archive cannot write outside its folder; script manifest matches the app catalogue |
| Settings | Survive a restart; privacy-preserving defaults |

### Real models: laptop

The app's own JNI bridge (`engine/src/main/cpp`), compiled for x86-64, driving the actual model
files: Gemma 4 E2B Q4_K_M, EmbeddingGemma 2 Q8, Whisper small Hindi-tuned Q5, Whisper
large-v3-turbo Q5, Silero VAD. 4 threads, 4096 context.

| Test | Result |
|---|---|
| 10 commands in Hindi, English and Hinglish to the right action, date and time | 10/10 correct; all 10 confirmations in Hindi |
| Answer from saved information; admit when something is not saved | Stated "45 days"; refused to invent a phone number |
| Hinglish meeting transcript to English report | Both decisions, three action items with owners (Rakesh, Amit) and deadlines, the risk; nothing invented |
| Meeting several times longer than the context window | Summarised in parts, within the limit |
| Evening review spoken in Hindi | Completed, incomplete, commitment (to Verma Traders, by Thursday resolved to the right date), tomorrow's targets |
| Decision support | Recognised the user's assumption; risks, opportunities, next steps; Hindi summary |
| Streaming, cancel, prompt-prefix reuse, over-long prompt rejected cleanly | Pass |
| Embeddings: cross-language retrieval; unrelated question returns nothing | 5/5; nothing returned |
| Hindi commands, speech to text (synthetic voices) | Word-perfect on the four checked |
| Language chosen between Hindi and English only | English sample "en", Hindi sample "hi" (never Urdu) |
| Spoken command, audio to planned item | "परसों सुबह दस बजे डॉक्टर..." became a task on the right date at 10:00 |
| Recorded meeting to report, end to end (audio, speech detection, transcription, report) | Six utterances transcribed; report has the dispatch decision, rate card and deposit actions, and the risk |

Model accuracy measurements (word error rates, retrieval scores, model comparison) are in
[MODEL_SELECTION.md](MODEL_SELECTION.md). Speaker separation on the two-voice synthetic meeting
found both speakers and attributed 99.2% of speaking time correctly
(`tools/speech-eval/eval_diarization.py`, laptop, Python binding of the same library and models).

## On an Android 17 emulator

The on-device suite (`app/src/androidTest/.../DeviceTest.kt`) was run on the Android emulator with
an **Android 17 (API 37) x86-64 system image**.

How it was run matters for reading the results. The development machine gives no access to
hardware virtualisation, so the emulator ran in pure software CPU emulation, many times slower
than a real device. Android's own watchdog kept killing the system process for being slow until
the image's timeout multiplier was raised (`ro.hw_timeout_multiplier=50`, possible because the
image is a debug build). After that the system was stable and the suite ran. Consequences:

- **Timings from the emulator mean nothing** (the language model produced 0.67 tokens per second
  there).
- It is an x86-64 system. It exercises Android itself (keystore, storage, alarms, permissions,
  library loading, the app starting), not the phone's ARM processor.

Result of the final run: **9 of 9 passed** (`OK (9 tests)`, 13 minutes).

| Test | What it shows on a real Android system | Result |
|---|---|---|
| Keystore encryption | A key generated in the Android Keystore encrypts and decrypts; ciphertext differs each time; a recording stream round-trips and a cut-short file is readable up to its last chunk; the database key is stable and never stored in the clear | Passed |
| Database file on disk | After saving a task, the database file and its write-ahead log contain neither the task text nor a plain SQLite header | Passed |
| Native AI libraries | The language-model library loads, a CPU backend is selected at run time, and the speech library runs voice-activity detection with the model bundled in the APK | Passed |
| System alarms | After scheduling, `dumpsys alarm` lists the briefing and review alarms for the app; exact alarms are permitted | Passed |
| Assistant and isolation self-test | A typed request becomes a reminder; the in-app network isolation test passes with 0 bytes sent and 0 received | Passed |
| Backup | The backup file does not contain the data in clear text; a wrong password opens nothing; with the password, the database inside opens with SQLCipher and contains the saved task | Passed |
| App starts | The main screen opens, the dashboard is drawn, and the Tasks section opens | Passed |
| Language model inside the app | A small GGUF model loads through the Android build of the native bridge, generates text, and produces JSON under a schema constraint | Passed |
| Speech recognition inside the app | A small Whisper model transcribes an English clip correctly ("And so my fellow Americans ask not what your country can do for you...") | Passed |

The last two used deliberately tiny models (SmolLM2 135M, Whisper tiny) pushed to the emulator, to
prove the Android code path. The models the app is meant to use were run on the laptop only.

What the emulator run found and what was done about it:

| Finding | Kind | Action |
|---|---|---|
| Backup export failed: it wrote a temporary unencrypted copy through SQLCipher's attach/export, and that copy was never created on Android | **Real bug** | Backup redesigned: the already-encrypted database file plus its key go into the password-encrypted archive; no unencrypted copy exists at any point. The test now opens the backup and reads the data back with SQLCipher. |
| Speech recognition crashed (segmentation fault in whisper.cpp's audio pre-processing) | Emulator artifact, as far as can be determined | The faulting instruction reads 8 bytes on a real processor; the software-emulated CPU reads 16, running past a buffer that Android places against a guard page. The same code and audio are clean under AddressSanitizer on real hardware. Auto-vectorisation is now off for whisper.cpp on x86-64 Android only (an ABI used solely by emulators). The arm64 build is unchanged. This cannot be fully confirmed without the phone. |
| "App starts" test failed after the dashboard had appeared | Test defect | The test tapped the text "Tasks", which matched both the bottom tab and the closed side menu. Fixed in the test. |

Not covered on the emulator: the microphone (the emulator had no audio input), text-to-speech,
meeting recording, speaker separation, and model download.


## Not verified

These could not be checked without the phone. They are the things to look at first.

| Item | Why it matters | How to check |
|---|---|---|
| The app on the phone's ARM processor at all | Everything ran on x86-64 (laptop and emulator). The arm64 libraries compile, are packaged with all their dependencies, are aligned for 16 KB pages and export every entry point (checked statically), but have never executed. | INSTALL.md first-run checklist, steps 1-6 |
| Speed of the language model on the Dimensity 7350 Pro | Decides whether replies take seconds or minutes | Settings > AI > Measure speed |
| Memory on 8 GB | The model may be reloaded often, or the app killed, if RAM is short | Use the app for a while; `adb shell dumpsys meminfo com.deepranjan.ai` |
| Heat and battery during long transcription | A one-hour meeting is a long, CPU-heavy job | Record a long meeting while charging |
| Microphone capture, end-of-speech detection | Never ran with a real microphone | Checklist steps 7-8 |
| Speech accuracy with a real voice in a real room | Measured only on read speech and synthetic voices | Use it; see TROUBLESHOOTING.md |
| The phone's own offline Hindi voice, and the bundled voice through the phone's speaker | Voice selection logic is untested on a device | Settings > Voice > Test voice |
| Speaker separation inside the Android app | Verified only through the Python binding of the same library | Install the optional models, record two people |
| Briefing and reminders arriving on time under Nothing OS battery management | Manufacturer behaviour differs from stock Android | Checklist steps 11-12 |
| Spoken briefing from a locked phone | Depends on Android allowing background audio at that moment | Checklist step 11 |
| Model download inside the app | The download code was not exercised against the real servers from a device (the laptop script was) | Download one small model with offline lock off |
| Backup restore through the screen | The suite verifies that a backup opens and its database is readable; the restore button itself (replace data, restart) was not exercised | Create a backup, delete data, restore |
| Windows scripts (`.ps1`) | Checked for syntax with PowerShell's parser, never executed (development was on Linux) | Run them |
| Screens beyond the dashboard and task list | Only those two are opened by an automated test; the others compile and their logic is tested, but nobody has looked at them | Use the app |

## Running the tests

| Command | What it runs |
|---|---|
| `scripts/test.sh` | Core, speech parsing and Android-layer tests (laptop) |
| `scripts/build-native-host.sh` then `scripts/test-ai.sh <models-dir>` | Real-model tests (laptop) |
| `scripts/test-device.sh` | On-device suite on a connected phone or running emulator |
