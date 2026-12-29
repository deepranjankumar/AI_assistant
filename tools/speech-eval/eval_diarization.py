#!/usr/bin/env python3
"""Check the optional speaker-separation models with the same settings the app uses, on the
two-voice synthetic meeting from make_test_audio.py (whose manifest says who spoke when).

Reports how much of the speaking time was attributed to the right speaker. Synthetic voices of
different genders in a silent room are the easy case; real meetings are harder.

Usage: eval_diarization.py --seg <pyannote model.onnx> --emb <speaker embedding .onnx> --audio <dir from make_test_audio.py>
Needs the sherpa-onnx (1.13.x), numpy and soundfile Python packages.
"""
import argparse
import json
import os

import sherpa_onnx
import soundfile as sf


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--seg", required=True)
    ap.add_argument("--emb", required=True)
    ap.add_argument("--audio", required=True)
    a = ap.parse_args()

    cfg = sherpa_onnx.OfflineSpeakerDiarizationConfig(
        segmentation=sherpa_onnx.OfflineSpeakerSegmentationModelConfig(
            pyannote=sherpa_onnx.OfflineSpeakerSegmentationPyannoteModelConfig(model=a.seg), num_threads=2),
        embedding=sherpa_onnx.SpeakerEmbeddingExtractorConfig(model=a.emb, num_threads=2),
        clustering=sherpa_onnx.FastClusteringConfig(num_clusters=-1, threshold=0.5),
        min_duration_on=0.3, min_duration_off=0.5)
    assert cfg.validate(), "invalid configuration"
    sd = sherpa_onnx.OfflineSpeakerDiarization(cfg)
    audio, sr = sf.read(os.path.join(a.audio, "meeting.wav"), dtype="float32")
    assert sr == sd.sample_rate
    turns = sd.process(audio).sort_by_start_time()
    truth = json.load(open(os.path.join(a.audio, "manifest.json"), encoding="utf-8"))["meeting"]

    print("detected turns:")
    for t in turns:
        print(f"  {t.start:6.2f}-{t.end:6.2f}  speaker {t.speaker}")
    found = sorted({t.speaker for t in turns})
    print(f"speakers found: {len(found)} (actual: {len({u['speaker'] for u in truth})})")

    # Best mapping of detected labels to real speakers, then time-weighted agreement in 10 ms steps.
    def label_at(time, segs, key):
        for s in segs:
            if s[0] <= time < s[1]:
                return s[2]
        return None
    det = [(t.start, t.end, t.speaker) for t in turns]
    ref = [(u["start"], u["end"], u["speaker"]) for u in truth]
    best = 0.0
    import itertools
    real = sorted({r[2] for r in ref})
    for perm in itertools.permutations(real + [None] * max(0, len(found) - len(real)), len(found)):
        m = dict(zip(found, perm))
        ok = total = 0
        t = 0.0
        while t < ref[-1][1]:
            r = label_at(t, ref, 2)
            if r is not None:
                total += 1
                d = label_at(t, det, 2)
                ok += d is not None and m.get(d) == r
            t += 0.01
        best = max(best, ok / max(1, total))
    print(f"speaking time attributed to the right speaker: {best * 100:.1f}%")


if __name__ == "__main__":
    main()
