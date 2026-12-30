# Acceptance run

One command that takes the app from source to a verdict on your phone:

```bash
scripts/acceptance.sh                # Windows: scripts\acceptance.ps1
```

Connect the phone by USB with USB debugging on, keep it unlocked and plugged in, and run it. It
takes roughly 30 to 60 minutes the first time, most of it downloading and copying the models
(about 3.7 GB) and measuring the language model.

It ends with a report that says **READY**, **WORKS with some things slower than the target**, or
**NOT READY**, and for anything that is not a plain pass, what to change.

## What it does

| Stage | What happens |
|---|---|
| 1. Laptop | Runs the unit tests (logic and the Android layer) |
| 2. Build | Builds the **release** app, the one that ships, and its device tests, signed with your key |
| 3. Install | Installs both on the phone |
| 4. Models | Downloads the recommended models on the laptop, verifies each SHA-256, copies them to the phone; the app verifies them again when installing |
| 5. Offline | Switches aeroplane mode on, so everything after this is proven to work with no network (put back afterwards) |
| 6. On the phone | Runs every feature through the app's own code, with the production models (table below) |
| 7. Start-up | Opens the app from cold three times and averages the time |
| 8. Recovery | Sets a reminder, then (a) forces the phone into deep idle, (b) kills the app's process; with `--with-reboot` also (c) restarts the phone. Each time it checks that the reminder was still delivered and the data is intact |
| 9. Crash scan | Looks through the device log for any crash or "not responding" report from the app |
| 10. Report | Writes `dist/acceptance/report.md`, `report.json` and a screenshot of every screen |

### What is checked on the phone

| Check | How | Target for "smooth" |
|---|---|---|
| Device | Model, processor, Android version, RAM, storage, battery, temperature state; must be arm64 | |
| Models | The files copied over are verified and installed by the app itself | all installed |
| Language model speed | The app's tuning step measures generation at 2, 3, 4, 6 and 8 threads, keeps the best, and switches on memory saver if RAM is short | at least 4 tokens/second (below 2 is a failure) |
| Assistant | Five real requests in Hindi, Hinglish and English: a task for tomorrow, a meeting at 18:00, a reminder at 16:00, a fact to remember, and a question answered from that fact, with Hindi spoken replies | all correct; median 20 s or less |
| Speech recognition | Three recorded Hindi commands transcribed by the installed speech model | all correct; no slower than real time |
| Meeting | A 35-second two-voice Hinglish recording is stored encrypted exactly as the recorder writes it, then processed by the background worker into an English report | transcript and decision correct; at most 4x its length |
| Microphone | The real recording service records five seconds with its notification showing; the file is checked to be encrypted and to contain sound | recorded and encrypted |
| Hindi voice | Which voice is in use; speaks one test sentence aloud | an offline Hindi voice exists and speaks |
| Alarms | Sets the briefing time and a reminder about a minute ahead and waits for the system alarm to deliver both | within 20 s |
| Screens | Opens all ten sections and the model manager from the menu and takes a screenshot of each | all open |
| Assistant button | Makes the app the phone's digital assistant for a moment, sends the assistant key, and checks that the listening sheet opens; then puts the previous assistant back | opens; 1.5 s or less |
| Calling by name | Looks up a contact by its spoken name through the phone's contacts and checks the right number comes out. **Nothing is dialled** | right number |
| Messages | Posts a stand-in chat notification, has it read, drafts a reply, checks that nothing is sent before "yes" and exactly the draft is sent after it | sent only after yes; draft in 20 s or less |
| "Hey Deep" (only if the optional wake-word model is installed) | Plays a recorded "Hey Deep, call papa" and other speech to the listener's own code; starts and stops the listening service | noticed, no false wake-up; 0.7 s or less per check |
| Heat protection | While the language model is writing, the phone is told to report a battery temperature one degree above the limit (only the reported number changes; nothing is heated, and the real reading is restored). Checks that the work stops, the model is unloaded, a notification appears, new work is refused, and it works again after "cooling" | stops; within 6 s |
| Heat protection, last resort | Work that ignores every request to stop is started and the reported temperature is raised over the limit. The app must end its own process and leave a notification saying why | process ended, notification present |
| Offline | The in-app isolation test with the language model running: bytes sent and received must be zero | 0 and 0 |
| Memory | App memory with the model loaded, and after release | released; under 5.5 GB loaded |
| Encryption and storage | Keystore encryption, encrypted database file, backup opens only with its password | all pass |
| Start-up | Cold start time | 3 s or less |
| Deep idle, process kill, restart | Reminder still delivered | delivered |
| Crashes | None in the device log | none |

