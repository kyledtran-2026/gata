"""Checks a vLLM reranker: are its scores meaningful, and how long does a search's worth take?

    python3 rerank-check.py http://localhost:8791/v1

Standard library only. Run it on the GPU machine, then on the machine GATA runs on, which adds the network.
Passages are random, different in every request, so the server's prefix cache cannot make it look faster.
"""
import json
import random
import statistics
import sys
import time
import urllib.request

BASE = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8791/v1").rstrip("/")
MODEL = sys.argv[2] if len(sys.argv) > 2 else "Qwen/Qwen3-Reranker-0.6B"
RUNS = 20
WORDS_PER_PASSAGE = 350  # about 500 tokens
WORDS = ("engine oil coolant filter brake chamber axle torque valve pressure transmission hose clamp bearing "
         "remove install tighten check level warning switch relay fuse steering column the and with until before "
         "after each when vehicle parked surface inspect replace drain fill plug seal gasket mounting bolt").split()
QUERY = "How much coolant does a PACCAR PX-9 engine hold?"
RIGHT = "Cooling system. Coolant capacity of the PACCAR PX-9 engine, engine only: 16.5 quarts (15.6 liters)."
WRONG = "The upper bunk ladder must not carry more than its rated load. Fold the ladder before driving."


def rerank(passages):
    body = json.dumps({"model": MODEL, "query": QUERY, "documents": passages}).encode()
    request = urllib.request.Request(BASE + "/rerank", body, {"Content-Type": "application/json"})
    start = time.perf_counter()
    with urllib.request.urlopen(request, timeout=120) as response:
        answer = json.load(response)
    ms = (time.perf_counter() - start) * 1000
    scores = {r["index"]: r["relevance_score"] for r in answer["results"]}
    return [scores[i] for i in range(len(passages))], ms, (answer.get("usage") or {}).get("total_tokens")


def passage():
    return " ".join(random.choices(WORDS, k=WORDS_PER_PASSAGE))


right, wrong = rerank([RIGHT, WRONG])[0]
clear = right > 0.5 > wrong and right - wrong > 0.3
print(f"right passage {right:.3f}, wrong passage {wrong:.3f}: "
      + ("clearly apart" if clear else "NOT clearly apart, check the overrides and the template"))

for count in (20, 30, 50):
    rerank([passage() for _ in range(count)])  # warm-up
    runs = [rerank([passage() for _ in range(count)]) for _ in range(RUNS)]
    times = sorted(r[1] for r in runs)
    p95 = times[max(0, -(-95 * RUNS // 100) - 1)]
    tokens = runs[0][2]
    print(f"{count} passages: median {statistics.median(times):.0f} ms, p95 {p95:.0f} ms"
          + (f", {tokens} tokens per request" if tokens else ""))
