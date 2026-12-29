# Installation

Three stages: build the APK on a laptop, install it on the phone, put the AI models on the phone.
After that the phone works on its own.

**Installing by cloning the repository on the phone (Termux)** is described in
[PHONE.md](PHONE.md); it replaces stages 3 to 5 below. This page covers building, and installing
from a computer over USB.

## 1. Laptop setup (once)

You need:

- **Git**
- **JDK 17 or newer** (a full JDK with `javac`, not just a runtime)
- **Android Studio**, or the Android command-line tools, with `ANDROID_HOME` pointing at the SDK
  (Android Studio's default location is found automatically)
- About 15 GB free disk for the SDK, NDK and build output, plus about 4 GB for models

Then:

| Linux / macOS | Windows (PowerShell) |
|---|---|
| `git clone --recurse-submodules <repo>` | same |
| `scripts/setup-dev.sh` | `scripts\setup-dev.ps1` |

This installs Android platform 37.2, build tools 37.0.0, NDK r29 and CMake 3.31.6 through
`sdkmanager`, and fetches the pinned llama.cpp and whisper.cpp sources.

## 2. Build

| | Linux / macOS | Windows |
|---|---|---|
| Unit tests | `scripts/test.sh` | `scripts\test.ps1` |
| Signing key (once) | `scripts/create-keystore.sh` | `scripts\create-keystore.ps1` |
| Release APK | `scripts/build-android.sh` | `scripts\build-android.ps1` |

The APK is written to `dist/DeepranjanAI-release.apk` (about 77 MB, arm64), and the on-phone
checks for that build to `dist/DeepranjanAI-acceptance-tests.apk`. These two files are the only
build output that is committed: a phone that clones the repository installs them
([PHONE.md](PHONE.md)).

**The signing key matters.** `create-keystore` writes `release.jks` and `keystore.properties` in
the project folder. Both are ignored by git. Back them up: Android only installs an update over an
existing app if it is signed with the same key. Without `keystore.properties` the build still
works but uses the throw-away debug key.

The first build compiles llama.cpp and whisper.cpp for Android and takes several minutes; it also
downloads one prebuilt library (sherpa-onnx 1.13.8, used for the built-in Hindi voice and speaker
separation) and checks its SHA-256 before using it.

## 3. Install on the phone

1. On the phone: Settings > About phone > tap **Build number** seven times, then Settings >
   System > Developer options > turn on **USB debugging**.
2. Connect by USB and accept the prompt on the phone.
3. `scripts/deploy-android.sh` (Windows: `scripts\deploy-android.ps1`).

You can also copy the APK to the phone and open it there; Android will ask to allow installing
from that source.

## 4. Put the models on the phone

The app is useful without any model (tasks, reminders, meetings, the daily plan), but
understanding free speech, answering questions, meeting reports and voice all need models.

**Recommended: download on the laptop, copy over USB.** The phone never goes online.

```bash
scripts/install-models.sh --push          # Windows: scripts\install-models.ps1 -Push
```

This downloads the recommended set, verifies every file against its SHA-256, and copies the files to
the app's import folder. Then on the phone open **Settings > AI models > Install copied files**. The
app verifies the checksums again and installs.

Open the app once before running the script, so that its import folder exists. If Android does not
let the computer write into that folder, the script says so and copies the files to
`Download/DeepranjanAI` on the phone instead; in that case use **Install from a folder** in
Settings > AI models and choose that folder. Keep the file names unchanged: the app recognises them
and verifies them the same way.

| Model | Size | Used for |
|---|---|---|
| Gemma 4 E2B (Q4_K_M) | 3.1 GB | Understanding, answers, reports |
| EmbeddingGemma 2 (Q8) | 310 MB | Finding remembered facts by meaning |
| Whisper small, Hindi-tuned (Q5) | 190 MB | Hindi and Hinglish speech |
| Hindi voice Pratham | 67 MB | Speaking, when the phone has no offline Hindi voice |

Optional: `--only stt-turbo` (English speech and automatic language detection, 574 MB),
`--only speaker-diar` (speaker labels in meetings, 35 MB), `--only wake-tiny` (hands-free "Hey
Deep", 44 MB; the assistant button does not need it), `--only llm-qwen35-2b` (smaller, faster
language model with weaker Hindi, 1.3 GB), `--only tts-hi-priyamvada` (female voice).

**Alternative: download on the phone.** In Settings > Privacy turn **Offline lock** off, press
Download for each model in Settings > AI models, then turn the lock back on.

## 5. Check everything on the phone

This app has not been run on the physical target phone, so the first thing to do with it is the
acceptance run, which does stages 2 to 4 above and then tests every feature on the phone:

```bash
scripts/acceptance.sh --with-reboot        # Windows: scripts\acceptance.ps1 -WithReboot
```

It reports what works, what is slow and what to change, and leaves the language model tuned for
the phone. See [ACCEPTANCE.md](ACCEPTANCE.md).

### By hand

The same ground can be covered manually. [TROUBLESHOOTING.md](TROUBLESHOOTING.md) covers the
likely causes of anything that fails.

1. Open the app, enter your name, allow notifications.
2. Settings > **Reliability**: every line should be green. Allow the microphone, and set battery
   use to unrestricted (Nothing OS otherwise delays background work).
3. Settings > AI models: the four recommended models show "Installed and verified".
4. Settings > AI > **Tune for this phone**. It measures the language model at several thread counts,
   keeps the best and tells you how the assistant will feel. This number is not known in advance; see
   MODEL_SELECTION.md for what to do if it is too slow.
5. Settings > Voice > **Test voice**: you should hear Hindi.
6. Assistant: type `कल मुझे distributor से मिलना है`. A task for tomorrow should appear in Tasks.
7. Assistant: tap the microphone and say the same sentence.
8. Meetings > Record a meeting: record a minute of speech, stop, and wait for the report
   notification.
9. Turn on aeroplane mode and repeat steps 6 to 8.
10. Settings > Privacy > **Run network isolation test**: it should say PASSED.
11. Set the morning briefing time a few minutes ahead, lock the phone and wait for it.
12. Restart the phone, do not open the app, and check that the next reminder still arrives.
