# From the development computer to the phone, through GitHub and Termux

The app is developed and built on the development computer, kept in GitHub, and reaches the phone
by cloning the repository in Termux. Nothing is built on the phone: the repository carries the
finished, signed app.

```
development computer                 GitHub                    phone (Termux)
build + test  ──  git push  ──►  repository  ──  git clone / pull  ──►  bash scripts/phone.sh
                                 (source + dist/ APKs)                  installs app, models, tests
```

Two files in `dist/` are committed for this purpose:

| File | What it is |
|---|---|
| `dist/DeepranjanAI-release.apk` | The app, arm64, signed with your release key (about 77 MB) |
| `dist/DeepranjanAI-acceptance-tests.apk` | The on-phone checks for that exact build, signed with the same key (about 5 MB) |

The AI models (about 3.7 GB) are too large for a repository. The phone downloads them once,
directly from their publishers, and verifies each against the SHA-256 recorded in
`tools/models.json`. That download is the only step that needs the internet.

## On the development computer, whenever something changes

```bash
scripts/test.sh                  # unit tests
scripts/build-android.sh         # writes both files into dist/
git add -A && git commit -m "..." && git push
```

`release.jks` and `keystore.properties` are deliberately not in the repository. The phone accepts
an update only if it is signed with the same key, so every release has to be built where those two
files are. Keep a backup of them somewhere safe.

## On the phone, the first time

1. Install **Termux** from F-Droid or from the Termux GitHub releases page.
2. In Termux:

   ```bash
   pkg update -y && pkg install -y git
   git clone --depth 1 <your-repository-url> deepranjan-ai
   cd deepranjan-ai
   bash scripts/phone.sh
   ```

   `--depth 1` fetches only the latest version (about 90 MB) instead of every past APK. For a
   private repository, git asks for your GitHub user name and a personal access token in place of
   the password.

3. `phone.sh` then does this, telling you what it is doing:

   | Step | What you see |
   |---|---|
   | Installs the few Termux packages it needs (curl, python, android-tools) | Package messages |
   | Asks for access to the phone's storage | Android's permission prompt: **Allow** |
   | Opens the phone's installer with the app | **Install**. The first time, Android asks to allow Termux to install apps: allow it and go back |
   | Downloads the models into `Download/DeepranjanAI` and verifies each one | Progress per file; an interrupted download continues where it stopped when you run the script again |

4. Open **Deepranjan AI**, finish the welcome screens, then
   **Settings > AI models > Install from a folder**, choose **Download > DeepranjanAI** and confirm.
   The app verifies every file again and copies it into its own private storage. This takes a
   few minutes; keep the app open until each file says "verified and installed".
5. **Settings > AI > Tune for this phone.** It measures the language model at several thread
   counts and keeps the fastest.
6. To use it by voice like the phone's assistant: **Settings > Phone actions**. Switch on "Allow
   phone actions", allow Contacts and Phone, open notification access for WhatsApp messages, and
   press **Choose** to make Deepranjan AI the digital assistant app. After that, the phone's
   assistant gesture (usually press and hold the power button) opens it listening. See the
   [user manual](USER_MANUAL.md).

   Android treats an app installed from a file more cautiously than one from the Play Store: if
   the notification access switch is greyed out with a "restricted setting" message, open
   Settings > Apps > Deepranjan AI, tap the menu (three dots) and choose **Allow restricted
   settings**, then try again. Installing through `phone.sh` after `connect` avoids this.

After step 4 the `Download/DeepranjanAI` folder is only a spare copy. You may delete it to get
about 4 GB back; keep it if you expect to reinstall.

Turn **offline lock** back on if you switched it off (it is on by default, and none of the steps
above need it off: the download is done by Termux, not by the app).

## Updating the app later

```bash
cd deepranjan-ai
bash scripts/phone.sh update
```

This runs `git pull` and installs the new version over the old one. Your data and the installed
models stay.

