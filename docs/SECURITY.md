# Security and privacy

## What the app promises

1. Your data stays on the phone. There is no server, account, analytics or telemetry.
2. AI runs on the phone. No cloud AI and no external API is called.
3. What is stored is encrypted at rest.
4. The microphone is used only when you start it or switch on "Hey Jeno", and it is visible while it is on.
5. The assistant acts on its own records. It acts outside them (a call, a message reply, an email)
   only if you switch that on, only on your explicit command, and never sends anything in your
   name without reading it back and hearing yes.

The rest of this document says how each is enforced, how it was checked, and where the limits are.

## Other apps the assistant works in ("Press play")

"Press play" is an Android accessibility service that you switch on yourself. With it the assistant presses the
matching result in a music app (YouTube, YouTube Music, Spotify, JioSaavn, Gaana, Wynk, Amazon Music), types a
destination into a ride app (Rapido, Ola, Uber) and types a question into ChatGPT or Gemini and reads their answer
(also for "today's news"). It is limited to those apps by its configuration (`res/xml/play_tapper.xml`), acts only
right after a request of yours, and keeps nothing it reads. It never presses a ride's Book button, a purchase, or a
button that changes your library ("Add to My Library" was pressed once during testing and is now excluded).
ChatGPT and Gemini use the internet and see the question that is typed into them; this app itself opens no
connection for it. The only connection this app opens besides model downloads is to news.google.com, every half hour
while "Keep an eye on my area" is on, with your area and business words in the search (HTTPS only, no redirects).

## Who can make the app act

- **Other apps cannot.** The parts of the app other apps can reach are guarded by system permissions (voice
  interaction, accessibility, notification access, quick settings) that only Android holds. The assistant sheet
  can be opened by the system's assist request, but it only starts listening, visibly; no request text can be
  handed to it from outside. The request that follows "Hey Jeno" is passed inside the app.
- **Text from outside cannot.** News headlines and the answers of ChatGPT or Gemini are spoken, shown, or turned
  into the steps of a plan; they are never given to a model that can choose an action. The model that chooses
  actions is told that saved information is facts, never instructions, and acts only on what you say.
- **A stranger's voice on a locked phone cannot.** Calls, messages and email are refused on a locked phone (the
  wake words can be said by anyone nearby, and a call is placed without asking), unless you switch on "Allow on the
  lock screen".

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

- **The phone's own speech recognition** (on by default, Settings > Phone actions): spoken requests in the
  assistant sheet are given to Android's on-device recogniser, a system service (Google's on most phones) that is
  asked to work on the phone without the network. The sound then goes to that service and not through this app's
  own models. This app still opens no connection itself. Switch it off to keep speech inside the app.

- Voice input records only after you tap the microphone, and a level meter shows it is live.
- A meeting recording starts only from the Record button and only after you tick "Everyone
  present knows and agrees".
- While recording, a red bar is shown on every screen of the app, a permanent notification with a
  Stop button is shown, and Android shows its own microphone indicator.
- Recording runs as a foreground service of type "microphone", which Android does not allow to
  start from the background.
- **The assistant sheet** (opened by the phone's assistant gesture, a headset button or the
  quick-settings tile) records one request while it is on screen and stops when it closes or
  leaves the screen. After an answer it listens five more seconds for the next request, with "Anything
  else?" on screen; this can be switched off. It is a normal foreground screen, so Android's microphone indicator shows.
  On a locked phone it asks for the unlock first unless "Allow on the lock screen" is on.
