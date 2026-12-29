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

Target device: Nothing Phone (2a) Plus (Dimensity 7350 Pro, 8 GB RAM), Android 17. Minimum Android 12.

## Status

| What | State |
|---|---|
| Planning, review, reports, parsing, memory search, encryption logic | Built. 63 automated tests pass on a laptop. |
| Android layer: database, alarms, restart recovery, assistant, model management | Built. 18 automated tests pass on a laptop against a simulated Android framework. |
| Real AI models through the app's own native code | Built. 12 tests with the real models pass on a laptop (x86-64). |
| Release APK (arm64) | Builds and is signed. |
| On an Android 17 emulator (x86-64, software-emulated) | 9 on-device tests pass: keystore encryption, encrypted database file, native AI libraries, alarms, isolation self-test, backup, app start, language model and speech recognition inside the app. |
| **On the actual phone** | **Not tested.** No physical device was available during development. See the first-run checklist in [docs/INSTALL.md](docs/INSTALL.md). |

[docs/TESTING.md](docs/TESTING.md) lists exactly what was run where, and what remains unverified.

## Quick start

```bash
git clone --recurse-submodules <this repository>
cd AI_Assistant
scripts/setup-dev.sh            # once: Android SDK packages, native sources
scripts/create-keystore.sh      # once: your own signing key (back it up)
scripts/acceptance.sh           # phone connected by USB: build, install, models, test everything, report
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
scripts/  Setup, build, model installation, deployment, tests (Linux/macOS .sh and Windows .ps1)
tools/    Model catalogue and the evaluation scripts and results behind the model choices
third_party/  llama.cpp and whisper.cpp (git submodules, pinned)
```
