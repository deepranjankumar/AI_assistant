# Test results

Every result here says where it ran. Three places are possible:

| Where | What it means |
|---|---|
| **Laptop** | The development machine: x86-64 Linux, JVM. Real logic, and for the AI tests the real models through the app's own native code compiled for x86-64. Not Android hardware. |
| **Emulator** | Android 17 system image (x86-64) in the Android emulator. A real Android system; not the phone's processor. |
| **ARM emulation** | The app's native AI code compiled with the Android compiler for the phone's processor type (arm64 with SVE2) and run on the laptop under a user-mode ARM CPU emulator. The phone's instruction set; not Android, and not the phone. |
| **Phone** | The Nothing Phone (2a) Plus. |

## Summary

| Suite | Where | Result |
|---|---|---|
| Core logic (`:core:test`) | Laptop | **138 passed**, 0 failed (1.10.0) |
| Android layer on a simulated framework (`:app:testDebugUnitTest`, Robolectric) | Laptop | **72 passed**, 0 failed, one of them the 20,000-request sweep (1.10.0) |
| Spoken everyday requests through the real Hindi speech model and the rules (1.2.0) | Laptop | **20 of 20** recordings with an expected action understood; in 2 more the speech model lost the word "torch" after the wake words. Synthetic voices |
| Real models, 1.3.0 | Laptop | With Gemma 4 E2B: **13 passed** (see "Version 1.3.0" below); 1 failed only because the memory-search model file was not in the test folder; 4 skipped (their audio was not in the test folder); 2 not run (time limit) |
| The assistant by voice on Android 17 (1.2.0, debug build) | Emulator (Android 17.2, x86-64, hardware-accelerated) | **Worked**: see "Version 1.2.0 by voice" below |
| Speech output parsing (`:engine:test`) | Laptop | **1 passed** |
| Real models through the native bridge (`:engine:test` with models) | Laptop | 1.0.0: **15 passed**, 0 failed. 1.1.0: the 3 tests of streaming, interruption and spoken answers **passed** with Gemma 4 E2B; the other 14 were not repeated |
| Android build: debug APK (arm64 + x86-64), release APK (arm64, signed) | Laptop | **Builds** |
| Production models on the phone's processor type (`scripts/arm64-check.sh`) | ARM emulation | **6 of 6 checks passed** |
| On-device suite (`DeviceTest`) | Emulator (Android 17, x86-64) | **9 passed**, 0 failed |
| Acceptance run (`scripts/acceptance.sh --emulator`) | Emulator (Android 17, x86-64) | **Completes with exit code 0 and no failure** (22 report lines; the device suite inside it 9 of 9); see below for how it was run |
| Heat protection on a real Android system (the two heat checks of the acceptance run, run on their own) | Emulator (Android 17, x86-64) | **Both passed**: running model work stopped 5.1 s after the reported temperature crossed the limit; work that ignored the stop made the app end its own process after 13.5 s |
| Hearing, both model runtimes, the model's choice of actions, spoken requests | **Phone** | See "Version 1.9 and 1.10.0" below |

## What each suite covers

### Core logic: 91 tests, laptop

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
| Phone commands | "Call papa", "पापा को कॉल करो", "papa ko phone lagao" and ten more phrasings are a call; "Remind me to call the bank at 4", "bank ko call karna hai", "did papa call", "my phone is slow" and nine more are **not**; reply, read, analyse and email commands in three languages, with what to say kept in the script it was spoken in |
| Names | "पापा", "father" and "dad" find "Papa"; "शर्मा जी" finds "Sharma Ji"; "deepak" finds "दीपक भैया"; two Amits are not guessed between; an unknown name matches nobody |
| Yes and no | "ok", "हाँ", "भेज दो", "send it" are yes; "नहीं", "मत भेजो", "cancel" are no; "make it shorter" is neither |
| Wake words | The first check goes by sound ("He Deep", "Head deep", "hédip", "HD" pass; "Hello, how are you" does not); the wake words are removed from what the speech model wrote however it spelled them; overheard talk is ignored unless it is an unmistakable phone command; the listener checks each utterance once, ignores clicks, and costs nothing in silence |
| Heat protection | Work stops at the limit and stays stopped until 3 °C cooler; "off" leaves Android's own severe-heat level in force; work is not started on a hot phone; work that is running is cut off within four seconds of the limit and its half-finished result is not used; work made of several steps is stopped at every step; work that ignores the stop is reported as stuck after ten seconds (which is when the app closes its process); the user is told once when it has cooled; the messages state the measured temperature and when it works again |
| Spoken answers (1.1.0) | A quick answer is spoken once; a slow one is acknowledged after 1.8 s; sentences are spoken in order while the rest is written; a failure is reported; interrupting stops both the answer and the voice |
| Assistant sheet (1.1.0) | It opens, pauses other sound, and gives the sound back when it closes |
| Quick understanding | Reminders with a time and plain questions are understood without the model and the time is taken out of the title; incomplete reminders, requests, advice and statements are left to the model |
| Speaking while writing | Text arriving letter by letter is cut into sentences; "10.30" and "Dr." do not end one; nothing is lost or said twice |

### Android layer: 47 tests, laptop (Robolectric)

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
| Folder import | A folder handed over by the system's folder picker (a stand-in provider) is listed; a damaged model file in it is rejected; the folder itself is left untouched |
| Phone actions are opt-in | With the switch off (the default) nothing is dialled, sent or opened |
| Calling | A clear name is called in Hindi, English and Hinglish; planning sentences never place a call; two similar contacts are asked about; an unknown name is asked about once, remembered, and used afterwards; with "ask before every call" nothing is dialled before yes; a misheard sound in front of the name does not hide the contact |
| Replying | The exact draft is shown and read back; nothing is sent before yes; any other answer changes the draft; "no" sends nothing; a second "ok" does not send twice; **a yes that comes more than three minutes later sends nothing**; with no instruction and no model it asks what to say instead of inventing a reply; the reply goes to the person named; a message whose notification is gone is not answered; a reply to a group message says it goes to the whole group |
| Reading and analysing | The last message is read; without a model, analysis says so and shows the message; without notification access it explains what to allow |
| Email | The address comes from the contact; the mail app receives recipient, subject and body; the answer says the user presses Send |
| A spoken exchange | Button, request, draft read out, "ओके", sent, all by voice; silence after "Send it?" cancels and leaves no open question; endless change requests are cut off without sending |
| Real notifications | A `MessagingStyle` chat notification is parsed into sender, text and conversation; group summaries and status lines are ignored; only allowed apps are kept; the reply travels in the notification's own reply box; a message is answered at most once, also when its notification is seen again or the messenger adds the user's own reply to it; a newer message in the same chat can be answered again |
| Heat protection | The battery temperature and Android's heat level are read from what the (simulated) system reports; the limit is a setting that is kept; work is refused at the limit, allowed under it, a changed limit applies at once, and with the limit off only Android's severe level stops work; running work is stopped, a notification names the temperature, and a second one follows when the phone has cooled |