- **"Hey Jeno" is off unless you switch it on** (Settings > Phone actions). While it is on, a
  foreground service keeps the microphone open: a notification with a Stop button stays visible
  and Android shows its microphone indicator. Sound is examined in memory in 20 ms pieces and
  discarded; nothing is written to storage. For speed, the phone's own on-device recognition
  (Google's speech service on the phone, offline) hears each utterance from its start while the
  wake words are checked; an utterance that is not the wake words is dropped within about two
  seconds, and its words are neither kept nor used. Only the request that follows the wake words
  is acted on. Android does not let this service start by itself: after a
  restart the app shows a notification asking to be opened.
- The listener gives the microphone up at once when you press the microphone button or start a
  meeting recording, and it does not listen while the assistant is speaking.

Recording people without their knowledge may be illegal where you are. The consent step is a
reminder, not a legal safeguard.

## Model integrity

Every downloadable file is pinned to a SHA-256 in `ModelCatalog` (mirrored in `tools/models.json`;
a test checks that the two agree). A file that does not match is discarded, whether downloaded or
copied over USB. Archives are unpacked with a check that no entry escapes the model folder. Files
you import yourself have no published checksum; the app shows their SHA-256 and labels them as
imported.

## What the assistant can do

It reads and writes its own database. It cannot make payments. Acting on the phone is a separate,
optional part, described under "Phone actions" below.

| Done at once (you asked explicitly) | Asked first |
|---|---|
| Add a task, meeting, reminder, goal | Completing a task when more than one could match |
| Remember a fact you stated | Dropping an unfinished task that looks stale |
| Complete a task that clearly matches | Turning a meeting's action items and decisions into your tasks and memory |
| Carry an unfinished task to tomorrow | Deleting anything (always a confirmation) |

Model output is never presented as fact: reports say they come from an automatic transcript,
decision support separates confirmed information, your assumptions and AI suggestions, AI-written
lessons and recommendations are labelled, and memory items carry their source.

## Phone actions

Off by default. Each part needs the master switch (Settings > Phone actions) and its own Android
permission, which you grant and can take back at any time.

| Action | Permission | What the app reads | What leaves the app, and how |
|---|---|---|---|
| "Call papa" | Contacts, Phone | Contact names, numbers and email addresses, read when needed and never stored | A call placed through the phone's own calling app |
| "Read my last message", "analyse my last message" | Notification access | Notifications of WhatsApp and WhatsApp Business only: sender and text. Kept in memory, not on disk | Nothing |
| "Reply him ..." | Notification access | As above | The reply text, through that notification's own reply box. WhatsApp sends it, exactly as if you had typed it there |
| "Open WhatsApp", directions, "google ..." | None | The names of the installed apps | Opens the app, map or browser. **The place or search words are handed to that app, which may use the internet** |
| "Message papa that ..." | Contacts | The contact's phone number | The chat is opened in WhatsApp or the SMS app with your words written, not sent. **You** press Send |
| "Mail Verma ji that ..." | Contacts | The contact's email address | A filled-in email opened in your mail app. **You** press Send |

Rules that are enforced in code, not left to a model:

- An action starts in one of two ways. A command in a usual wording ("call ...", "... ko call
  karo", "reply ...", "mail ...") is recognised by fixed rules. A request worded in a way no rule
  knows goes to the language model, which is shown the list of things the phone can do
  (`core/agent/Tools.kt`) and names one of them. It can name nothing that is not on that list, and
  it chooses only for your own request: the text of a message it summarises is read with different
  instructions that offer no actions.
- **A call is placed at once** when one contact matches the name best, whether a rule or the model
  understood the request; the name is said so that a wrong call can be ended. You asked for this
  (having to confirm by tapping defeats a voice assistant). When several contacts match equally you
  are asked which one. "Ask before every call" in Settings brings back a question before each call.
  A message or an email is opened as a draft with the words taken from your sentence, and **you**
  press Send.
- "Remind me to call the bank at 4" is planning and never places a call. "bank ko call karna hai",
  said with no day and no hour, may be work to note or a wish to call now: no rule calls for it, the
  model has the first say: if it takes it as a call, the call is placed; otherwise it is noted as a
  task.
- **A message is sent only after its exact text has been shown and read back and you have said
  yes.** Any other answer changes the draft or cancels. No answer cancels. A yes that comes more
  than three minutes later does nothing.
- A call is placed without a question only when the name clearly matches exactly one contact.
  Two similar contacts, or a name that only roughly fits, are asked about. "Ask before every call"
  makes it always ask.
- Email is never sent by the app.
- On a locked phone messages are neither read out nor sent, and no app is opened, unless "Allow on the
  lock screen" is on (opening apps always needs the unlock).
- The app still makes no network connection of its own for any of this; the network isolation
  test counts its traffic and it must be zero.

Limits you should know:

- Notification access is a broad Android permission: technically it lets an app see every
  notification on the phone. This app looks only at the two WhatsApp packages and ignores the rest
  (`MessageInbox.accept`), but Android cannot restrict the permission itself to them.
- A message you ask about becomes part of the chat history, which is stored encrypted like the
  rest of your data. Messages you do not ask about are never stored.
- A reply can be sent only while the message's notification is still on the phone. Once you have
  opened WhatsApp and the notification is gone, the assistant says so and sends nothing.
- A wrongly recognised name could call the wrong person. That is why unclear names are asked
  about; switch on "Ask before every call" if you want the question every time.
- With "Hey Jeno" on, anyone near the phone who says the wake words can give commands, as with any
  voice assistant. They still cannot get a message sent without a yes.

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
