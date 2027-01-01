# Troubleshooting

## Building

| Problem | Cause and fix |
|---|---|
| `No JDK found` / `JDK 17 or newer is required` | Install a full JDK (17 or newer) and put `javac` on PATH, or set `JAVA_HOME`. |
| `Android SDK not found` | Set `ANDROID_HOME` to the SDK folder, or install Android Studio. |
| `sdkmanager not found` | Android Studio > SDK Manager > SDK Tools > Android SDK Command-line Tools (latest). |
| `Native sources are missing` | `git submodule update --init --depth 1`, or run `scripts/setup-dev`. |
| Gradle cannot download its distribution or dependencies | Check proxy and firewall. On networks where IPv6 is broken, set `JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true`. |
| `sherpa-onnx download has the wrong checksum` | The download was corrupted or altered. Delete `app/libs/*.part` and build again. |
| Native build fails | Check that NDK `29.0.14206865` and CMake `3.31.6` are installed (`scripts/setup-dev`). Delete `app/.cxx` and rebuild. |
| First build is very slow | Expected: llama.cpp and whisper.cpp are compiled for each processor type. Later builds are incremental. |

## Installing

| Problem | Fix |
|---|---|
| `adb: no devices` | Turn on USB debugging, reconnect, accept the prompt on the phone. Try another cable or port. |
| More than one device | Set `ANDROID_SERIAL` to the phone's serial from `adb devices`. |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` / signatures do not match | The installed app was signed with a different key. Make a backup (Settings > Backup), uninstall, install, restore. Keep `release.jks` and `keystore.properties` so this does not recur. |
| App closes immediately on start | Capture `adb logcat -d \| grep -E "AndroidRuntime\|deepranjan"` right after it closes and look for the first exception. An `UnsatisfiedLinkError` means a native library did not load. |

## Models

| Problem | Fix |
|---|---|
| Download button does nothing / "Offline lock is on" | Settings > Privacy > turn Offline lock off, download, turn it back on. |
| Download stays at "Waiting for network" | "Download on Wi-Fi only" is on and the phone is on mobile data. |
| "failed verification (checksum mismatch)" | The file was corrupted or changed. It was discarded. Download again. |
| "Install copied files" finds nothing | Open the app once before running `install-models --push` (the import folder is created on first start), then push again. If the script reported copying to `Download/DeepranjanAI` instead, use **Import from file** and pick each file there. |
| "Not enough free storage" | The recommended set needs about 6 GB plus working space. |
| Language model will not load | Check free RAM; close other apps. Settings > AI > Memory use > Memory saver; Context size > 2048. |
| An imported model does not work | It must be a GGUF chat model (language), a GGUF embedding model, or a whisper.cpp `ggml` file (speech), in a format this llama.cpp/whisper.cpp version supports. |

## Assistant

| Problem | Fix |
|---|---|
| "No language model is installed" | Install one in Settings > AI models. Until then the app is in basic mode. |
| Replies take very long | Settings > AI > Measure speed. Try different thread counts; enable Memory saver; reduce context to 2048; or use the smaller Qwen 3.5 2B. |
| "The phone is too hot" / "The AI was stopped because the phone is too hot" | Heat protection. The message says what was measured and at what temperature the AI works again (3 °C below your limit). Let the phone cool; take it off the charger and out of its case. |
| The AI stops for heat too often | Settings > Heat protection: raise the limit one step (the card shows the current battery temperature; in a hot room or while charging it can sit near 40 °C). Fewer processor threads (Settings > AI) also make less heat. |
| The app closed itself with a "too hot" notification | The AI work did not stop within ten seconds of being told to, so the app ended its own process. Nothing saved is lost; reminders still arrive. Open the app again when the phone has cooled. If it happens repeatedly, report it. |
| The phone gets hot although the limit was not reached | The limit is a battery temperature, and the battery warms more slowly than the processor. Choose a lower limit. |
| A date or time was understood wrongly | Say it more explicitly ("30 December at 5 pm"). Then correct the task in Tasks. Dates are read by fixed rules; please note the exact sentence so the rule can be extended. |
| It says nothing is saved, but it is | Search for it in Memory. If the embedding model was installed after the fact was saved, searching once indexes it. |
| An answer is wrong | Answers are built only from saved records by a small model. Check the record itself; correct or delete wrong memories in Memory. |

## Voice

| Problem | Fix |
|---|---|
| No Hindi speech | Settings > Voice shows which voice is in use. Install the built-in Hindi voice in AI models, or add a Hindi voice under the phone's text-to-speech settings and download it for offline use. |
| Speech is in the wrong voice or robotic | Choose between "Phone's offline Hindi voice" and "Built-in Hindi voice" in Settings > Voice. |
| Microphone does nothing | Allow the microphone (Settings > Reliability). Install a speech recognition model. |
| Hindi is recognised badly | Make sure the **Hindi-tuned** speech model is installed and "I speak" is not set to English. Speak close to the phone; background noise hurts a lot. |
| English is written in Devanagari | Expected with the Hindi-tuned model. For mostly-English speech set "I speak" to English and install large-v3-turbo. |
| It cut me off / kept listening | Recording stops after about 1.6 s of silence; in a noisy room tap the button to stop. |

## Phone actions and "Hey Jeno"

