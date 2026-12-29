#!/usr/bin/env python3
"""Create test utterances that begin with the wake words "Hey Deep", using the offline Hindi voices.

Three voices, three speaking rates, several requests after the phrase, and the phrase alone.
manifest.json records what each file says and which action it should lead to. The real-model
test (engine/src/test, wakeWordsAreCaughtAndOtherSpeechIsIgnored) runs these through the app's own
listener code, and FLEURS read speech through it as "other speech".

Synthetic voices are clean and consistent: this shows the mechanism works and gives comparable
numbers; it does not measure a real voice in a real room.

With --other, the first N recordings of a folder of ordinary speech are copied next to them as
16-bit WAV (out/other/), to count false alarms.

Usage: make_wake_audio.py --tts-dir <dir with vits-piper-hi_IN-*> --out <dir> [--other <dir of wavs> --other-count 60]
"""
import argparse, glob, json, os
import numpy as np
import sherpa_onnx
import soundfile as sf

UTTERANCES = [
    ("call_papa", "हे दीप, पापा को कॉल करो।", "call"),
    ("call_papa_d", "हे डीप, पापा को कॉल करो।", "call"),
    ("query", "हे दीप, आज मेरे कौन से काम बाकी हैं?", "other"),
    ("reply", "हे दीप, इसको रिप्लाई करो।", "reply"),
    ("read", "हे दीप, आखिरी मैसेज पढ़ो।", "read"),
    ("alone", "हे दीप", "wake_only"),
]


def voice(tts_dir, name):
    d = os.path.join(tts_dir, f"vits-piper-hi_IN-{name}-medium")
    cfg = sherpa_onnx.OfflineTtsConfig(model=sherpa_onnx.OfflineTtsModelConfig(
        vits=sherpa_onnx.OfflineTtsVitsModelConfig(model=glob.glob(f"{d}/*.onnx")[0], tokens=f"{d}/tokens.txt", data_dir=f"{d}/espeak-ng-data"), num_threads=2))
    return sherpa_onnx.OfflineTts(cfg)


def to16k(x, sr):
    if sr == 16000: return x.astype(np.float32)
    n = int(len(x) * 16000 / sr)
    return np.interp(np.linspace(0, len(x) - 1, n), np.arange(len(x)), x).astype(np.float32)


def main():
    ap = argparse.ArgumentParser(); ap.add_argument("--tts-dir", required=True); ap.add_argument("--out", required=True)
    ap.add_argument("--other"); ap.add_argument("--other-count", type=int, default=60)
    a = ap.parse_args(); os.makedirs(a.out, exist_ok=True)
    if a.other:
        od = os.path.join(a.out, "other"); os.makedirs(od, exist_ok=True)
        for i, f in enumerate(sorted(glob.glob(os.path.join(a.other, "**", "*.wav"), recursive=True))[:a.other_count]):
            x, sr = sf.read(f, dtype="float32", always_2d=False)
            if x.ndim > 1: x = x.mean(axis=1)
            sf.write(os.path.join(od, f"other_{i:03d}.wav"), to16k(x, sr), 16000, subtype="PCM_16")
    rng = np.random.default_rng(7)
    manifest = []
    for v in ("pratham", "priyamvada", "rohan"):
        tts = voice(a.tts_dir, v)
        for key, text, action in UTTERANCES:
            for speed in (0.85, 1.0, 1.2):
                g = tts.generate(text, sid=0, speed=speed)
                x = to16k(np.array(g.samples, dtype=np.float32), g.sample_rate)
                # A second of room tone before and two after, so the listener sees a start and an end as it would live.
                y = np.concatenate([np.zeros(16000, np.float32), x, np.zeros(32000, np.float32)]) + rng.normal(0, 0.0008, len(x) + 48000).astype(np.float32)
                name = f"wake_{key}_{v}_{int(speed * 100)}.wav"
                sf.write(os.path.join(a.out, name), y, 16000, subtype="PCM_16")
                manifest.append({"file": name, "voice": v, "text": text, "action": action, "speed": speed})
    json.dump(manifest, open(os.path.join(a.out, "manifest.json"), "w"), ensure_ascii=False, indent=1)
    print(f"{len(manifest)} files in {a.out}")


if __name__ == "__main__":
    main()
