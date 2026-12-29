# Security and privacy

## What the app promises

1. Your data stays on the phone. There is no server, account, analytics or telemetry.
2. AI runs on the phone. No cloud AI and no external API is called.
3. What is stored is encrypted at rest.
4. The microphone is used only when you start it, and it is visible while it is on.
5. The assistant acts only on its own records.

The rest of this document says how each is enforced, how it was checked, and where the limits are.

## Network

| Measure | Where |
|---|---|
| A single class opens connections | `app/.../security/NetworkGate.kt` |
| **Offline lock**, on by default, makes that class refuse everything | Settings > Privacy |
| HTTPS only; hosts limited to the model sources (huggingface.co, github.com and their download hosts); every redirect re-checked | `NetworkGate.open` |
| Cleartext traffic disabled for the whole app | `network_security_config.xml`, manifest |
| No analytics, crash reporting, advertising or cloud SDK in the build | `gradle/libs.versions.toml` |
| A test fails the build if any other source file uses networking classes, or if such an SDK is added | `SecurityAndModelsTest` |
| In-app **network isolation test**: runs the features while reading the operating system's per-app traffic counters; passes only if zero bytes moved | Settings > Privacy |

The `INTERNET` permission exists for one purpose: downloading model files when you press Download
with the offline lock off. If you install models over USB (`scripts/install-models.sh --push`) the
app never needs the network at all.

**Limits.** The native libraries (llama.cpp, whisper.cpp, sherpa-onnx, ONNX Runtime, SQLCipher)
are compiled code; llama.cpp's helper library contains HTTP client code for its own command-line
tools, which this app never calls. The isolation test and aeroplane mode are how to confirm that
nothing is sent. The phone's own text-to-speech engine, when used, is a separate app (normally
Google's); this app only selects voices that are marked as installed on the device and not
requiring the network.

## Data at rest

| Data | Protection |
|---|---|
| Database (tasks, meetings, transcripts, memory, reports, chat) | SQLCipher: AES-256, whole file. The 32-byte passphrase is random, generated on first run. |
| Database passphrase | Stored only encrypted by an AES-256-GCM key in the **Android Keystore** (StrongBox if the phone has it, otherwise the TEE). The key cannot be exported. |
| Meeting recordings | Encrypted as they are recorded: AES-256-GCM in 64 KB chunks, each authenticated and bound to its position. Every recording has its own random key, stored in the file encrypted by the Keystore key. Processing decrypts in memory; no plain audio is written to disk. |
| Settings | Not sensitive (times, toggles, name). Plain, in app-private storage. |
| Model files | Public files, not secret. Verified by SHA-256 before use. |
| Backups | Created only by you. The encrypted database file plus its key, inside an archive encrypted with your password: PBKDF2-HMAC-SHA256 (310,000 iterations) + AES-256-GCM in authenticated chunks; truncation, reordering and edits are detected. |

Android's cloud backup and device-to-device transfer are switched off for this app
(`allowBackup="false"`, data-extraction rules excluding everything).

**Limits.**

- Encryption protects a phone that is off, locked, or having its storage read. It does not protect
  against someone using your unlocked phone, or malware with root access while the app is running.
  Use a screen lock.
- The Keystore key is not tied to biometrics, so the app opens without a prompt once the phone is
  unlocked.
- **If you uninstall the app or clear its data, the Keystore key is destroyed and the data cannot
  be recovered** except from a backup you made. A backup password cannot be recovered either.
- A backup file holds the database as it is on the phone (still encrypted) together with the key
  that opens it, all inside an archive encrypted with your password. No unencrypted copy of the
  database is written at any point. The strength of a backup is the strength of its password.
- Text shown on screen can be captured by screenshots and by accessibility services you have
  enabled.

## Microphone and recording

- Voice input records only after you tap the microphone, and a level meter shows it is live.
- A meeting recording starts only from the Record button and only after you tick "Everyone
  present knows and agrees".
- While recording, a red bar is shown on every screen of the app, a permanent notification with a
  Stop button is shown, and Android shows its own microphone indicator.
- Recording runs as a foreground service of type "microphone", which Android does not allow to
  start from the background.
- There is no wake word and no background listening.

Recording people without their knowledge may be illegal where you are. The consent step is a
reminder, not a legal safeguard.

## Model integrity

Every downloadable file is pinned to a SHA-256 in `ModelCatalog` (mirrored in `tools/models.json`;
a test checks that the two agree). A file that does not match is discarded, whether downloaded or
copied over USB. Archives are unpacked with a check that no entry escapes the model folder. Files
you import yourself have no published checksum; the app shows their SHA-256 and labels them as
imported.

## What the assistant can do

It reads and writes its own database. It has no permission and no code to send messages, make
calls, access contacts, make payments or act in other apps.

| Done at once (you asked explicitly) | Asked first |
|---|---|
| Add a task, meeting, reminder, goal | Completing a task when more than one could match |
| Remember a fact you stated | Dropping an unfinished task that looks stale |
| Complete a task that clearly matches | Turning a meeting's action items and decisions into your tasks and memory |
| Carry an unfinished task to tomorrow | Deleting anything (always a confirmation) |

Model output is never presented as fact: reports say they come from an automatic transcript,
decision support separates confirmed information, your assumptions and AI suggestions, AI-written
lessons and recommendations are labelled, and memory items carry their source.

## Deleting your data

Settings > Delete my data removes the database contents, recordings, cache and settings, and
optionally the models. Uninstalling removes everything and destroys the encryption key.

## How this was checked

| Claim | Check | Where it ran |
|---|---|---|
| Backup encryption round-trips; wrong password, tampering, truncation detected | Unit tests | Laptop |
| Recording encryption: round-trip, cut-short file readable to last chunk, damage / reordering / wrong key yield nothing | Unit tests | Laptop |
| Offline lock, HTTPS-only, host allow-list | Unit tests | Laptop |
| No networking outside `NetworkGate`; no telemetry SDKs | Source-scanning test | Laptop |
| Bad-checksum model rejected; archive path escape rejected | Unit tests | Laptop |
| Keystore encryption; database file unreadable on disk; isolation test passes | `DeviceTest` | See TESTING.md |

Not done: an independent security review, penetration testing, or a check of the phone
manufacturer's Keystore implementation.
