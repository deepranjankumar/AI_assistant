#!/usr/bin/env python3
"""Compare whisper.cpp speech models on Hindi audio: word/character error rate and speed.

Two sets are scored:
  real      - human recordings from the public FLEURS Hindi set (read sentences, varied speakers)
  synthetic - the assistant's own command phrases spoken by the offline Hindi voices

Usage:
  eval_stt.py --cli <whisper-cli> --models a.bin b.bin --fleurs <dir with dev.tsv and dev/>
              --synthetic <dir from make_test_audio.py> --out results/ [--n 40] [--threads 4]
Only the Python standard library is used.
"""
import argparse
import json
import os
import re
import subprocess
import time
import unicodedata
import wave


def norm(s):
    s = unicodedata.normalize("NFC", s)
    s = s.replace("\u093c", "")                    # nukta: ज़ vs ज is not a recognition error
    s = re.sub(r"[\u0964\u0965,.?!;:\"'()\-]", " ", s)
    s = s.replace("ँ", "ं")
    return re.sub(r"\s+", " ", s).strip().lower()


def edit(a, b):
    prev = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        cur = [i]
        for j, y in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (x != y)))
        prev = cur
    return prev[-1]


def duration(path):
    with wave.open(path) as w:
        return w.getnframes() / w.getframerate()


EXTRA = []


def transcribe(cli, model, wav, threads, lang):
    t0 = time.time()
    r = subprocess.run([cli, "-m", model, "-f", wav, "-l", lang, "-t", str(threads), "-nt", "-np"] + EXTRA,
                       capture_output=True, text=True, errors="replace", timeout=1800)
    return " ".join(l.strip() for l in r.stdout.splitlines() if l.strip()), time.time() - t0


def score(cli, model, items, threads):
    we = wn = ce = cn = 0
    audio = spent = 0.0
    rows = []
    for wav, ref, dur in items:
        hyp, dt = transcribe(cli, model, wav, threads, "hi")
        r, h = norm(ref), norm(hyp)
        we += edit(r.split(), h.split()); wn += len(r.split())
        ce += edit(r.replace(" ", ""), h.replace(" ", "")); cn += len(r.replace(" ", ""))
        audio += dur; spent += dt
        rows.append({"ref": ref, "hyp": hyp})
    return {"wer": round(100 * we / max(1, wn), 1), "cer": round(100 * ce / max(1, cn), 1),
            "audio_s": round(audio, 1), "wall_s": round(spent, 1), "rtf": round(spent / max(0.1, audio), 2), "rows": rows}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--cli", required=True)
    ap.add_argument("--models", nargs="+", required=True)
    ap.add_argument("--fleurs")
    ap.add_argument("--synthetic")
    ap.add_argument("--out", required=True)
    ap.add_argument("--n", type=int, default=40)
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("--decode", default="-bs 1 -bo 1 -nf", help="extra whisper-cli flags; the default mirrors the app (greedy, no temperature fallback)")
    ap.add_argument("--name", default="stt_eval")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    EXTRA.extend(a.decode.split())

    real = []
    if a.fleurs:
        seen = set()
        with open(os.path.join(a.fleurs, "dev.tsv"), encoding="utf-8") as f:
            for line in f:
                p = line.rstrip("\n").split("\t")
                wav = os.path.join(a.fleurs, "dev", p[1])
                if p[0] in seen or not os.path.exists(wav):     # one recording per sentence
                    continue
                seen.add(p[0]); real.append((wav, p[2], int(p[5]) / 16000))   # FLEURS files are float WAV; length comes from the index
                if len(real) >= a.n:
                    break
    synth = []
    if a.synthetic:
        with open(os.path.join(a.synthetic, "manifest.json"), encoding="utf-8") as f:
            for c in json.load(f)["commands"]:
                w = os.path.join(a.synthetic, c["file"])
                synth.append((w, c["text"], duration(w)))

    results = []
    for m in a.models:
        r = {"model": os.path.basename(m), "file_mb": round(os.path.getsize(m) / 1e6)}
        if real:
            r["real"] = score(a.cli, m, real, a.threads)
        if synth:
            r["synthetic"] = score(a.cli, m, synth, a.threads)
        results.append(r)
        print(r["model"], {k: {x: v[x] for x in ("wer", "cer", "rtf")} for k, v in r.items() if isinstance(v, dict)}, flush=True)
        with open(os.path.join(a.out, a.name + ".json"), "w", encoding="utf-8") as f:
            json.dump(results, f, ensure_ascii=False, indent=1)

    lines = ["| Model | File | Real Hindi speech WER | CER | Synthetic commands WER | CER | Speed* |", "|---|---|---|---|---|---|---|"]
    for r in results:
        re_, sy = r.get("real", {}), r.get("synthetic", {})
        lines.append(f"| {r['model']} | {r['file_mb']} MB | {re_.get('wer', '-')}% | {re_.get('cer', '-')}% | {sy.get('wer', '-')}% | {sy.get('cer', '-')}% | {re_.get('rtf', '-')}x |")
    lines += ["", f"Decoding flags: `{a.decode}`.", f"\\* Processing time divided by audio length on the development machine with {a.threads} threads (includes model load for each file). "
              "Lower is faster. It ranks the models; it is not the speed on the phone."]
    with open(os.path.join(a.out, a.name + ".md"), "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
