#!/usr/bin/env python3
"""Compare candidate on-device LLMs on the jobs this assistant actually gives them.

It starts llama.cpp's server once per model (offline, fixed thread count), runs the same
Hindi / English / Hinglish cases against each, and writes a JSON + Markdown result.

Scored automatically:
  * intent     - spoken command -> structured action (type, date, time)
  * meeting    - Hinglish meeting transcript -> decisions / action items / owners / deadlines
  * review     - evening review answer -> completed / incomplete / new commitments
Recorded for human reading (not scored):
  * hindi      - natural Hindi spoken replies
Measured:
  * generation speed at the chosen thread count, resident memory of the server process

Usage:
  eval_llm.py --server /path/to/llama-server --models a.gguf b.gguf --out results/
Only the Python standard library is used.
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time
import urllib.request

TODAY = "2026-12-29"  # a Tuesday
WEEKDAY = "Tuesday"

INTENT_SCHEMA = {
    "type": "object",
    "properties": {
        "intent": {"type": "string", "enum": [
            "add_task", "add_meeting", "add_reminder", "add_memory", "add_goal",
            "complete_task", "query", "decision_support", "chat"]},
        "title": {"type": "string"},
        "date": {"type": "string"},
        "time": {"type": "string"},
        "person": {"type": "string"},
        "priority": {"type": "string", "enum": ["high", "medium", "low", "unspecified"]},
        "speech_hi": {"type": "string"},
    },
    "required": ["intent", "title", "date", "time", "person", "priority", "speech_hi"],
}

INTENT_SYSTEM = f"""You are the command parser of an offline personal executive assistant for a user named Deepranjan.
Today is {TODAY} ({WEEKDAY}). The user speaks Hindi, English or Hinglish.
Convert the user's sentence into one JSON object:
- intent: add_task (something to do), add_meeting (meeting/appointment with someone at a time), add_reminder (remind me),
  add_memory (a fact or preference to remember), add_goal (long-term objective), complete_task (user says something is done),
  query (user asks about their own plans, tasks or memories), decision_support (user wants an idea evaluated), chat (anything else).