While adding these, a defect in the test setup itself was found and fixed: a background
"heartbeat" job ran inside the unit tests with the real clock, which agreed with the tests' fixed
date only on the day they were written. Background work in tests now uses the fixed test time, and
the whole suite was re-run with that date moved by a week to confirm nothing else depends on the
day (one failure, a hard-coded expected date in a test, unrelated to the clock).

### Real models: laptop

Added in 1.1.0, measured with Gemma 4 E2B, 4 threads: in one spoken answer the first sentence was
ready after 4.7 s of 13.6 s. Reading that was interrupted kept what it had read, and the answer
afterwards was identical to an uninterrupted one. The small Qwen 3.5 2B model cannot keep part of
what it has read, so on it neither the warm-up nor repeated instructions save time.


The app's own JNI bridge (`engine/src/main/cpp`), compiled for x86-64, driving the actual model
files: Gemma 4 E2B Q4_K_M, EmbeddingGemma 2 Q8, Whisper small Hindi-tuned Q5, Whisper
large-v3-turbo Q5, Silero VAD. 4 threads, 4096 context.

| Test | Result |
|---|---|
| 10 commands in Hindi, English and Hinglish to the right action, date and time | 10/10 correct. On average 60 tokens written per command, and 364 of the 421 prompt tokens were already held from the previous request (see "Reply time" below) |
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
| "Hey Jeno": 54 synthetic utterances through the app's listener, Whisper tiny, the Hindi speech model and the command rules | Noticed 54 of 54; right action for 49 of 54; first check 67 ms. On 12.3 minutes of other speech: 115 utterance starts checked, 1 passed the first check, 0 passed both |
| A chat reply written by the model | Told what to say: "Kal shaam 5 baje" (Latin letters for a Hinglish message, the stated time kept); Hindi message: "आठ बजे तक आ जाऊँगा"; no instruction: "Ok", with no invented time; "make it 6 instead of 5" applied |
| A message analysed; an email drafted | Analysis names the Rs 45,000, the held dispatch, urgency high, gist in Hindi, and suggests no promise to pay; the email says only "The quotation will come on Friday" with subject, greeting and signature |

**Reply time.** On a phone, reading the prompt costs about as much per token as writing the answer,
so the command prompt was arranged around that. The fixed instructions come first and are read once
(the model keeps them between requests); the date, time and the sentence come last. Before, the
current time stood near the top, so the whole prompt of about 400 tokens was read again whenever
the minute had changed. The model also no longer writes the Hindi confirmation (that sentence comes
from a fixed template anyway), and it is loaded when the Assistant screen opens, not when the first
request is sent. Measured on the laptop over the ten commands: about 57 new prompt tokens and 60
written tokens per command. How many seconds that is on the phone is for the acceptance run to
measure.

Model accuracy measurements (word error rates, retrieval scores, model comparison) are in
[MODEL_SELECTION.md](MODEL_SELECTION.md). Speaker separation on the two-voice synthetic meeting
found both speakers and attributed 99.2% of speaking time correctly
(`tools/speech-eval/eval_diarization.py`, laptop, Python binding of the same library and models).

## The phone's processor type, under ARM emulation

Every other AI test here executes x86-64 code. The phone executes ARM code, and on an ARMv9
processor such as the Dimensity 7350 Pro the app selects the SVE2 variant of the compute kernels
(`libggml-cpu-android_armv9.0_1.so`). `scripts/arm64-check.sh` compiles the same sources with the
Android NDK for exactly that instruction set (`armv8.6-a+dotprod+fp16+i8mm+sve2`) and runs the
**production models** through them under `qemu-aarch64 -cpu cortex-a710`, comparing against the
laptop's own results.

| Check | Result |
|---|---|
| The ARM kernels the phone would select are the ones in use | Passed: NEON, FP16, int8 matrix multiply, SVE (128-bit), dot product |
| Gemma 4 E2B: the continuation of a fixed prompt on ARM matches x86 | Passed: first 12 words identical |
| Gemma 4 E2B on ARM: four commands to valid JSON with the right action | Passed: 4 of 4 |
| EmbeddingGemma 2: ARM vectors equal x86 vectors; cross-language search ranks correctly | Passed: cosine 0.9999 on all four |
| Hindi-tuned Whisper on ARM: three spoken commands | Passed: all three word-perfect |
| Speech detection and long-audio decoding on ARM match x86 | Passed: same segments at the same times; text 91.5% identical (small numeric differences between processor types change a few words) |

What this does and does not show. It shows the ARM code computes the right answers with the real
models, which nothing else here does. It says **nothing about speed, memory or heat** (a command
took about 150 seconds under emulation), it runs static command-line builds of the engine, not the
APK's own libraries inside Android, and an emulated Cortex-A710 is a stand-in for the phone's
cores, not the same silicon. Full output: `tools/arm64-check/results/arm64_check.md`.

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

### The acceptance run on the emulator

`scripts/acceptance.sh --emulator` was then run from start to finish against the same emulator,
started the way `scripts/phone.sh test` starts it on the phone: no JDK and no Android SDK on the
path, only adb, with prebuilt APKs. It installs the app, hands it stand-in models (SmolLM2 135M,
Whisper tiny, and Whisper tiny again as the real wake-word model, whose checksum the app verifies),
runs every on-device check, measures cold start, forces deep idle, kills the process, scans for
crashes and writes the report.

Result of the final run, with the finished code: **the script ends with exit code 0 and the report
says READY; nothing failed.** (On an emulator the report judges only whether each path works, not
speed.)

