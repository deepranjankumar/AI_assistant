# Deepranjan AI

A private executive assistant for Android that plans the day, remembers what matters, records and
summarises meetings, and talks in Hindi. Everything, including the AI models, runs on the phone.
There is no account, no cloud service and no paid API.

- **Morning briefing** at 06:30: top three priorities, meetings, pending commitments, overdue work
  and what to focus on, spoken in Hindi and shown in English.
- **Assistant**: speak or type in Hindi, English or Hinglish. "कल मुझे distributor से मिलना है" becomes a
  planned task; "Remind me to call the bank at 4 pm" becomes a reminder; questions are answered from
  your own saved records.
- **Meeting mode**: record (only when you start it, with a visible indicator), transcribe offline,
  and get an English report with decisions, action items, owners, deadlines and risks.
- **Evening review**: five questions, a daily performance report, and tomorrow's plan.
- **Memory, projects, goals, tasks, reports**: stored in an encrypted database on the phone.
- **Works like the phone's assistant**: choose it as the digital assistant app and the assistant
  gesture (usually press and hold the power button) opens it listening. The microphone is on only
  for those seconds.
- **Phone actions**, when you switch them on: "call papa"; "read my last message"; "reply him that
  I will come at five", which is read back and sent only after you say yes; "analyse my last
  message"; "mail Verma ji that the quotation comes on Friday", opened filled in for you to send.
  The app itself still sends nothing over the internet.
- **Heat protection**: above a battery temperature you choose (default 42 °C) the AI work is
  stopped at once and the models are unloaded; it resumes when the phone has cooled by 3 °C.

Target device: Nothing Phone (2a) Plus (Dimensity 7350 Pro, 8 GB RAM), Android 17. Minimum Android 12.

## Status

Version 1.10.0 was measured on the phone itself (31 December 2026). The language model runs on the phone's
graphics chip (LiteRT-LM) and begins an answer half a second after the request; an action is complete in about
two seconds. The model is shown everything the phone can do and chooses the action for a request in any
wording: on requests it had never seen it chose right about nine times in ten, and together with the instant
rules 24 of 25. Spoken requests are heard by the phone's own on-device recognition. English words in an answer
are written in Hindi letters for the bundled Hindi voice. See docs/TESTING.md, "Version 1.9 and 1.10.0".

Version 1.5.0 uses a small streaming speech model for spoken requests, about fourteen times faster on the
phone's kind of processor than Whisper small (docs/MODEL_SELECTION.md). Version 1.4.0 hands music, rides, news and live facts to the apps that do them, writes documents such as a
business plan, and gives the speech model a vocabulary hint. Version 1.3.0 added instant saving of dictated work, an exact business calculator, and answers to general
questions; it was tested on a laptop, including with the real models. Version 1.2.0 added everyday requests (time, alarm, timer, torch, volume, opening apps, writing a message),
listening on after an answer, and the assistant sheet on "Hey Jeno". It was tried by voice on an Android 17
emulator (see docs/TESTING.md); the acceptance run and ARM results below are from 1.0.0 and were not repeated.

| What | State |
|---|---|
| Planning, review, reports, parsing, memory search, encryption, phone-command and name-matching and heat-protection logic, the list of the phone's actions | Built. 138 automated tests pass on a laptop. |
| Android layer: database, alarms, restart recovery, assistant, model management, phone actions and their confirmation rules, heat protection | Built. 72 automated tests pass on a laptop against a simulated Android framework. |
| Real AI models through the app's own native code | Built. 15 tests with the real models passed on a laptop (x86-64) for version 1.0.0; after the 1.1.0 change to speaking and interruption, the 3 tests that cover it were run and pass. |
| The same models as ARM code for the phone's processor type | 6 of 6 checks pass under ARM CPU emulation on a laptop. |
| Release APK (arm64) and its on-phone tests | Built, signed, committed in `dist/`. |
| On an Android 17 emulator (x86-64, software-emulated) | The whole acceptance run passes there, started the way Termux starts it on the phone: install, models, every feature check including the assistant sheet, a dry-run call, a message reply sent only after "yes", the wake-word listener, encryption, alarms, deep idle, process kill, crash scan; exit code 0. Speed is not judged there. |
| **On the actual phone** (Nothing Phone (2a) Plus, Android 17) | The release app runs there. Measured on it: hearing, both runtimes of the language model, the model's choice of actions (the model alone, nothing carried out), and a few spoken requests end to end. Not done on it: the acceptance run, the on-device test suite, calls, messages, alarms and opening other apps by test. |

