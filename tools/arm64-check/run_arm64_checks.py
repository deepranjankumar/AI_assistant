#!/usr/bin/env python3
"""Run the production models through llama.cpp and whisper.cpp built for the phone's processor
type (Android arm64, with the instruction-set features of the build variant the phone selects),
under a user-mode ARM CPU emulator, and compare with the same runs on this x86-64 machine.

Why: every other AI test in this project executes x86-64 code. The phone executes ARM code, and for
an ARMv9 processor such as the Dimensity 7350 Pro the app loads the "armv9.0" variant of the
compute kernels (NEON + dot-product + int8 matrix multiply + half-float + SVE2). This is the only
check that executes those kernels. It verifies that they compute correctly. It says nothing about
speed, memory or heat on the phone: the emulator is far slower than real hardware.

Usage:
  run_arm64_checks.py --qemu <qemu-aarch64> --arm <dir with llama/bin and whisper/bin (arm64)>
                      --host-llama <dir with x86 llama-completion, llama-embedding>
                      --models <models dir> --out <results dir> [--cpu cortex-a710] [--threads 8]
Only the Python standard library is used.
"""
import argparse
import json
import math
import os
import re
import subprocess
import time

INTENT_SCHEMA = json.dumps({
    "type": "object",
    "properties": {
        "intent": {"type": "string", "enum": ["add_task", "add_meeting", "add_reminder", "add_memory", "add_goal",
                                              "complete_task", "query", "decision_support", "chat"]},
        "title": {"type": "string"}, "date": {"type": "string"}, "time": {"type": "string"},
        "person": {"type": "string"}, "priority": {"type": "string", "enum": ["high", "medium", "low", "unspecified"]},
        "speech_hi": {"type": "string"}},
    "required": ["intent", "title", "date", "time", "person", "priority", "speech_hi"]})

INTENT_SYSTEM = (
    "You are the command parser of an offline personal executive assistant for a user named Deepranjan. "
    "Current date and time: 2026-12-29 (Tuesday), 08:00. The user speaks Hindi, English or Hinglish. "
    "Convert the user's sentence into one JSON object: intent (add_task, add_meeting, add_reminder, add_memory, add_goal, "
    "complete_task, query, decision_support, chat), title (short English), date (YYYY-MM-DD or \"\"), time (HH:MM or \"\"), "
    "person, priority (high, medium, low, unspecified), speech_hi (one short Hindi sentence in Devanagari confirming it). Output only JSON.")

INTENTS = [
    ("Remind me to call the bank at 4 pm today.", {"add_reminder"}),
    ("Kal shaam 6 baje Sharma ji ke saath meeting rakh do.", {"add_meeting"}),
    ("याद रखना कि मुझे सुबह की चाय बिना चीनी के पसंद है।", {"add_memory"}),
    ("आज मेरे कौन कौन से काम बाकी हैं?", {"query"}),
]

EMBED_TEXTS = [
    "title: none | text: Verma Traders gets 45 days credit",
    "title: none | text: I like my morning tea without sugar",
    "task: search result | query: Verma Traders ko kitna credit milta hai?",
    "task: search result | query: मुझे चाय कैसी पसंद है?",
]

SPEECH = [
    ("commands/cmd_meet_distributor_pratham.wav", ["कल", "डिस्ट्रीब्यूटर", "मिलना"]),
    ("commands/cmd_remind_bank_priyamvada.wav", ["चार बजे", "बैंक", "याद"]),
    ("commands/cmd_doctor_pratham.wav", ["परसों", "दस बजे", "डॉक्टर"]),
]

DEVANAGARI = re.compile(r"[\u0900-\u097F]")


def run(cmd, timeout=3600):
    t0 = time.time()
    r = subprocess.run(cmd, capture_output=True, text=True, errors="replace", timeout=timeout)
    return r.stdout, r.stderr, r.returncode, time.time() - t0