| Problem | Fix |
|---|---|
| "Phone actions are switched off" | Settings > Phone actions > Allow phone actions |
| It asks for permission to read contacts or place calls | Settings > Phone actions: press Allow next to Contacts and Phone |
| It cannot see messages | Settings > Phone actions > Messages > Open, then switch Deepranjan AI on in Android's notification access list. On some phones Android first shows a warning for apps installed outside the Play Store: Settings > Apps > Deepranjan AI > menu > Allow restricted settings |
| "There is no recent message" although one arrived | It sees a message only while its notification is on the phone. If WhatsApp notifications are muted, or you already opened the chat, there is nothing to read |
| "Cannot be answered from here" | The notification no longer has a reply box (for example after you opened WhatsApp). Answer in WhatsApp |
| It calls the wrong person, or asks every time | Settings > Phone actions > What you call people: add what you say and the exact contact name |
| It does not find a contact that exists | Say the name as it is saved. Contacts without a phone number cannot be called; contacts without an email address cannot be mailed |
| The email opened but was not sent | That is by design: you press Send in the mail app. From the lock screen it leaves a notification to tap instead |
| Holding the power button opens another assistant, or the power menu | In the app: Settings > Phone actions > Choose, then pick Deepranjan AI as the digital assistant app. Which button or gesture calls the assistant is a phone setting (look under gestures or the power button in the phone's Settings) |
| Deepranjan AI is not in the list of assistant apps | Update the app (`bash scripts/phone.sh update`); versions before the assistant feature cannot be chosen |
| The sheet opens but says the microphone is not allowed | Press Allow when it asks, or Settings > Reliability > Microphone |
| The sheet opens, I speak, and it takes long | The first request loads the speech model, and anything that is not a phone command loads the language model too. Later requests are faster while the models stay in memory |
| On the lock screen it asks me to unlock | That is the default. Settings > Phone actions > Allow on the lock screen changes it |
| "Hey Jeno" does not react | Check Settings > Phone actions shows "Listening". Say it a little slower and louder, then pause or continue with the request. The line "Last heard" shows what it understood |
| "Hey Jeno" reacts but ignores the request | "Last heard: Ignored (not for me)" means the speech model did not hear a request addressed to it. Say "Hey Jeno", wait for the beep, then speak |
| "Hey Jeno" is off although you switched it on | "Stop listening" on its notification switches the feature off, not only for now. Switch it on again in Settings > Phone actions |
| "Play ..." opens YouTube Music but it stays at 0:00 | Seen on the test phone: the app was opened and asked, but loaded nothing. Open YouTube Music yourself once and finish any sign-in or welcome screen. Also give Deepranjan AI notification access (Settings > Phone actions): the app then tells the player directly to play, which is more reliable than the play key |
| "Play ..." opens the music app but nothing plays | Plain YouTube can only show search results; with YouTube Music installed the song is played there. Any other player that only opens is given the play key after a few seconds. If nothing plays, the app's record (`adb logcat -s DEEP`) says which player was asked |
| "Hey Jeno" stopped after a restart | Android does not let a microphone service start by itself. Open the app once |
| Battery drains faster | The microphone is always open while "Hey Jeno" is on. Switch it off and use the microphone button |

## Briefings and reminders

| Problem | Fix |
|---|---|
| The morning briefing did not come | Settings > Reliability: all lines must be green. Set battery use to **Unrestricted**. On Nothing OS also check Settings > Apps > Deepranjan AI > Battery. |
| It came, but late | Exact alarms are not permitted, or the phone was in deep sleep under battery restrictions. |
| It came as a notification but was not spoken | "Speak the morning briefing" is off; no offline Hindi voice; or the briefing was a catch-up after a restart (Android does not allow starting speech from the background then). |
| Nothing after a restart until the phone is unlocked | Expected: the encrypted database is only available after the first unlock. |
| Nothing at all since I "Force stopped" the app | Android cancels all alarms and background work of a force-stopped app until you open it again. |
| Reminder at the wrong time after travelling | Times are local. Alarms are re-armed when the time zone changes; open the app once if in doubt. |

## Meetings

| Problem | Fix |
|---|---|
| Recording stops by itself | Storage almost full, or another app took the microphone (a phone call). What was recorded is kept and processed. |
| Report never arrives | Open the meeting to see its status. Processing needs the speech model and the language model; it pauses when the phone is hot and continues later. Keep the phone charging for long meetings. |
| "No speech was recognised" | The recording was silent or too quiet. Put the phone on the table between the speakers. |
| Transcript is poor | Distance, noise and overlapping speech are the usual causes. Use the report as a draft. |
| Speaker labels are wrong | They are a best effort and often wrong for similar voices. Turn them off in Settings > AI. |
| Report has wrong names or numbers | They were misheard in the transcript. Check the transcript below the report. |

## Data

| Problem | Fix |
|---|---|
| "Wrong password, or the backup file is damaged" | The password must be exactly the one used when the backup was made. Nothing was changed. |
| After reinstalling, everything is gone | Uninstalling destroys the encryption key. Restore from a backup made beforehand. |
| I want to move to a new phone | Settings > Backup > Create backup; copy the file; on the new phone install the app and Restore. Models are installed separately. Meeting audio is not in the backup. |

## Getting diagnostic information

```bash
adb logcat -d | grep -E "deepranjan|DeepranjanNative|AndroidRuntime" > log.txt
adb shell dumpsys alarm | grep -A3 com.deepranjan.ai          # which alarms are armed
adb shell dumpsys deviceidle whitelist | grep deepranjan      # battery optimisation exemption
adb shell dumpsys meminfo com.deepranjan.ai                   # memory in use
```

The log contains no personal content from the app itself, but read it before sharing.
