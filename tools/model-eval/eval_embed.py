#!/usr/bin/env python3
"""Measure the embedding model on the kind of retrieval the assistant does: personal facts saved
in English, asked about in Hindi, English or Hinglish. Reports top-1 accuracy and where the
similarity of right, wrong and unrelated matches falls, which is how the retrieval threshold in
HybridRetriever was chosen.

Usage: eval_embed.py --server <llama-server> --model <embedding.gguf> [--out results/]
Only the Python standard library is used.
"""
import argparse
import json
import math
import os
import subprocess
import time
import urllib.request

FACTS = [
    "Verma Traders gets 45 days credit",
    "I like my morning tea without sugar",
    "Gupta Enterprises has to pay a security deposit of two lakh rupees",
    "My daughter's school fee is due on the 10th of every month",
    "Warehouse rent in Patna is paid quarterly",
    "The long-term goal is to reach 50 distributors",
    "Sharma ji prefers meetings after 4 pm",
    "The GST return must be filed by the 20th of each month",
    "My blood pressure medicine is taken at 9 pm",
    "The delivery van insurance expires in March",
    "Rakesh handles logistics and the rate card",
    "Amit follows up on distributor deposits",
    "I go for a walk every morning at 6",
    "The Ranchi distributor asked for a 3 percent extra margin",
    "My wife's birthday is on 14 February",
    "The bank relationship manager is Mr. Sinha at SBI main branch",
    "Dispatch from the warehouse happens on Monday and Thursday",
    "I decided not to give credit to new distributors for the first three months",
    "The accountant comes every Saturday morning",
    "My car service is due after 10,000 km",
    "I want to learn basic accounting this year",
    "Diwali stock must be ordered by the end of September",
    "The landlord of the shop is Mr. Khan",
    "I am allergic to peanuts",
]
# (query, index of the fact that answers it)
QUERIES = [
    ("Verma Traders ko kitna credit milta hai?", 0), ("मुझे चाय कैसी पसंद है?", 1),
    ("गुप्ता एंटरप्राइजेज का डिपॉज़िट कितना है?", 2), ("बेटी की स्कूल फीस कब देनी है?", 3),
    ("Patna warehouse ka rent kab dete hain?", 4), ("What is my long term business target?", 5),
    ("Sharma ji se meeting kis time rakhni chahiye?", 6), ("GST return ki last date kya hai?", 7),
    ("दवाई कितने बजे लेनी है?", 8), ("van ka insurance kab khatam ho raha hai?", 9),
    ("logistics kaun dekhta hai?", 10), ("deposit ka follow up kaun karta hai?", 11),
    ("मैं सुबह walk पर कब जाता हूँ?", 12), ("Ranchi wale distributor ne kya maanga tha?", 13),
    ("पत्नी का जन्मदिन कब है?", 14), ("Who is my contact at the bank?", 15),
    ("warehouse se dispatch kis din hota hai?", 16), ("naye distributor ko credit dene ka kya decision tha?", 17),
    ("accountant kab aata hai?", 18), ("gaadi ki service kab karani hai?", 19),
    ("What do I want to learn this year?", 20), ("दिवाली का stock कब तक order करना है?", 21),
    ("dukaan ka malik kaun hai?", 22), ("मुझे किस चीज़ से allergy है?", 23),
]
UNRELATED = [
    "What is the capital of France?", "भारत का प्रधानमंत्री कौन है?", "cricket world cup kab hai?",
    "How do I bake a chocolate cake?", "मौसम कैसा रहेगा कल?", "Explain quantum computing",
    "Tell me a joke", "petrol ka rate kya hai aaj?", "Who won the election?", "ताजमहल किसने बनवाया?",
    "What is the distance to the moon?", "best phone under 20000",
]

FORMATS = {
    "task-prefix": (lambda q: f"task: search result | query: {q}", lambda d: f"title: none | text: {d}"),
    "plain": (lambda q: q, lambda d: d),
}


def embed(port, texts):
    req = urllib.request.Request(f"http://127.0.0.1:{port}/v1/embeddings", data=json.dumps({"input": texts}).encode(),
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=300) as r:
        out = [d["embedding"] for d in json.loads(r.read())["data"]]
    return [[x / math.sqrt(sum(y * y for y in v)) for x in v] for v in out]


def dot(a, b):
    return sum(x * y for x, y in zip(a, b))


def pct(xs, p):
    xs = sorted(xs)
    return xs[min(len(xs) - 1, int(p * len(xs)))]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True)
    ap.add_argument("--model", required=True)
    ap.add_argument("--out", default="")
    ap.add_argument("--port", type=int, default=18432)
    a = ap.parse_args()
    proc = subprocess.Popen([a.server, "-m", a.model, "--port", str(a.port), "--host", "127.0.0.1", "--embedding", "-t", "4",
                             "--offline", "--no-webui", "-c", "512"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        for _ in range(120):
            try:
                with urllib.request.urlopen(f"http://127.0.0.1:{a.port}/health", timeout=2) as r:
                    if r.status == 200:
                        break
            except Exception:
                time.sleep(1)
        report = {"model": os.path.basename(a.model), "facts": len(FACTS), "queries": len(QUERIES), "unrelated": len(UNRELATED), "formats": {}}
        for name, (fq, fd) in FORMATS.items():
            t0 = time.time()
            docs = embed(a.port, [fd(d) for d in FACTS])
            per_doc_ms = (time.time() - t0) * 1000 / len(FACTS)
            qs = embed(a.port, [fq(q) for q, _ in QUERIES])
            neg = embed(a.port, [fq(q) for q in UNRELATED])
            right, best_wrong, top1 = [], [], 0
            for (q, gold), v in zip(QUERIES, qs):
                sims = [dot(v, d) for d in docs]
                top1 += max(range(len(sims)), key=sims.__getitem__) == gold
                right.append(sims[gold]); best_wrong.append(max(s for i, s in enumerate(sims) if i != gold))
            unrelated_top = [max(dot(v, d) for d in docs) for v in neg]
            report["formats"][name] = {
                "top1": f"{top1}/{len(QUERIES)}", "ms_per_text": round(per_doc_ms, 1),
                "right_min": round(min(right), 3), "right_p10": round(pct(right, 0.1), 3), "right_median": round(pct(right, 0.5), 3),
                "wrong_max": round(max(best_wrong), 3), "wrong_p90": round(pct(best_wrong, 0.9), 3),
                "unrelated_max": round(max(unrelated_top), 3), "unrelated_median": round(pct(unrelated_top, 0.5), 3),
            }
        print(json.dumps(report, indent=1))
        if a.out:
            os.makedirs(a.out, exist_ok=True)
            with open(os.path.join(a.out, "embed_eval.json"), "w") as f:
                json.dump(report, f, indent=1)
    finally:
        proc.terminate()


if __name__ == "__main__":
    main()