| Check | Result on the emulator |
|---|---|
| Models installed and verified by the app | Passed, including the wake-word model against its published checksum |
| Language model tuned (2, 3, 4, 6 threads measured, best kept) | Ran; 6 threads chosen |
| Assistant request through the language model | Ran; a record was created |
| Speech recognition through the app | Correct on the English clip |
| Meeting: encrypted recording to report by the background worker | Report ready |
| Microphone and meeting recording service | Passed: 5 s recorded with the notification visible; file encrypted on disk and decrypts to audio |
| Briefing and reminder delivered by system alarms | Passed: 3 s and 1 s after their time |
| Every screen opens (ten sections and the model manager) | Passed |
| Network isolation with models installed | Passed: 0 bytes sent, 0 received |
| Opens as the phone's assistant | Ran: with the app set as digital assistant, the system's "show assistant" request opened the listening sheet, it stayed up, and closed by itself when nobody spoke. The previous assistant setting was restored |
| Calling a contact by name, dry run | Passed: a contact created for the check was found through Android's contacts and its number came out; nothing was dialled |
| Messages: read, draft, send only after yes | Ran: the real notification listener saw a chat notification; it was read; a reply was drafted; **nothing went out before "yes"; after it exactly the shown text was delivered through the notification's reply box**; notification access was switched off again |
| "Hey Jeno" | Ran: a recorded "Hey Jeno, call papa" was noticed; three recordings of other speech caused no wake-up; the listening service started with its notification and stopped cleanly |
| Heat protection: the AI stops at the limit | Passed (added after the complete run, run on its own): with the limit at 42 °C and the stand-in model writing, Android was told to report a battery temperature of 43 °C. The work stopped 5.1 s later (the check interval is 3 s), the model was unloaded, the notification appeared, new work was refused and the assistant said why in English and Hindi; at a reported 40 °C it was still refused, at 38 °C it worked again and the "cooled down" notification appeared. The real reading (25.0 °C) was restored |
| Heat protection, last resort | Passed (added after the complete run; this part of the script was run on its own): work that ignored every request to stop was running when the reported temperature went over the limit. Android's log shows the app's process ending 13.5 s later, and the notification "Deepranjan AI was closed: the phone is too hot" was there afterwards |
| Memory released after use | Ran: 376 MB with the stand-in model loaded, 153 MB after release |
| Device suite (encryption, encrypted database, native libraries, alarms, isolation, backup, app start, models in app) | Passed, 9 of 9 |
| Cold start, three times | Measured (38 s under software emulation; meaningless as a speed) |
| Reminder while the device is forced into deep idle | Passed: delivered, data intact |
| Reminder after the app's process is killed | Passed: the process was killed (confirmed by its process id), the reminder was delivered, data intact |
| Crash scan of the device log | Passed: no crash, no "not responding" |

How this result was obtained, exactly: the final complete run went through every check above and
then stopped in the process-kill step because of a defect in the script itself (next table). The
defect was fixed and the script was run again from the recovery stage onward (deep idle, process
kill, crash scan, report) against the same device and the same report; that is the run that ended
with exit code 0. An earlier complete run, before the phone-action checks existed, had gone from
the first line to the last without stopping. After the notification parser was changed one last
time, the call and message checks were run once more with the final build
(both passed). The two heat-protection checks were added on 30 December and run on their own with
the build that contains them; the complete script has not been run from start to finish since
they were added.

What these runs found and what was done about it:

| Finding | Kind | Action |
|---|---|---|
| "Every screen opens" timed out on the sixth screen | Test defect, and a small real gap | The test looked for the label of an "add" button, which Android hides from accessibility lookups on that kind of button. Screens now carry an identifying tag, and the four "add" buttons got a spoken label for screen readers, which they lacked |
| A failed device-suite result never reached the report, which said READY | Script defect | A `;` in the sentence ended the command on the device. Values are now quoted |
| The "process killed" check did not kill the process | Script defect | `am kill` only removes a process Android already considers idle. The script now retries, then uses `am stop-app`, and says in the report if the process could not be killed. Checked by hand: the process ends, its 20 alarm entries remain, and the app is not marked force-stopped |
| The assistant-and-isolation device test failed once a model was installed | Test defect | It required the exact wording of the rule-based parser; with a (tiny) model installed the model words the answer. It now checks that a record was created; command accuracy is judged in the acceptance run |
| The script stopped in the process-kill step | Script defect | After a successful kill there is no process id to read; the script's strict error handling took that as a failure. Fixed, with the same guard added to two similar lines (one of them on the phone-only aeroplane-mode path, which cannot be run here) |
| The assistant key (`KEYCODE_ASSIST`) did nothing on this emulator image | Property of the image | The image has no system UI that handles the key. The system's own "show assistant" request opened the sheet, which is the path the key leads to on a phone. Whether the phone's button is wired to the assistant is a phone setting and is checked by the run on the phone |

Not covered on the emulator: a live voice through the microphone (the emulator records silence),
text-to-speech (no Hindi voice there), speaker separation, model download inside the app, and any
judgement of speed or of the quality of what the models say (the stand-ins cannot understand
commands).


## Version 1.2.0 by voice, on an Android 17 emulator

The debug build was installed on an Android 17.2 emulator with the real Hindi speech model, the wake-word
model and the Hindi voice (no language model: everyday requests need none). Recorded sentences were played
into the emulator's microphone, so the app's own recording, end-of-speech detection, voice check, speech
recognition, rules, actions and speech output all ran. Voices were synthetic.

