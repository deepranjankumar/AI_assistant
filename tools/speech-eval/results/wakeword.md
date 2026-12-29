# Wake words ("Hey Deep"): measurements

Laptop (x86-64), 2026-12-29. Wake phrase spoken by the three offline Hindi voices (Piper pratham,
priyamvada, rohan) at speaking rates 0.85, 1.0 and 1.2, alone and followed by a request. "Other
speech" is FLEURS Hindi read speech plus this project's synthetic commands and meeting.
Synthetic voices are clean and consistent: the numbers compare approaches and guard against
regressions; they do not predict a real voice in a real room.

## 1. Keyword spotter (not adopted)

sherpa-onnx `kws-zipformer-gigaspeech-3.3M-2024-01-01` (English, int8), phrase given as
`▁HE Y ▁DE E P` and variants. `eval_wakeword_kws.py`, 108 wake utterances (clean and with hiss),
44.2 minutes of other speech.

| Boost | Threshold | Caught | False triggers |
|---|---|---|---|
| 1.0 | 0.25 | 58 / 108 | 2 |
| 1.5 | 0.25 | 60 / 108 | 3 |
| 1.5 | 0.15 | 64 / 108 | 3 |
| 2.0 | 0.25 | 59 / 108 | 2 |
| 2.0 | 0.15 | 66 / 108 | 4 |
| 3.0 | 0.20 | 56 / 108 | 4 |

With eleven spellings of the phrase and thresholds down to 0.02 (54 clean utterances, 23 minutes
of other speech): at best 37 of 54 caught, with 2 to 40 false triggers. One of the three voices
was caught in 2 of 18 cases at most.

## 2. Whisper tiny on the start of each utterance (adopted)

`ggml-tiny-q8_0.bin`, the first 2.4 s of the utterance, language "en", spelling hint "Hey Deep,",
at most 12 tokens; the transcript is compared with the phrase by sound (`WakeGate`).

What the model wrote for the phrase, among others: `Hey Deep`, `He Deep`, `Hit Deep`, `hed deep`,
`Head deep. Head deep.`, `hédip`, `Hair deep`, `Hey Jeep.`, `HD`, `Pedit`.

What the main speech model (Whisper small, Hindi-tuned) wrote for "हे दीप, पापा को कॉल करो":
`हे दीप पापा को कॉल करो`, `खेत दीप पापा को कॉल करो`, `दीप पापा को कॉल करो`, `के दीप पापा को कॉल करो`,
`हेदी पापा को कौन करो`, `पापा को कौन करो` (wake words dropped), and for the phrase alone: `दी`, `हेदी`,
`डी`, `थे`, `यदि`. This is why the wake words are removed loosely after the first check has
passed (`WakePhrase.stripAfterWake`) and why a second, text-based decision exists (`WakeDecision`).

The whole chain through the app's own code (real-model test
`wakeWordsAreCaughtAndOtherSpeechIsIgnored`): 54 wake utterances from `make_wake_audio.py`, and
12.3 minutes of other speech in 73 recordings.

| Measure | Result |
|---|---|
| Wake words noticed by the listener and first check | 54 / 54 |
| Right action after the main speech model and the command rules | 49 / 54 |
| Other speech: utterance starts checked | 115 |
| ... that passed the first check | 1 |
| ... that passed both checks (a false wake-up) | 0 |
| Time per first check (2 threads) | 67 ms |

The five that did not end in the right action:

| Utterance | Main model heard | Why |
|---|---|---|
| call papa (pratham, 0.85) | दीप पापा को कार करो | "कॉल" heard as "कार" |
| call papa (pratham, 1.2) | आप को कौर करो | name lost |
| call papa (rohan, 1.2) | दीप पापा को कौन करो | "कॉल" heard as "कौन" |
| call papa (rohan, 0.85) | पापा को कौन करो | same, and wake words dropped |
| what is pending today (rohan, 1.2) | आज मेरे कौन से काम बाकी है | wake words dropped before a request that is not a phone command, so it was ignored by design |
