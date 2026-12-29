#!/usr/bin/env python3
"""Measure the "Hey Deep" wake phrase with an open-vocabulary keyword-spotting model (sherpa-onnx
zipformer, GigaSpeech). This approach was measured and NOT adopted; see results/wakeword.md.

Positives are synthesised with the offline Hindi voices (several spellings, speeds, alone and
followed by a command). Negatives are real Hindi read speech (FLEURS), the synthetic commands and
meeting, and an English speech. It reports, per threshold, how many wake phrases were caught and
how many false triggers there were per hour of other speech.

Synthetic voices are clean and consistent. This shows the phrase and thresholds are sensible; it
does not measure a real voice in a real room.

Usage: eval_wakeword_kws.py --kws <model dir> --tts-dir <dir> --neg <dir with wavs> [--neg ...] --out <dir>
"""
import argparse, glob, json, os
import numpy as np
import sherpa_onnx
import soundfile as sf

# Spellings of the phrase in the model's own sub-word pieces (see tokens.txt of the model).
KEYWORDS = ["▁HE Y ▁DE E P", "▁HE Y ▁DI P", "▁HA Y ▁DE E P", "▁HE ▁DE E P"]
POSITIVES = ["हे दीप", "हे डीप", "हेय दीप", "हे दीप, पापा को कॉल करो।", "हे दीप, आज मेरे कौन से काम बाकी हैं?", "हे दीप, इसको रिप्लाई करो।"]


def spotter(kws, score, threshold):
    kw = "\n".join(f"{k} :{score} #{threshold} @HEY_DEEP" for k in KEYWORDS)
    return sherpa_onnx.KeywordSpotter(
        tokens=f"{kws}/tokens.txt",
        encoder=f"{kws}/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
        decoder=f"{kws}/decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
        joiner=f"{kws}/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
        num_threads=1, keywords_file=_tmp(kw), provider="cpu")


def _tmp(text):
    import tempfile
    f = tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False, encoding="utf-8"); f.write(text); f.close(); return f.name


def count(sp, samples, sr):
    s = sp.create_stream()
    s.accept_waveform(sr, samples)
    s.accept_waveform(sr, np.zeros(int(0.6 * sr), dtype=np.float32))
    s.input_finished()
    n = 0
    while sp.is_ready(s):
        sp.decode_stream(s)
        if sp.get_result(s):
            n += 1; sp.reset_stream(s)
    return n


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
    ap = argparse.ArgumentParser()
    ap.add_argument("--kws", required=True); ap.add_argument("--tts-dir", required=True)
    ap.add_argument("--neg", action="append", default=[]); ap.add_argument("--out", required=True)
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    pos = []
    for v in ("pratham", "priyamvada", "rohan"):
        tts = voice(a.tts_dir, v)
        for text in POSITIVES:
            for speed in (0.85, 1.0, 1.2):
                g = tts.generate(text, sid=0, speed=speed)
                x = to16k(np.array(g.samples, dtype=np.float32), g.sample_rate)
                for noise in (0.0, 0.01):          # clean, and with background hiss about 30 dB below speech
                    y = x + np.random.default_rng(1).normal(0, noise, len(x)).astype(np.float32)
                    pos.append((f"{v}|{text}|{speed}|{noise}", np.concatenate([np.zeros(8000, np.float32), y])))
    # One sample for the on-device check.
    sf.write(os.path.join(a.out, "hey_deep_pratham.wav"), pos[0][1], 16000, subtype="PCM_16")
    neg, neg_seconds = [], 0.0
    for d in a.neg:
        for f in sorted(glob.glob(os.path.join(d, "**", "*.wav"), recursive=True)) if os.path.isdir(d) else [d]:
            x, sr = sf.read(f, dtype="float32", always_2d=False)
            if x.ndim > 1: x = x.mean(axis=1)
            x = to16k(x, sr); neg.append((f, x)); neg_seconds += len(x) / 16000
    rows = []
    for score, thr in [(1.0, 0.25), (1.5, 0.25), (1.5, 0.15), (2.0, 0.25), (2.0, 0.15), (3.0, 0.2)]:
        sp = spotter(a.kws, score, thr)
        hit = sum(1 for _, x in pos if count(sp, x, 16000) >= 1)
        missed = [n for n, x in pos if count(sp, x, 16000) == 0]
        false = sum(count(sp, x, 16000) for _, x in neg)
        rows.append({"boost": score, "threshold": thr, "caught": hit, "of": len(pos), "false_triggers": false,
                     "other_speech_minutes": round(neg_seconds / 60, 1), "missed_examples": missed[:6]})
        print(f"boost {score} threshold {thr}: caught {hit}/{len(pos)}; false triggers {false} in {neg_seconds / 60:.1f} min of other speech")
    json.dump(rows, open(os.path.join(a.out, "wakeword_eval.json"), "w"), ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main()