| Checked | Result |
|---|---|
| Assistant button, first use | The sheet opened over the home screen and Android asked for the microphone |
| "अभी कितने बजे हैं" | Heard correctly, answered "It is 8:05 PM", spoken, about 3 s after the last word (emulator speed, not the phone's) |
| "पाँच मिनट का टाइमर लगाओ" | "Timer set for 5 minutes"; the clock app had the timer running |
| "सुबह छह बजे का अलार्म लगा दो" | Heard as "…आलाम लगा दो"; Android reported the next alarm at 06:00 |
| "टॉर्च जला दो" | Heard as "तो जला दो"; answered "Torch on" (the emulator has no lamp to look at) |
| "कैमरा खोलो" | The camera app came to the front |
| Listening on after an answer | "Anything else?" was shown, it listened, and closed by itself after silence |
| "Hey Jeno, अभी कितने बजे हैं", no touch | The sheet opened by itself, answered, listened on, closed |
| "Hey Jeno, call papa" with no such contact | The sheet opened and asked who that is |
| Assistant button on a phone locked with a PIN | Android asked for the PIN; nothing listened before the unlock |
| Crashes or freezes of the app during the session | None in the device log |

What this found and what was changed: a recognition that had been abandoned (button pressed again) kept the
next request waiting, and is now stopped; the speech model's spellings of "torch", "alarm", "खोलो" and "बजे"
are now understood; an everyday request after "Hey Jeno" was ignored when the wake words were garbled; "who
is papa?" showed Yes / No buttons.

Not checked there: a language model (open questions), messages (WhatsApp is not on the emulator), a real
voice, a real room, speed, battery.

## Version 1.3.0: instant dictation, sums, questions on any subject

Checked on the laptop only. The emulator session above was not repeated for 1.3.0.

| Checked | Result |
|---|---|
| Sums: percentages, GST on and inside an amount, discount, profit and margin, simple interest, arithmetic, numbers said as words with lakh and crore | 27 sums exact; 12 plans, orders and stories that contain numbers left alone |
| Dictated tasks, meetings and facts understood by rules | 7 kinds saved in the user's words; 12 doubtful, conditional, past or descriptive sentences still go to the model |
| Several dictated items in one sentence | Taken apart and each saved; "दूध और ब्रेड लाना है" stays one |
| The same by voice, through the real Hindi speech model (synthetic voices) | 5 of 6 recordings: two GST sums, a percentage, a task, a meeting. In the sixth the speech model dropped the numbers of "बारह सौ पचास गुणा छत्तीस" |
| Questions outside the saved records, Gemma 4 E2B and Qwen 3.5 2B | "Capital of Australia" answered; GST input tax credit explained (correctly by Gemma, poorly by Qwen); today's gold price declined without a figure; a personal fact that is not saved still admitted |

The first version of the 1.2.0 chat instructions failed this: Gemma refused general knowledge ("no internet").
The instructions were rewritten and the tests above are from the rewritten ones.

Real-model tests with Gemma 4 E2B in this version: commands in three languages, saved answers and admitted
unknowns, general questions, evening review, decision support, meeting report, message analysis and email, chat
reply, spoken answer first, interrupted reading, streaming and cancellation, abandoned recognition, everyday
requests by voice: passed.
Not run: long meeting in a small context, language choice (they did not fit the time limit). Skipped for missing
audio or model files: memory search, three speech-fixture tests, the wake-word set.

## Version 1.4.0: other apps, writing, and a hint for the speech model

| Checked | Where | Result |
|---|---|---|
| Music, rides, news, live facts, services, nearby places, Wi-Fi and similar switches, camera: 42 requests understood, 17 plans, stories and own records left alone | Laptop | Pass |
| Requests to write something recognised (8) and told from tasks and the daily plan (8) | Laptop | Pass |
| A business plan written by Gemma 4 E2B | Laptop | About one page in 37 s, with the asked headings, the saved 45-day credit fact used, "[fill in]" for money it did not know |
| The speech model given a list of command words first ("vocabulary hint") | Laptop, 45 synthetic recordings | Lost first words came back ("दस मिनट बाद...", "बारह सौ पचास...", "हे डीप टॉर्च बंद करो"); "अलार्म", "कैमरा खोलो" written correctly. With the hint all 45 were understood. Without it, in 3 of the first 40 the needed word was lost and two reminders lost their time; the last 5 recordings were run only with the hint |
| "आज की टॉप न्यूज़ सुनाओ", "आज सोने का भाव क्या है", "अरिजीत के गाने बजाओ", "रैपिडो बुक करो" by voice | Emulator, Android 17.2 | Browser on the news page; web search (Android asked which app to use); YouTube Music; "I could not find Rapido on this phone" (it is not installed there) |
| The assistant button after an app update and after a restart | Emulator | Works after both. Once, after the emulator lost power without shutting down, Android did not start the assistant service until the next restart; Settings now says so |
| Crashes of the app | Emulator | None |

No model was fine-tuned: that needs a graphics card and recorded speech, and this laptop has neither. The
vocabulary hint above is what was done instead, and it is measured.

## Version 1.5.0: a speech model fast enough for the phone

Reported from the phone: it took many seconds to answer. Measured on two phone-like cores (see
MODEL_SELECTION.md): Whisper small needed 5.6 s for every request; the streaming model needs 0.4 s.

| Checked | Where | Result |
|---|---|---|
| The streaming model on 45 recordings, judged by the app's rules | Laptop | 43 understood. Missed: one multiplication ("छत्तीस" misheard), one "धन्यवाद" |
| The streaming model inside the app: verified import, "अभी कितने बजे हैं", "पाँच मिनट का टाइमर लगाओ", "कल बैंक जाना है" by voice | Emulator, Android 17.2 | All three right; the timer was running in the clock app; no crash |
| Wording decides instead of the model's classifying step: finished tasks, ideas to weigh, questions to explain; negations and plain remarks still go to the model | Laptop | Pass |
| Core logic / Android layer | Laptop | 112 / 57 pass |

Not checked: the phone itself. The speeds are estimates from laptop cores of similar strength.

## Version 1.5.1: English requests, patient listening, answers not cut off

Reported from the phone on 1.5.0: fast, but it did not take the whole sentence, and "play songs in youtube" got
no response. Cause: the streaming model knows Hindi only and wrote English as nonsense ("प्लेस आदमी सहन यूट्यूब").

| Checked | Where | Result |
|---|---|---|
| English sentences through the streaming Hindi model | Laptop | Nonsense for all of them: confirmed as the cause |
| Whisper tiny choosing between Hindi and English and writing the English, 22 recordings | Laptop, two phone-like cores | 1.2 s each. Language right for 17 of 20; "play songs in youtube" written as "Play songs on YouTube". The English recordings were made with a Hindi voice, so this is a rough test |
| An Indian-English streaming model (Akshatkasera007, 71 MB) as an alternative | Laptop | Not better on the same recordings ("PLAY CELLS IN U"); not adopted |
| "play songs in youtube" in English, and "अभी कितने बजे हैं", by voice in the app | Emulator, Android 17.2 | YouTube opened; the time was answered; no crash |
| Complete requests told from fragments and from nonsense; repeated sentences from the small model removed | Laptop | Pass |
| Core logic / Android layer | Laptop | 113 / 57 pass |

A fault made while writing this version (the sheet stopped listening at once) was found on the emulator and fixed
before release. Not checked: real English speech with an Indian accent, and the phone itself.

## Version 1.6.0: the phone's own speech recognition, with the words shown while speaking

| Checked | Where | Result |
|---|---|---|
| The request reaches Android's on-device recogniser for hi-IN | Emulator, Android 17.2 | Accepted ("Offline recognizer - start listening") |
| When that gives no result, the app's own models take over in the same turn | Emulator | "अभी कितने बजे हैं" answered; a 17-word Hindi sentence written complete; no crash |
| Core logic / Android layer | Laptop | 113 / 57 pass |

**Not checked, and only the phone can show it:** whether the phone has Hindi for on-device recognition, how well it
writes real speech, and whether the words appear while speaking. The emulator has no Hindi language pack.

## Version 1.6.1: spoken questions get a spoken answer only

| Checked | Where | Result |
|---|---|---|
| Spoken-only answers from Gemma 4 E2B: a saved fact, a general question, an unknown number, today's gold price | Laptop | Right, 24 to 55 tokens each; nothing invented |
| The same on two phone-like cores | Laptop | First sentence ready after 4 to 7 s, whole answer 8 to 10 s |
| Gemma 3 1B as a faster model | Laptop, two phone-like cores | 1.5 times faster, but failed three of four answer tests; not adopted |
| Core logic / Android layer | Laptop | 113 / 57 pass |

## Version 1.7.0: long speech

Reported from the phone (still on 1.5.0): long sentences were skipped, analysis did not happen, answers came half.
In 1.5.0 a pause of 0.9 s ended the recording, a sentence of more than 16 words went to the model's slow
classifying step, and a spoken answer was limited to three short sentences.

| Checked | Where | Result |
|---|---|---|
| Recording: a pause ends it after 1.4 s, after 2 s once the speaker has talked for four seconds; only a short finished order ends it early | Laptop | Pass |
| A 25-word speech with three things to do is taken apart into its three parts | Laptop | Pass |
| A long question and a long request for advice go whole to the model | Laptop | Pass |
| Gemma 4 E2B, a 30-word question about GST input credit | Laptop | Four finished Hindi sentences, 106 tokens |
| Gemma 4 E2B, a 35-word request for advice on giving a customer 60 days of credit | Laptop | Used the saved 45-day fact, named what to weigh, gave a suggestion; finished sentences. The first instructions made it answer only "not saved"; they were corrected |
| Core logic / Android layer | Laptop | 114 / 57 pass |

Not checked: on the phone, and with real long speech (the recordings are synthetic and have no pauses).

## Version 1.7.1: reported from the phone on 1.7.0

Reported: no spoken answer; 36 seconds of waiting; then "मुझे समझ नहीं आया कि आप क्या पूछ रहे हैं...".

| Change | Checked | Result |
|---|---|---|
| With no Hindi voice installed the app said nothing and showed nothing. It now uses the phone's own voice engine, and says on the sheet when it cannot speak or the media volume is at zero | Laptop tests only | Not checked with sound |
| Spoken words that fit no rule went to the model twice (classify, then answer). The model now answers straight away | Laptop | Pass |
| Misheard words: the model is told to say briefly that it did not catch it | Gemma 4 E2B | "मुझे आपका सवाल समझ नहीं आया। क्या आप कृपया इसे फिर से कह सकते हैं?" |
| Advice by voice has its own short instructions; the earlier ones broke when another line was added | Gemma 4 E2B | Gives a view and uses the saved fact, but the reasoning is shallow: "pay the supplier first" for a question about a customer's credit |
| Settings > Phone actions > "What happened in the last requests": what was heard, by which recogniser, how it was understood, how long each step took, whether it was spoken | Laptop | Compiles; not seen on a device |
| Core logic / Android layer | Laptop | 114 / 57 pass |

Why it took 36 seconds, and whether the Hindi language pack is on the phone, are not known: the record above is
there to find out.

## Version 1.8.0: twenty thousand requests of a working day

`ScenarioSweepTest` generates 20,000 spoken requests in Hindi, Hinglish and English and puts each through the
assistant with the phone replaced by recorders, checking what must be true afterwards and timing it.

| Group | Requests | What is checked |
|---|---|---|
| Sums (GST on and inside an amount, percentages, discount, plus, minus, times, divide, lakh) | about 15,100 | The exact figure |
| Dictated tasks, with and without "बहुत ज़रूरी है" | about 2,000 | One task, on the right day, no meeting made |
| Meetings | about 1,060 | One meeting at the right date and hour |
| Reminders (clock times, "in n minutes", tomorrow morning) | about 760 | One reminder at the exact time, nothing else done |
| Alarms and timers | about 670 | The exact hour and minute, or seconds |
| Apps, music, rides, news, live facts, torch, volume | about 310 | The right app or action |
| Calls, new messages, several requests in one sentence | about 250 | The right number, the right text, every part done |
| Things to remember; what is planned, pending, overdue, most urgent | 70 | Saved; answered from the records, not left to the model |
| Sentences on which nothing may happen (plans, stories, past tense); open questions; nonsense, empty and very long input | about 70 | Nothing dialled, written or opened; always an answer; no crash |

Every request that the rules should understand is also checked not to need the language model.

First run (17,712 requests): 92.4% right. It found: tasks ending in "..., बहुत ज़रूरी है" waited for the model (1,320);
"याद रखो कि ..." was not understood; "sensex kitna hai" was taken for work to do; "आज का दिन कैसा है" was saved as a
task; questions about overdue work, the briefing and the market were left to the model. After the corrections:
all requests right, none crashed, the slowest took 67 ms on the laptop.

**The same 20,352 requests inside the installed app on an Android 17 emulator** (the app's own code on Android,
the real encrypted database, alarms really scheduled for reminders): all right, none crashed, in 517 s; half
answered within 3 ms, 95 in 100 within 58 ms, the slowest in 257 ms.

**Real events on the emulator** (`RealEventsTest`, nothing replaced, checked by asking Android): an alarm for 05:00
set, a timer running in the clock app, the volume up, down and full, Camera, Settings, Chrome, YouTube, Maps and
Gmail opened, the news opened in the browser, music and a YouTube search started, "nearest ATM" in Maps, the gold
price looked up in the browser, a task, a meeting and a reminder in the encrypted database with a system alarm,
the plan answered from the records, a sum, an unknown name asked about, a plan to call placing no call. The first
run did 22 of 24: music stopped at Android's "which app?" question and the price search opened nothing; both
were corrected.

What this does not cover: the sentences are written from patterns and given as text, not spoken, so mishearing
is not in it; the language model's answers are not in it (they take seconds each); calls, WhatsApp and email are
replaced by recorders in the sweep (the emulator has no SIM, contacts or WhatsApp); and an emulator is several
times faster than the phone.

## Version 1.8.2: a question left open swallowed whatever was said next

Reported from the phone on 1.8.1: "whatever I ask, it only talks about contacts". Cause: once the assistant had
asked "who is that in your contacts?" (or "what shall I write?"), the next sentences were taken for the answer,
for up to three minutes and across openings of the sheet. The 20,000-request sweep had not found it because it
cleared open questions before every request; real use is one conversation.

| Checked | Where | Result |
|---|---|---|
| The sweep again as one long conversation: nothing reset, and before every third request a question left open | Laptop | First run 95.7% (880 requests were written into a WhatsApp message); after the correction see the figures in the run |
| A name that is not in the contacts ends the question; a request the rules know is carried out instead | Laptop | Pass |
| "इसका जवाब क्या है", "mail kaise likhte hain", "... the text ..." no longer start a reply, an email or an SMS | Laptop | Pass |
| The sheet and "Hey Jeno" begin every new request with no question open | Laptop | Compiles; checked on the emulator with the device sweep |

## Version 1.8.3: the model on the phone answers questions on any subject

Asked for: with no internet, the language model on the phone should answer whatever is asked.

| Checked | Where | Result |
|---|---|---|
| Forty questions on any subject (geography, science, history, business, tax, health, daily life, a joke) in Hindi, Hinglish and English, by the spoken-answer path, Gemma 4 E2B | Laptop | 40 right, none refused; 5 s each on four laptop threads |
| A saved fact, an unknown phone number, today's gold price, misheard words, a long question, advice | Laptop, Gemma 4 E2B | Still right: the fact is used, nothing is invented |
| "GST का काम कैसे होता है", "business plan कैसे बनाते हैं", "meeting में क्या बोलना चाहिए" were answered with the day's plan because of the words काम, plan, meeting; they now go to the model | Laptop | Pass |
| The 20,352-request sweep, one by one and as one conversation | Laptop | 20,352 and 20,350 right |

Not checked: on the phone, where each answer takes several times longer; the emulator sweep was not repeated for
this version (the change is in the model's instructions and one routing rule).

## Version 1.9 and 1.10.0: on the phone itself

From 31 December 2026 the Nothing Phone (2a) Plus was connected by cable, and everything marked **Phone** ran on
it. *Model alone* means the language model driven on the phone by a small test program with the app's own
instructions (written out of the code), without microphone or screens; the action it named was compared with what
was wanted and nothing was carried out.

### Found on the phone and changed (1.9.x)

| Found | Result after the change |
|---|---|
| The app's own streaming Hindi model heard 3 of 12 spoken requests right across a room | The phone's own on-device recognition is used: 11 of 14 right, about 1 s after the last word |
| Six silent seconds after every sentence; the word after a pause lost; room talk taken as a question | Fixed |
| Every request refused at 42 °C, which the phone reaches while charging | Limit 46 °C; hearing is never refused |
| llama.cpp on four threads wrote 2.6 tokens a second | Two threads on the two fast cores: 4.5 |
| The same Gemma 4 E2B through LiteRT-LM on the graphics chip | 11 to 12 tokens a second; used when its file is installed (MODEL_SELECTION.md) |

### The model chooses what to do (1.10.0)

The model is shown the list of what the phone can do (`core/agent/Tools.kt`, 23 actions, an example beside each)
and answers with one of them or in words. Four sets of requests were written one after another
(`engine/src/test/resources/action-requests*.tsv`). A set is **unseen** only in the run made before its results
were looked at.

| Instructions | Set | Where | Actions right | Questions answered in words |
|---|---|---|---|---|
| Action list only appended | first | Phone, LiteRT-LM | 0 of 9 ("ठीक है, मैं WhatsApp चालू कर देता हूँ", nothing done) | |
| Two kinds of reply (do, or answer) | first (40 + 48) | Phone, LiteRT-LM | 34 of 40 | 47 of 48 |
| Seven examples | **second, unseen** (30 + 6) | Phone, LiteRT-LM | **23 of 30** | 6 of 6 |
| An example beside every action | **third, unseen** (30 + 6) | Phone, LiteRT-LM | **26 of 30** | 6 of 6 |
| Final | **fourth, unseen** (25 + 6) | Phone, LiteRT-LM | **23 of 25** | 6 of 6 |
| Final | first | Phone, LiteRT-LM | 37 of 40 | 46 of 48 |
| Final | first to third; **fourth, unseen** | Laptop, llama.cpp, same model file | 95 of 100; **23 of 25** | 18 of 20; 6 of 6 |

In the app the rules look first: for the fourth set they took 14 of 25, all right, and the model 10 of the other
11: **24 of 25**. Misses left: a request acknowledged in words and not done; the battery asked about in an unusual
wording; the next song given for the song before. A message or email is opened as a draft (SECURITY.md). "bluetooth chalu karna hai" and "hotspot on karna hai" were noted as
tasks by a rule; work said without a day or hour now goes to the model first and is noted only when it names
nothing to do on the phone. Laptop: `ToolsTest` 10, `ModelChoosesTheActionTest` 8, `FastPathTest`, pass.

### Half a second instead of five (1.10.0)

Every request after the second began its answer about 5 s late, whatever its length: the runtime is quick only
with the conversation it worked on last, and each request used a copy (`clone`) of a kept one. Now a conversation
answers one request and is closed, and the next one reads the instructions straight after the answer.

| All 88 requests of the first set, phone, model alone | 1.9.3 | 1.10.0 |
|---|---|---|
| Answer begins, median | 5.3 s | 0.56 s (nine in ten within 0.63 s) |
| An action complete, median | 6.9 s | 1.6 s |
| An answer in words complete, median | 11.8 s | 6.0 s |
| Reading the next request's instructions, where nobody waits | | 4.3 s |
| Free memory | 1.5 GB | 1.6 to 2.1 GB |

Spoken end to end on the phone (1.10.0): "यार यहाँ कुछ दिख नहीं रहा, ज़रा उजाला कर दो" was heard word for word,
the model chose the torch and it came on, 5.3 s after the words. Of those, about 2 s were "एक मिनट, देख रहा हूँ",
said 1.2 s after every request and slowing the model while it was spoken; it now waits 3.5 s. Not measured again
after that change.

### English words in the bundled Hindi voice (1.10.0)

`EnglishInHindi` writes English words in Devanagari for the bundled Piper voice (30,435 words from the CMU
Pronouncing Dictionary, 815 names and business words by hand, a spelling rule for the rest). Ten Hinglish sentences
spoken and written down again by the Hindi speech model: before, most English words were lost ("मार्केटिन का बदलित यू");
after, all ten right or nearly right ("मार्केटिंग का बजट रिव्यू"). Laptop, `EnglishInHindiTest` 9, pass.

### Reported by the user on 1.10.0 and changed (1.10.0, same version)

| Report | Found | Change |
|---|---|---|
| "Hey Jeno" does nothing | The setting was off on the phone (the notification's "Stop listening" switches it off). Also, twice the wake words were caught but the request after them came out as "" from the app's own speech model, and the app then did nothing | A request not caught after "Hey Jeno" is asked for again in the assistant sheet, with the phone's own recognition. Why listening is off or stopped is now written in the app's record |
| "Play songs" opens the app but nothing plays | YouTube has no "play this" entry, so only its search results were shown; other music apps were never checked | YouTube songs go to YouTube Music when it is installed; 7 s after any player is asked, if nothing plays it is given the play key, and the result is written in the record |

Neither was tried on the phone after the change: opening other apps and the wake-word switch are left to the user.

### Reported again on 1.10.0: slow wake words, apps not opening, calls that ask first (1.10.0, same version)

Spoken on the phone through the laptop speaker, synthetic Hindi voice (Piper), the app's record read afterwards.

| Found | Change | Measured after |
|---|---|---|
| The request after the wake words was written by the app's small model ("हे दीप, बैटरी कितनी है" -> "प्रतीपेटरी कितनी है") after a 1.4 s pause, and dropped when garbled | The phone's own recognition gets the sound of every utterance live from its start (Android 13 audio source, nothing stored); an utterance that is not the wake words is dropped at once. A short complete request is ended 0.35 s after its last word. After the wake words nothing is dropped in silence: a request not made out is asked for again | "…बैटरी कितनी है": written 0.9 s after the last word, answer ready at 1.4 s. "…अभी कितने बजे हैं": answer at 1.3 s, first sound at 2.2 s. Before: answer at 2.7 s |
| The language model was unloaded after 5 idle minutes; the next question waited 16 s for loading and reading | While the wake words are on, the model on the graphics chip stays loaded (Android can still take the memory back); it is loaded when listening starts and made ready the moment the wake words are heard | Light request by the model, 17 s before, not re-measured in the same conditions |
| Wake words changed to "Hey Jeno" at the user's request | Small model, prompt and spellings; the phone's recognition is told to expect "हे जेनो" and its words count as a second opinion | Recognised in 7 of 11 tries with the synthetic voice, which the phone often writes as "हे यू कनऊ"; a real voice has not been measured |
| "Open YouTube": the phone wrote "हे यू कनऊ यूट्यूब खोलो" and no app of that name was found; every "open" read all app names (1.5 s) | An app name is also looked for in its last words; the app list is kept 5 minutes | YouTube opened; answer 0.33 s after the words were written |
| "Call X" asked for a confirmation | Placed at once (the best-matching contact, its name said); asked only when several contacts match equally, or with "Ask before every call" on | Not tried on the phone: no real call was placed |
| "Play Arijit Singh songs" | "Press play": an accessibility service the user switches on, limited to music apps and to ten seconds after a request. The app's search for the song is opened and the matching result pressed (`ResultPick`, 5 tests: never the search box or an advertisement; "अरीजीत" matches "Arijit") | Before: YouTube Music opened and stayed paused at 0:00, even after the play key. After: not yet tried on the phone, the service has to be switched on there by the user (it was, and see the row after next) |
| Reported by the user, in their own voice: "हे जेनो, operating system का roadmap GPT से तैयार करो" was heard as "गपीटी"; asked "Gemini से", the model refused ("मैं नहीं जानता"); and the roadmap should go into their goals | The model's instructions: misheard names and English words are read for what was most likely meant, and a task asked of another AI is done by the assistant itself. New action `goal_plan`: the model writes 5 to 10 steps with weeks, kept as a goal with one task per step | Laptop: `GoalPlanTest` 3, `ModelChoosesTheActionTest` (goal and its three tasks saved, in order, target date 12 weeks on). Not yet tried on the phone |
| "Play" in YouTube and Spotify, with "Press play" switched on by the user | Fixed on the way: the "Did you mean" line, Spotify's "Add … to My Library" button (it added a playlist to the user's library once) and the small player at the bottom (it resumed the last song) are never pressed; after a playlist opens, its own play button is pressed | Phone: YouTube played "Agar Tum Saath Ho (Arijit Singh)"; Spotify played "Raat Kali Ek Khwab Men Aai (Kishore Kumar)"; "हे जेनो, यूट्यूब पर अरिजीत सिंह के गाने चलाओ" played from the wake words on, about 5 s after the last word |
| "आज की टॉप दस खबरें बोल कर बताओ" (spoken to the phone) | The model had been told to say it cannot check news; it now chooses the news action, which asks Gemini in its app and reads the answer. Gemini opens inside the Google app on this phone, which is now also looked at | Phone: 11 sentences of today's news read out, 19 s after the words |
| "जीपीटी से पूछो कि …" (spoken) | New action `ask_ai`: the question is typed into ChatGPT, the answer read off its screen and spoken | Phone: ChatGPT's answer spoken 21 s after the words. The synthetic test voice was misheard ("Full Tax Paid" asked instead of "input tax credit") |
| "रैपिडो बुक करो प्रीमियम हाइट से मेरिल तक" | Requests longer than six words go to the model, whose ride action has destination and pickup; the destination is typed into the ride app, Book is left to the user | Phone, synthetic voice: heard as "रापीडो को फोन करो पेटीएम भाई से मैरिज", and the model chose a call. Not judged: needs the user's own voice |

| "5 बजे का अलार्म बंद कर दो" set an alarm (the rules saw "alarm" and "5 बजे", not "बंद") | With a model present, the rules take only what does no harm (time, date, battery, light, sound, what is playing); alarms, calls, messages, apps, music, rides are read by the model. New "switch an alarm off"; the half of the day comes from the words ("शाम"), else from the model's 24-hour time, else from the alarm that is set | Laptop: `ModelChoosesTheActionTest`. Phone: not tried (no alarms are touched in tests) |
| "बिहार में क्या चल रहा है": the model said it has no live information | An answer that says it cannot know is not spoken; the question is asked of Gemini instead | Laptop: `DoesNotKnowTest`. Phone: after the last build, not yet tried |
| YouTube already playing, "यूट्यूब पर कुमार सानू के गाने चलाओ" did nothing | YouTube's results link is used (it shrinks the playing video), what plays is paused first, a channel is never pressed, the small player's play button is never pressed, and a press that plays nothing goes back to the next result | Phone: "Mera Chand Mujhe Aaya Hai Nazar (Kumar Sanu)" playing while an Arijit Singh video had been |
| "Hey Jeno" alone (written "एज यू कनऊ") was answered with a greeting | An utterance under 1.8 s is the wake words only: the request is listened for | Phone: after the last build, not yet tried with the user's voice |

The bundled Hindi voice takes 0.4 to 1.1 s to its first sound; the phone has no offline Hindi voice of its own
installed, which would start faster.

Not checked in this version: the emulator sweep and the acceptance run; calls, messages, alarms, timers and
opening other apps on the phone (their choice was compared, not carried out).

## Not verified

These could not be checked without the phone. They are the things to look at first.

| Item | Why it matters | How to check |
|---|---|---|
| The app's own arm64 libraries inside Android | The same sources compute correctly as ARM code under emulation (above), and the APK's arm64 libraries are packaged with all their dependencies, aligned for 16 KB pages and export every entry point (checked statically). But the APK itself has only ever been installed as x86-64; its arm64 build has never run. | `scripts/acceptance.sh` |
| Speed of the language model on the Dimensity 7350 Pro | Decides whether replies take seconds or minutes | `scripts/acceptance.sh` measures and tunes it; or Settings > AI > Tune for this phone |
| Memory on 8 GB | The model may be reloaded often, or the app killed, if RAM is short | Use the app for a while; `adb shell dumpsys meminfo com.deepranjan.ai` |
| Heat and battery during long transcription | A one-hour meeting is a long, CPU-heavy job. Heat protection will pause it at the limit and continue later, but how often that happens on this phone is unknown | Record a long meeting while charging; the meeting's status line says when it was paused for heat |
| Heat protection with real heat | Every test changes the temperature Android *reports*; nothing was ever actually hot. Unknown on the phone: what the battery reads while the model works, how far it lags behind the processor, and so whether 42 °C is the right default for it. The stop itself (5.1 s on the emulator) depends on the native code noticing the stop flag, which is the same code on the phone but has not run there | `phone.sh test` repeats both checks on the phone. Then watch Settings > Heat protection during a long answer and adjust the limit |
| Microphone capture, end-of-speech detection | The recording service and the listener ran on the emulator, whose microphone delivers silence. Never ran with real sound | The acceptance run records five seconds; then just speak to it |
| Speech accuracy with a real voice in a real room | Measured only on read speech and synthetic voices | Use it; see TROUBLESHOOTING.md |
| The phone's own offline Hindi voice, and the bundled voice through the phone's speaker | Voice selection logic is untested on a device | Settings > Voice > Test voice |
| Speaker separation inside the Android app | Verified only through the Python binding of the same library | Install the optional models, record two people |
| Briefing and reminders arriving on time under Nothing OS battery management | Manufacturer behaviour differs from stock Android | Checklist steps 11-12 |
| Spoken briefing from a locked phone | Depends on Android allowing background audio at that moment | Checklist step 11 |
| Model download inside the app | The download code was not exercised against the real servers from a device (the laptop script was) | Download one small model with offline lock off |
| Backup restore through the screen | The suite verifies that a backup opens and its database is readable; the restore button itself (replace data, restart) was not exercised | Create a backup, delete data, restore |
| Windows scripts (`.ps1`) | Checked for syntax with PowerShell's parser, never executed (development was on Linux) | Run them |
| How the screens look | All ten sections and the model manager are opened by the acceptance run, on the emulator too, but its screenshots are blank there (no graphics card), so nobody has seen them drawn | The run on the phone saves a screenshot of each |
| Which button or gesture opens the assistant on the Nothing Phone | Setting the app as the digital assistant and the system's "show assistant" request work on the emulator. How Nothing OS maps the power button or a gesture to the assistant was not checked | Settings > Phone actions > Choose; then try the gesture |
| A real call | The acceptance run resolves a spoken name to the right number and stops there, on purpose. `TelecomManager.placeCall` itself has not run | Say "call" and the name of someone who will not mind |
| Real WhatsApp notifications | The listener, the parsing and the reply path are proven with a notification built like a messenger's. WhatsApp's own notifications (their titles for groups, several unread chats, business accounts) were not available to test | Ask it to read and answer a real message; check what it shows before saying yes |
| "Hey Jeno" with a real voice | Measured only with synthetic voices on the laptop, and with a recording on the emulator. Recognition of your voice, false wake-ups from a television or other people, and battery use are unknown | Switch it on for a day; Settings shows what it last heard and how often it woke |
| Android's "restricted settings" step | An app installed from a file may have notification access greyed out until "Allow restricted settings" is chosen in the app's info page. Not seen on the emulator (adb installs are exempt) | PHONE.md, step 6 |
| `scripts/phone.sh` inside Termux | Syntax-checked; its status and error paths were run in a simulated environment; package installation, the storage prompt, the installer and wireless-debugging pairing have not been executed | PHONE.md |
| "Install from a folder" with Android's real folder picker | Unit-tested against a stand-in provider only | PHONE.md, step 4 |

## Running the tests

| Command | What it runs |
|---|---|
| `scripts/test.sh` | Core, speech parsing and Android-layer tests (laptop) |
| `scripts/build-native-host.sh` then `scripts/test-ai.sh <models-dir>` | Real-model tests (laptop) |
| `scripts/test-device.sh` | On-device suite on a connected phone or running emulator |