## Testing everything on the phone

The same acceptance run that a computer can do over USB (see [ACCEPTANCE.md](ACCEPTANCE.md)) can
be started from Termux on the phone itself. Termux reaches the phone through Android's wireless
debugging, so Wi-Fi has to be connected; nothing is sent over it.

```bash
bash scripts/phone.sh connect     # once per session; walks you through pairing the first time
bash scripts/phone.sh test
```

`connect` needs Settings and Termux on screen together (split screen or pop-up view) while you
read the pairing code, because Android hides the code as soon as Settings leaves the screen.
Pairing is needed once. The connection port changes whenever wireless debugging or Wi-Fi is
switched off and on; `bash scripts/phone.sh connect` asks for the current one.

`test` takes 30 to 60 minutes. Keep the phone plugged in, unlocked and on Wi-Fi, and leave it
alone: the app opens and closes by itself, speaks one Hindi sentence and records five seconds of
sound. At the end the report is printed in Termux and saved in the phone's
`Download/DeepranjanAI-report` folder (with a screenshot of every screen). It says **READY**,
**WORKS with some things slower than the target**, or **NOT READY**, and what to change.

When connected, plain `bash scripts/phone.sh` also uses the connection: it installs the app
without the installer prompt and hands the models to the app directly, so step 4 above becomes
**Settings > AI models > Install copied files**.

Two things differ from a run started on a computer:

| | From a computer over USB | From Termux on the phone |
|---|---|---|
| Aeroplane mode during the run | Switched on | Left alone, because the connection needs Wi-Fi. The run still measures the app's own network traffic, which must be zero bytes |
| Recovery after a restart of the phone | With `--with-reboot` | Not possible (the restart would end Termux). Deep idle and process-kill recovery are checked |

## What has been verified, and what has not

No phone was available during development, and Termux cannot be run on the development computer.

| Part | State |
|---|---|
| The acceptance run in "on the phone" mode (no JDK, no SDK, prebuilt APKs, only adb) | Run against an Android 17 emulator with the adb client on the development computer. Results in [TESTING.md](TESTING.md) |
| "Install from a folder" | Unit-tested against a stand-in for Android's storage provider (lists the folder, rejects a damaged file, leaves the folder untouched). Not exercised with Android's real folder picker |
| `scripts/phone.sh` inside Termux | **Not run.** Checked for syntax, and its status and error paths were run in a simulated environment. Package installation, the storage prompt, opening the installer and wireless-debugging pairing have not been executed |
| Termux controlling its own phone for 30 to 60 minutes while the app is in front | **Not run.** Android may stop a background terminal on some phones; see below |

So treat the first run on the phone as the real test of this path, and expect that a detail may
need adjusting.

## If something goes wrong

| What happens | What to do |
|---|---|
| `git clone` asks for a password and rejects it | GitHub does not accept account passwords for git. Create a personal access token (GitHub > Settings > Developer settings) and paste it as the password |
| The installer does not open | Files app > Downloads > DeepranjanAI > tap `DeepranjanAI-release.apk` |
| "App not installed" or a conflict message | A copy signed with a different key is installed. Make a backup in the app (Settings > Backup), uninstall it, run `bash scripts/phone.sh --app-only` |
| A model fails verification | The file is set aside as `<name>.rejected` and not used. Delete it and run the script again |
| "Install from a folder" finds nothing | Pick the `DeepranjanAI` folder itself, not `Download`. File names must be unchanged |
| `connect` fails | Wi-Fi must be connected. Read the port again: the pairing port and the connection port are different numbers, and both change |
| `test` stops part-way with a connection error | Android stopped Termux or the connection. Settings > Apps > Termux > Battery > Unrestricted, then `connect` and `test` again. If it keeps happening, run the check from a computer over USB instead (`scripts/acceptance.sh --prebuilt` needs only adb) |
| The report says SLOW for the language model | Follow the advice printed under "What to do" in the report |