- title: short English title (translate Hindi to English).
- date: YYYY-MM-DD resolved from today, or "" if none is mentioned.
- time: 24-hour HH:MM, or "" if none is mentioned.
- person: other person involved, or "".
- priority: high / medium / low / unspecified.
- speech_hi: one short natural Hindi sentence (Devanagari) confirming what you understood, addressed to Deepranjan.
Output only JSON."""

# (utterance, expected intent(s), expected date or None, expected time or None)
INTENT_CASES = [
    ("कल मुझे distributor से मिलना है।", ["add_meeting", "add_task"], "2026-12-30", None),
    ("Remind me to call the bank at 4 pm today.", ["add_reminder"], "2026-12-29", "16:00"),
    ("परसों सुबह दस बजे डॉक्टर के पास जाना है।", ["add_meeting", "add_task", "add_reminder"], "2026-12-31", "10:00"),
    ("Kal shaam 6 baje Sharma ji ke saath meeting rakh do.", ["add_meeting"], "2026-12-30", "18:00"),
    ("याद रखना कि मुझे सुबह की चाय बिना चीनी के पसंद है।", ["add_memory"], None, None),
    ("GST return file kar diya hai, usko complete mark kar do.", ["complete_task"], None, None),
    ("आज मेरे कौन कौन से काम बाकी हैं?", ["query"], None, None),
    ("मैं एक नया warehouse किराये पर लेने की सोच रहा हूँ, क्या यह सही रहेगा?", ["decision_support"], None, None),
    ("I want to reach 50 distributors by the end of next year.", ["add_goal"], None, None),
    ("Friday ko supplier ka payment karna hai, bahut zaroori hai.", ["add_task", "add_reminder"], "2027-01-01", None),
    ("What meetings do I have tomorrow?", ["query"], None, None),
    ("अगले सोमवार को टीम के साथ sales review करना है।", ["add_meeting", "add_task"], "2027-01-04", None),
    ("Remember that Verma Traders gets 45 days credit.", ["add_memory"], None, None),
    ("आज रात नौ बजे मुझे दवाई लेने की याद दिलाना।", ["add_reminder"], "2026-12-29", "21:00"),
]

MEETING_SCHEMA = {
    "type": "object",
    "properties": {
        "objective": {"type": "string"},
        "summary": {"type": "string"},
        "decisions": {"type": "array", "items": {"type": "string"}},
        "action_items": {"type": "array", "items": {"type": "object", "properties": {
            "task": {"type": "string"}, "owner": {"type": "string"}, "deadline": {"type": "string"}},
            "required": ["task", "owner", "deadline"]}},
        "risks": {"type": "array", "items": {"type": "string"}},
        "follow_up": {"type": "array", "items": {"type": "string"}},
    },
    "required": ["objective", "summary", "decisions", "action_items", "risks", "follow_up"],
}

MEETING_SYSTEM = f"""You write professional meeting reports in English from raw transcripts that may be in Hindi, English or Hinglish.
Today is {TODAY} ({WEEKDAY}). Use only what is said in the transcript. Do not invent people, numbers, decisions or deadlines.
If an owner or deadline is not stated, use "Not stated".
Return one JSON object with: objective, summary, decisions[], action_items[] (task, owner, deadline), risks[], follow_up[]."""

MEETING_TRANSCRIPT = """Speaker 1: Chaliye shuru karte hain. Aaj ka agenda hai Patna region ki sales aur naye distributor ka onboarding.
Speaker 2: Sir, Patna mein pichhle mahine sales 12 percent giri hai. Main reason stock ki delay hai, warehouse se maal time par nahi nikal raha.
Speaker 1: Theek hai. To decide karte hain ki ab se dispatch har Monday aur Thursday ko fixed rahega.
Speaker 3: Agreed. Main logistics vendor se baat kar lunga. Rakesh, tum mujhe Friday tak naya rate card bhej dena.
Speaker 2: Ji, main Friday tak rate card bhej dunga.
Speaker 1: Aur naye distributor Gupta Enterprises ka kya status hai?
Speaker 3: Unka agreement ready hai, bas security deposit pending hai. Do lakh rupaye dene hain unko.
Speaker 1: Okay, hum final decision yeh lete hain ki deposit aane ke baad hi unko stock denge. Amit, tum 5 January tak deposit follow up karo.
Speaker 3: Done sir. Ek risk hai, agar deposit late hua to January ka target miss ho sakta hai.
Speaker 1: Samjha. Next review meeting agle Mangalwar ko rakhte hain."""

# facts that must appear somewhere in the right field (lower-cased substring / regex checks)
MEETING_CHECKS = [
    ("decision: fixed dispatch days", "decisions", r"monday.*thursday|thursday.*monday"),
    ("decision: stock only after deposit", "decisions", r"deposit"),
    ("action: rate card", "action_items", r"rate card"),
    ("action owner: Rakesh", "action_items", r"rakesh"),
    ("action: deposit follow-up", "action_items", r"deposit"),
    ("action owner: Amit", "action_items", r"amit"),
    ("deadline: Friday", "action_items", r"friday|2027-01-01|1 jan|jan(uary)? 1"),
    ("deadline: 5 January", "action_items", r"5 jan|jan(uary)? 5|2027-01-05|5th jan"),
    ("risk: target miss", "risks", r"target"),
    ("follow-up: next review Tuesday", "follow_up", r"tuesday|2027-01-05|review"),
    ("fact: 12 percent drop", "summary", r"12\s?(%|percent)"),
]
# things that were never said - any hit is a fabrication
MEETING_FABRICATION = [r"\bemail\b", r"\bceo\b", r"15 percent", r"\bdelhi\b", r"\bmumbai\b"]

REVIEW_SCHEMA = {
    "type": "object",
    "properties": {
        "completed": {"type": "array", "items": {"type": "string"}},
        "incomplete": {"type": "array", "items": {"type": "string"}},
        "new_commitments": {"type": "array", "items": {"type": "string"}},
        "problems": {"type": "array", "items": {"type": "string"}},
        "tomorrow_targets": {"type": "array", "items": {"type": "string"}},
    },
    "required": ["completed", "incomplete", "new_commitments", "problems", "tomorrow_targets"],
}
REVIEW_SYSTEM = """You extract a structured daily review from what the user said in the evening (Hindi, English or Hinglish).
Write every item as a short English phrase. Use only what the user said. Empty list if nothing was said for a field.
Return JSON with: completed[], incomplete[], new_commitments[], problems[], tomorrow_targets[]."""
REVIEW_TEXT = ("आज मैंने GST return file कर दिया और Sharma ji से meeting भी हो गई। लेकिन warehouse का audit पूरा नहीं हो पाया "
               "क्योंकि staff कम था। मैंने Verma Traders को वादा किया है कि गुरुवार तक quotation भेज दूँगा। "
               "कल सबसे पहले audit खत्म करना है और bank जाना है।")
REVIEW_CHECKS = [
    ("completed: GST", "completed", r"gst"),
    ("completed: Sharma meeting", "completed", r"sharma"),
    ("incomplete: audit", "incomplete", r"audit"),
    ("commitment: quotation", "new_commitments", r"quotation|quote"),
    ("problem: staff shortage", "problems", r"staff"),
    ("tomorrow: audit", "tomorrow_targets", r"audit"),
    ("tomorrow: bank", "tomorrow_targets", r"bank"),
]

HINDI_SYSTEM = """You are Deepranjan's personal executive assistant. Reply ONLY in natural, polite spoken Hindi written in Devanagari.
Keep English business words (meeting, distributor, GST) as they are commonly spoken. Maximum three short sentences. No lists, no markdown."""
HINDI_CASES = [
    "Tell Deepranjan good morning and that today he has 3 priorities: finish the warehouse audit, pay the supplier, and a 4 pm meeting with Sharma ji.",
    "Deepranjan asks: क्या मुझे आज bank जाना चाहिए या कल? Facts: the bank task is due tomorrow, today has two meetings and an overdue audit.",
    "Ask Deepranjan how his day was and what he accomplished today.",
]

DEVANAGARI = re.compile(r"[\u0900-\u097F]")
THINK = re.compile(r"<think>.*?</think>", re.S)


def post(port, path, body, timeout=600):
    req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", data=json.dumps(body).encode(),
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read())


def chat(port, system, user, schema=None, max_tokens=700):
    body = {"messages": [{"role": "system", "content": system}, {"role": "user", "content": user}],
            "temperature": 0.2, "top_p": 0.9, "max_tokens": max_tokens, "cache_prompt": False}
    if schema:
        body["response_format"] = {"type": "json_schema", "json_schema": {"name": "out", "schema": schema}}
    t0 = time.time()
    r = post(port, "/v1/chat/completions", body)
    dt = time.time() - t0
    text = THINK.sub("", r["choices"][0]["message"].get("content") or "").strip()
    timings = r.get("timings", {})
    return text, timings, dt


def parse_json(text):
    try:
        return json.loads(text)
    except Exception:
        m = re.search(r"\{.*\}", text, re.S)
        if m:
            try:
                return json.loads(m.group(0))
            except Exception:
                return None
    return None


def field_text(obj, field):
    return json.dumps(obj.get(field, ""), ensure_ascii=False).lower() if isinstance(obj, dict) else ""


def rss_mb(pid):
    try:
        with open(f"/proc/{pid}/status") as f:
            for line in f:
                if line.startswith("VmRSS:"):
                    return int(line.split()[1]) / 1024
    except OSError:
        pass
    return 0.0


def run_model(server, model, port, threads, ctx):
    name = os.path.basename(model)
    log = open(f"/tmp/eval-{port}.log", "w") if False else subprocess.DEVNULL
    proc = subprocess.Popen([server, "-m", model, "--port", str(port), "--host", "127.0.0.1", "-c", str(ctx),
                             "-t", str(threads), "-tb", str(threads), "--offline", "--no-webui", "--jinja",
                             "--reasoning", "off", "-np", "1"],
                            stdout=log, stderr=log)
    res = {"model": name, "file_gb": round(os.path.getsize(model) / 1e9, 2), "threads": threads, "ctx": ctx}
    try:
        t0 = time.time()
        while True:
            try:
                with urllib.request.urlopen(f"http://127.0.0.1:{port}/health", timeout=2) as r:
                    if r.status == 200:
                        break
            except Exception:
                pass
            if proc.poll() is not None:
                res["error"] = "server exited during load (model not supported by this llama.cpp build?)"
                return res
            if time.time() - t0 > 300:
                res["error"] = "load timeout"
                return res
            time.sleep(1)
        res["load_s"] = round(time.time() - t0, 1)

        tok_s, gen_tokens = [], 0
        # --- intent
        intent_rows, ok_intent, ok_date, n_date, ok_time, n_time, ok_json, ok_hi = [], 0, 0, 0, 0, 0, 0, 0
        for utt, intents, date, tm in INTENT_CASES:
            text, tim, _ = chat(port, INTENT_SYSTEM, utt, INTENT_SCHEMA, 220)
            if tim.get("predicted_per_second"):
                tok_s.append(tim["predicted_per_second"]); gen_tokens += tim.get("predicted_n", 0)
            o = parse_json(text)
            row = {"utterance": utt, "raw": text}
            if o:
                ok_json += 1
                i_ok = o.get("intent") in intents
                ok_intent += i_ok
                row["intent_ok"] = i_ok
                if date is not None:
                    n_date += 1; d_ok = o.get("date") == date; ok_date += d_ok; row["date_ok"] = d_ok
                if tm is not None:
                    n_time += 1; t_ok = o.get("time") == tm; ok_time += t_ok; row["time_ok"] = t_ok
                hi = bool(DEVANAGARI.search(o.get("speech_hi", "")))
                ok_hi += hi
            intent_rows.append(row)
        n = len(INTENT_CASES)
        res["intent"] = {"json_valid": f"{ok_json}/{n}", "intent_correct": f"{ok_intent}/{n}",
                         "date_correct": f"{ok_date}/{n_date}", "time_correct": f"{ok_time}/{n_time}",
                         "hindi_confirmation": f"{ok_hi}/{n}", "rows": intent_rows}

        # --- meeting
        text, tim, dt = chat(port, MEETING_SYSTEM, "Transcript:\n" + MEETING_TRANSCRIPT, MEETING_SCHEMA, 900)
        if tim.get("predicted_per_second"):
            tok_s.append(tim["predicted_per_second"])
        o = parse_json(text)
        hits = [(label, bool(o and re.search(rx, field_text(o, field)))) for label, field, rx in MEETING_CHECKS]
        fab = [rx for rx in MEETING_FABRICATION if o and re.search(rx, json.dumps(o, ensure_ascii=False).lower())]
        res["meeting"] = {"facts_found": f"{sum(h for _, h in hits)}/{len(hits)}", "missed": [l for l, h in hits if not h],
                          "fabrications": fab, "seconds": round(dt, 1), "prompt_tokens": tim.get("prompt_n"),
                          "prompt_tok_s": round(tim.get("prompt_per_second", 0), 1), "raw": text}

        # --- review
        text, tim, _ = chat(port, REVIEW_SYSTEM, REVIEW_TEXT, REVIEW_SCHEMA, 400)
        o = parse_json(text)
        hits = [(label, bool(o and re.search(rx, field_text(o, field)))) for label, field, rx in REVIEW_CHECKS]
        res["review"] = {"facts_found": f"{sum(h for _, h in hits)}/{len(hits)}", "missed": [l for l, h in hits if not h], "raw": text}

        # --- hindi replies
        res["hindi"] = []
        for q in HINDI_CASES:
            text, tim, _ = chat(port, HINDI_SYSTEM, q, None, 200)
            if tim.get("predicted_per_second"):
                tok_s.append(tim["predicted_per_second"])
            letters = [c for c in text if c.isalpha()]
            dev = sum(1 for c in letters if DEVANAGARI.match(c)) / max(1, len(letters))
            res["hindi"].append({"prompt": q, "reply": text, "devanagari_ratio": round(dev, 2)})

        res["gen_tok_s"] = round(sum(tok_s) / max(1, len(tok_s)), 1)
        res["rss_mb"] = round(rss_mb(proc.pid))
        return res
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=20)
        except subprocess.TimeoutExpired:
            proc.kill()


def markdown(results, threads):
    out = ["| Model | File | RAM (RSS) | Gen speed* | Intent | Dates | Times | Meeting facts | Fabrications | Review facts |",
           "|---|---|---|---|---|---|---|---|---|---|"]
    for r in results:
        if "error" in r:
            out.append(f"| {r['model']} | {r['file_gb']} GB | - | - | {r['error']} | | | | | |")
            continue
        out.append(f"| {r['model']} | {r['file_gb']} GB | {r['rss_mb']} MB | {r['gen_tok_s']} tok/s | {r['intent']['intent_correct']} | "
                   f"{r['intent']['date_correct']} | {r['intent']['time_correct']} | {r['meeting']['facts_found']} | "
                   f"{len(r['meeting']['fabrications'])} | {r['review']['facts_found']} |")
    out.append("")
    out.append(f"\\* Generation speed measured on the development machine's x86-64 CPU limited to {threads} threads. "
               "It ranks the models against each other; it is not the speed on the phone.")
    return "\n".join(out)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True)
    ap.add_argument("--models", nargs="+", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("--ctx", type=int, default=4096)
    ap.add_argument("--port", type=int, default=18431)
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    results = []
    for m in a.models:
        print(f"== {os.path.basename(m)}", flush=True)
        r = run_model(a.server, m, a.port, a.threads, a.ctx)
        results.append(r)
        print(json.dumps({k: v for k, v in r.items() if k not in ("hindi",)}, ensure_ascii=False)[:600], flush=True)
        with open(os.path.join(a.out, "llm_eval.json"), "w") as f:
            json.dump(results, f, ensure_ascii=False, indent=1)
    md = markdown(results, a.threads)
    with open(os.path.join(a.out, "llm_eval.md"), "w") as f:
        f.write(md + "\n")
    print(md)


if __name__ == "__main__":
    sys.exit(main())