A check that works but misses its target is reported as **SLOW**, not as a failure, with the
setting to change. A check that does not work is **FAIL**.

## What it does to the phone

- Installs or updates the app (your data in it is kept) and copies the models.
- Switches aeroplane mode on for the run and restores it.
- Speaks one Hindi sentence and records five seconds of sound, which it deletes.
- Creates a few test records (tasks, a meeting, reminders, a memory) and removes them again.
- Allows the app to read contacts (needed for calling by name; you can take it back in Android's settings). It reads them only to look one name up, and **never places a call**.
- Switches notification access on for the message check and off again, unless you had already switched it on.
- Makes the app the digital assistant for a few seconds and puts your previous assistant back. Choosing it permanently is left to you.
- Beeps and listens for a few seconds when the assistant sheet and the listening service are tried.
- Makes the phone *report* a battery temperature just above your heat limit, twice, for under a
  minute each time, and puts the real reading back. Nothing is heated. The second time the app
  closes itself, which is the point of that check. If the run is interrupted at that moment and the
  battery display looks wrong afterwards, `adb shell dumpsys battery reset` (or a restart) restores it.
- Leaves the language model **tuned for the phone** (thread count, and memory saver if needed).
- With `--with-reboot`: restarts the phone once and asks you to unlock it.

## Options

| Option (`.ps1` form) | Effect |
|---|---|
| `--with-reboot` (`-WithReboot`) | Also test recovery after a restart (adds about 6 minutes; you unlock the phone when asked) |
| `--skip-models` (`-SkipModels`) | The models are already on the phone |
| `--skip-laptop` (`-SkipLaptop`) | Skip the laptop unit tests |
| `--skip-build` (`-SkipBuild`) | Use the APKs already built |
| `--keep-network` (`-KeepNetwork`) | Do not switch aeroplane mode on |
| `--prebuilt` (`-Prebuilt`) | Use the two APKs committed in `dist/` instead of building. Needs only adb, no JDK or Android SDK |
| `--emulator` (`-Emulator`) | Run against an emulator with tiny stand-in models. This checks that the run itself works; it cannot judge speed, and a tiny model cannot understand commands |

More than one device connected: set `ANDROID_SERIAL` to the phone's serial from `adb devices`.

## Reading the result

```
# Acceptance report

**WORKS, with 1 thing(s) slower than the target**

| | Check | Result |
| PASS | Assistant: commands and questions | 5 of 5 handled correctly; median 11.2 s ...
| SLOW | Language model speed, tuned for this device | Best setting: 4 threads at 3.1 tokens/second ...

## What to do
- **Language model speed** (slow): Settings > AI: set Context size to 2048 ...
```

(The example above is illustrative, not a measurement.)

If something fails, `dist/acceptance/run.log` has the full output of every step.

## Checking the phone's processor type without the phone

All other AI tests run x86-64 code. The phone runs ARM code, and an ARMv9 processor such as the
Dimensity 7350 Pro makes the app load the SVE2 variant of the compute kernels. `scripts/arm64-check.sh`
compiles the same sources with the Android compiler for exactly that instruction set and runs the
production models through them under a user-mode ARM CPU emulator, comparing with the laptop's
results. It proves the ARM code computes correctly; it cannot tell you speed or memory. Linux only;
needs the `qemu-user` package. Results of the run done during development are in
[TESTING.md](TESTING.md).