def first_json(text):
    start = text.find("{")
    while start >= 0:
        depth, in_str, esc = 0, False, False
        for i in range(start, len(text)):
            c = text[i]
            if in_str:
                if esc: esc = False
                elif c == "\\": esc = True
                elif c == '"': in_str = False
            elif c == '"': in_str = True
            elif c == "{": depth += 1
            elif c == "}":
                depth -= 1
                if depth == 0:
                    try:
                        return json.loads(text[start:i + 1])
                    except Exception:
                        break
        start = text.find("{", start + 1)
    return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--qemu", required=True)
    ap.add_argument("--arm", required=True)
    ap.add_argument("--host-llama", required=True)
    ap.add_argument("--models", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--cpu", default="cortex-a710")
    ap.add_argument("--variant", default="armv9.0_1 (NEON + DOTPROD + I8MM + FP16 + SVE2)")
    ap.add_argument("--threads", type=int, default=8)
    ap.add_argument("--host-whisper", default="", help="x86 whisper-cli, for the voice-activity comparison")
    ap.add_argument("--only", default="", help="run a single group: vad")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    arm = [a.qemu, "-cpu", a.cpu]
    llm = os.path.join(a.models, "llm/gemma-4-E2B-it-Q4_K_M.gguf")
    emb = os.path.join(a.models, "embed/embeddinggemma-2-Q8_0.gguf")
    stt = os.path.join(a.models, "stt/ggml-hindi-small-q5_1.bin")
    vad = os.path.join(a.models, "vad/ggml-silero-v6.2.0.bin")
    audio = os.path.join(a.models, "audio/synthetic")
    T = str(a.threads)
    checks, notes = [], {}
    want = lambda group: not a.only or a.only == group
    previous = {}
    if a.only and os.path.exists(os.path.join(a.out, "arm64_check.json")):
        previous = json.load(open(os.path.join(a.out, "arm64_check.json"), encoding="utf-8"))
        checks = [c for c in previous.get("checks", []) if "Voice-activity" not in c["name"]]
        notes = {k: v for k, v in previous.get("notes", {}).items() if not k.startswith("meeting_lines")}

    def check(name, ok, detail):
        checks.append({"name": name, "passed": bool(ok), "detail": detail})
        print(("PASS " if ok else "FAIL ") + name + " :: " + detail[:220], flush=True)

    if not a.only:
        # ---- processor features the ARM build actually sees
        out, err, rc, _ = run(arm + [os.path.join(a.arm, "llama/bin/llama-completion"), "-m", llm, "-p", "Hi", "-n", "1", "-t", "2",
                                     "--temp", "0", "-no-cnv", "--no-warmup", "-c", "512"])
        info = next((l.split("system_info:")[1].strip() for l in (out + err).splitlines() if "system_info:" in l), "")
        notes["system_info"] = info
        check("ARM kernels in use match the phone's variant", all(k in info for k in ["NEON = 1", "DOTPROD = 1", "MATMUL_INT8 = 1", "SVE = 1"]), info)

        # ---- language model: same greedy continuation on ARM and x86
        prompt = "The three most important things in planning a working day are"
        gen = ["-m", llm, "-p", prompt, "-n", "24", "-t", T, "--temp", "0", "-no-cnv", "--no-warmup", "-c", "1024", "--no-display-prompt", "-s", "1"]
        x_out, _, _, _ = run([os.path.join(a.host_llama, "llama-completion")] + gen)
        a_out, a_err, rc, dt = run(arm + [os.path.join(a.arm, "llama/bin/llama-completion")] + gen)
        xs, as_ = x_out.strip(), a_out.strip()
        same_words = 0
        for w1, w2 in zip(xs.split(), as_.split()):
            if w1 != w2: break
            same_words += 1
        notes["greedy_x86"], notes["greedy_arm"] = xs, as_
        check("Gemma 4 E2B: ARM continuation agrees with x86", rc == 0 and same_words >= 8 and len(as_.split()) >= 10,
              f"{same_words} leading words identical; ARM: \"{as_[:140]}\" ({dt:.0f} s under emulation)")

        # ---- language model: schema-constrained command understanding on ARM
        ok_intents = 0
        hindi = 0
        rows = []
        for text, want in INTENTS:
            o, e, rc, dt = run(arm + [os.path.join(a.arm, "llama/bin/llama-completion"), "-m", llm, "--jinja", "-cnv", "-st", "--reasoning", "off",
                                      "-sys", INTENT_SYSTEM, "-p", text, "-j", INTENT_SCHEMA, "-n", "200", "-t", T, "--temp", "0", "-c", "2048",
                                      "--no-display-prompt", "--simple-io", "--no-warmup"])
            obj = first_json(o)
            got = (obj or {}).get("intent")
            ok_intents += got in want
            hindi += bool(obj and DEVANAGARI.search(obj.get("speech_hi", "")))
            rows.append({"text": text, "intent": got, "speech_hi": (obj or {}).get("speech_hi"), "seconds": round(dt)})
        notes["intents"] = rows
        check("Gemma 4 E2B on ARM: commands understood, valid JSON, Hindi confirmation", ok_intents == len(INTENTS) and hindi == len(INTENTS),
              f"{ok_intents}/{len(INTENTS)} intents, {hindi}/{len(INTENTS)} Hindi confirmations; e.g. {rows[1]['speech_hi']}")

        # ---- embeddings: ARM vectors equal x86 vectors
        def embed(prefix):
            vecs = []
            for t in EMBED_TEXTS:
                o, e, rc, _ = run(prefix + ["-m", emb, "-p", t, "-t", T, "--embd-output-format", "array", "--embd-normalize", "2", "-c", "512"])
                m = re.search(r"\[\s*\[(.*?)\]\s*\]", o, re.S)
                vecs.append([float(x) for x in m.group(1).split(",")] if m else [])
            return vecs
        xv = embed([os.path.join(a.host_llama, "llama-embedding")])
        av = embed(arm + [os.path.join(a.arm, "llama/bin/llama-embedding")])
        def cos(p, q):
            if not p or not q or len(p) != len(q): return 0.0
            return sum(x * y for x, y in zip(p, q)) / (math.sqrt(sum(x * x for x in p)) * math.sqrt(sum(y * y for y in q)) or 1)
        agree = [cos(p, q) for p, q in zip(xv, av)]
        retrieval_ok = bool(av[0]) and cos(av[2], av[0]) > cos(av[2], av[1]) and cos(av[3], av[1]) > cos(av[3], av[0])
        notes["embedding_agreement"] = [round(c, 5) for c in agree]
        check("EmbeddingGemma 2 on ARM: vectors equal x86 and retrieval ranks correctly", min(agree) > 0.995 and retrieval_ok,
              f"cosine between ARM and x86 vectors: {[round(c, 4) for c in agree]}; cross-language retrieval correct: {retrieval_ok}")

        # ---- speech recognition: Hindi commands, and a meeting with voice-activity detection
        heard = []
        good = 0
        for wav, words in SPEECH:
            o, e, rc, dt = run(arm + [os.path.join(a.arm, "whisper/bin/whisper-cli"), "-m", stt, "-f", os.path.join(audio, wav), "-l", "hi", "-t", T,
                                      "-nt", "-np", "-bs", "1", "-bo", "1", "-nf", "-ac", "512"])
            text = " ".join(l.strip() for l in o.splitlines() if l.strip())
            ok = all(w in text for w in words)
            good += ok
            heard.append({"file": wav, "text": text, "ok": ok, "seconds": round(dt)})
        notes["speech"] = heard
        check("Whisper Hindi-tuned on ARM: spoken commands transcribed", good == len(SPEECH), "; ".join(h["text"] for h in heard))

    # Long audio with voice-activity detection: the same command on both processors must agree.
    # (Judged by agreement, not by transcript quality, which depends on the model, not the processor.)
    if a.host_whisper and want("vad"):
        vargs = ["-m", stt, "-f", os.path.join(audio, "meeting.wav"), "-l", "hi", "-t", T, "-np", "-bs", "1", "-bo", "1", "-nf", "--vad", "-vm", vad]
        xo, _, xrc, _ = run([a.host_whisper] + vargs)
        ao, _, arc, dt = run(arm + [os.path.join(a.arm, "whisper/bin/whisper-cli")] + vargs)
        xl = [l.strip() for l in xo.splitlines() if l.startswith("[")]
        al = [l.strip() for l in ao.splitlines() if l.startswith("[")]
        import difflib
        times = lambda ls: [l.split("]")[0] for l in ls]
        sim = difflib.SequenceMatcher(None, " ".join(xl), " ".join(al)).ratio()
        notes["meeting_lines_x86"], notes["meeting_lines_arm"] = xl, al
        check("Voice-activity detection and long-audio decoding: ARM agrees with x86", arc == 0 and len(al) > 0 and times(al) == times(xl) and sim >= 0.9,
              f"{len(al)} segments on ARM, {len(xl)} on x86, identical segment times: {times(al) == times(xl)}, text agreement {sim:.3f} ({dt:.0f} s under emulation)")

    result = {"emulated_cpu": a.cpu, "kernel_variant": a.variant, "threads": a.threads, "checks": checks, "notes": notes,
              "passed": sum(c["passed"] for c in checks), "total": len(checks)}
    with open(os.path.join(a.out, "arm64_check.json"), "w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False, indent=1)
    md = ["| Check (Android arm64 build, emulated " + a.cpu + ") | Result | Detail |", "|---|---|---|"]
    for c in checks:
        md.append(f"| {c['name']} | {'Passed' if c['passed'] else '**FAILED**'} | {c['detail'].replace('|', '/')[:260]} |")
    with open(os.path.join(a.out, "arm64_check.md"), "w", encoding="utf-8") as f:
        f.write("\n".join(md) + "\n")
    print(f"\n{result['passed']} of {result['total']} ARM checks passed")
    return 0 if result["passed"] == result["total"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