[docs/TESTING.md](docs/TESTING.md) lists exactly what was run where, and what remains unverified.

## Quick start

The app is built on a development computer, kept in GitHub together with the finished APK, and
reaches the phone by cloning the repository in Termux. Nothing is built on the phone.

**On the phone (Termux):**

```bash
pkg update -y && pkg install -y git
git clone --depth 1 <this repository> deepranjan-ai && cd deepranjan-ai
bash scripts/phone.sh            # installs the app, downloads and verifies the models (6 GB, once)
bash scripts/phone.sh connect    # optional: let Termux control the phone, then
bash scripts/phone.sh test       #   check every feature on the phone and get a report
bash scripts/phone.sh update     # later: pull and install a new version
```

See [docs/PHONE.md](docs/PHONE.md).

**On the development computer:**

```bash
git clone --recurse-submodules <this repository>
cd AI_Assistant
scripts/setup-dev.sh            # once: Android SDK packages, native sources
scripts/create-keystore.sh      # once: your own signing key (back it up)
scripts/test.sh                 # unit tests
scripts/build-android.sh        # writes dist/DeepranjanAI-release.apk and its on-phone tests; commit and push them
scripts/acceptance.sh           # alternative to Termux: phone connected by USB, build, install, models, test everything
```

On Windows use the `.ps1` script of the same name in PowerShell.

`acceptance` is the one command that matters: it builds the release app, installs it with the
production models, runs every feature on the phone itself with aeroplane mode on, tunes the
language model for the phone, and writes `dist/acceptance/report.md` saying what works, what is
slow and what to change. See [docs/ACCEPTANCE.md](docs/ACCEPTANCE.md). After it, the phone needs
neither the laptop nor the internet.

The individual steps are also available on their own: `test`, `build-android`, `deploy-android`,
`install-models`, `test-device`.

## Documentation

| Document | For |
|---|---|
| [docs/PHONE.md](docs/PHONE.md) | Getting the app onto the phone by cloning in Termux; updating; testing on the phone itself |
| [docs/ACCEPTANCE.md](docs/ACCEPTANCE.md) | The one-command run that installs and tests everything on the phone |
| [docs/INSTALL.md](docs/INSTALL.md) | Building, installing, getting the models onto the phone, first-run checklist |
| [docs/USER_MANUAL.md](docs/USER_MANUAL.md) | Using the app day to day |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | How it is built and why |
| [docs/MODEL_SELECTION.md](docs/MODEL_SELECTION.md) | Which models were chosen, with the measurements |
| [docs/SECURITY.md](docs/SECURITY.md) | What is protected, how, and the limits |
| [docs/TESTING.md](docs/TESTING.md) | Test results, separated by where they ran |
| [docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md) | When something does not work |
| [docs/THIRD_PARTY.md](docs/THIRD_PARTY.md) | Libraries, models and their licences |

## Layout

```
core/     Platform-independent logic (Kotlin/JVM): planning, parsing, review, reports, retrieval, encryption
engine/   Native AI bridge: llama.cpp + whisper.cpp behind JNI, built for Android and for desktop tests
app/      Android application: Compose UI, encrypted Room database, alarms, services, model manager
scripts/  Setup, build, model installation, deployment, tests (Linux/macOS .sh and Windows .ps1); phone.sh for Termux
dist/     The two committed build outputs the phone installs: the release APK and its on-phone tests
tools/    Model catalogue and the evaluation scripts and results behind the model choices
third_party/  llama.cpp and whisper.cpp (git submodules, pinned)
```
