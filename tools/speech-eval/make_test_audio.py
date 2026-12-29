#!/usr/bin/env python3
"""Create speech test fixtures with the same offline Hindi voices the app uses for speaking.

Output (16 kHz mono WAV, the format whisper.cpp expects) and a manifest of what was said:
  commands/*.wav  - single spoken commands in Hindi and Hinglish, two voices
  meeting.wav     - a short two-speaker Hinglish meeting, voices alternating, for speaker segmentation

The audio is synthetic and clean. It proves the pipeline works end to end; it does not measure
accuracy on a real microphone in a real room.

Usage: make_test_audio.py --tts-dir <dir with vits-piper-hi_IN-*> --out <dir>
Needs the sherpa-onnx, numpy and soundfile Python packages.
"""
import argparse
import json
import os

import numpy as np
import sherpa_onnx
import soundfile as sf

COMMANDS = [
    ("cmd_meet_distributor", "कल मुझे डिस्ट्रीब्यूटर से मिलना है।"),
    ("cmd_remind_bank", "आज शाम चार बजे बैंक को कॉल करने की याद दिलाना।"),
    ("cmd_doctor", "परसों सुबह दस बजे डॉक्टर के पास जाना है।"),
    ("cmd_gst_done", "जीएसटी रिटर्न फाइल कर दिया है।"),
    ("cmd_supplier", "शुक्रवार को सप्लायर का पेमेंट करना है, बहुत ज़रूरी है।"),
    ("cmd_query", "आज मेरे कौन कौन से काम बाकी हैं?"),
]

MEETING = [
    (0, "चलिए शुरू करते हैं। आज का एजेंडा है पटना रीजन की सेल्स और नए डिस्ट्रीब्यूटर का ऑनबोर्डिंग।"),
    (1, "सर, पटना में पिछले महीने सेल्स बारह प्रतिशत गिरी है। मुख्य कारण स्टॉक की देरी है।"),
    (0, "ठीक है। तो तय करते हैं कि अब से डिस्पैच हर सोमवार और गुरुवार को होगा।"),
    (1, "जी, मैं शुक्रवार तक नया रेट कार्ड भेज दूँगा।"),
    (0, "और गुप्ता एंटरप्राइजेज का सिक्योरिटी डिपॉज़िट पाँच जनवरी तक फॉलो अप कीजिए।"),
    (1, "ठीक है सर। अगर डिपॉज़िट देर से आया तो जनवरी का टारगेट मिस हो सकता है।"),
]


def load_voice(tts_dir, name):
    d = os.path.join(tts_dir, f"vits-piper-hi_IN-{name}-medium")
    cfg = sherpa_onnx.OfflineTtsConfig(
        model=sherpa_onnx.OfflineTtsModelConfig(
            vits=sherpa_onnx.OfflineTtsVitsModelConfig(
                model=os.path.join(d, f"hi_IN-{name}-medium.onnx"),
                tokens=os.path.join(d, "tokens.txt"),
                data_dir=os.path.join(d, "espeak-ng-data"),
            ),
            num_threads=4,
        )
    )
    return sherpa_onnx.OfflineTts(cfg)


def resample(x, sr, target=16000):
    if sr == target:
        return x.astype(np.float32)
    n = int(round(len(x) * target / sr))
    return np.interp(np.linspace(0, len(x) - 1, n), np.arange(len(x)), x).astype(np.float32)


def say(tts, text):
    a = tts.generate(text, sid=0, speed=1.0)
    return resample(np.asarray(a.samples, dtype=np.float32), a.sample_rate)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tts-dir", required=True)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    os.makedirs(os.path.join(a.out, "commands"), exist_ok=True)
    voices = {n: load_voice(a.tts_dir, n) for n in ("pratham", "priyamvada")}
    manifest = {"commands": [], "meeting": []}
    for name, text in COMMANDS:
        for vname, tts in voices.items():
            wav = np.concatenate([np.zeros(4000, np.float32), say(tts, text), np.zeros(4000, np.float32)])
            path = os.path.join("commands", f"{name}_{vname}.wav")
            sf.write(os.path.join(a.out, path), wav, 16000, subtype="PCM_16")
            manifest["commands"].append({"file": path, "text": text, "voice": vname})
    parts, t = [], 0.0
    order = ["pratham", "priyamvada"]
    for speaker, text in MEETING:
        wav = say(voices[order[speaker]], text)
        gap = np.zeros(int(0.7 * 16000), np.float32)
        manifest["meeting"].append({"speaker": speaker, "start": round(t, 2), "end": round(t + len(wav) / 16000, 2), "text": text})
        parts += [wav, gap]
        t += (len(wav) + len(gap)) / 16000
    sf.write(os.path.join(a.out, "meeting.wav"), np.concatenate(parts), 16000, subtype="PCM_16")
    with open(os.path.join(a.out, "manifest.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=1)
    print(f"wrote {len(manifest['commands'])} commands and a {t:.0f} s meeting to {a.out}")


if __name__ == "__main__":
    main()
