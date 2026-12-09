#!/usr/bin/env python3
"""Benchmark MiniCPM-V 4.7 35B-A3B through /v1/les/generate.

Run against the phone once the LCO model is installed:

    python android/tests/les_bench.py --base http://127.0.0.1:8101 \
        --slots 8,16,32 --tokens 64

The endpoint runs llama.cpp-omni as a child process. `decode_tps` comes from
llama.cpp's own log line, not from wall-clock guessing; `elapsed` includes
model load, so the first run of a slot size is always slower.
"""
import argparse
import json
import sys
import time
import urllib.request


def request(url, payload=None, timeout=1800):
    data = None if payload is None else json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=data,
        headers={"Content-Type": "application/json"},
        method="GET" if payload is None else "POST",
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:8101")
    ap.add_argument("--model", default="")
    ap.add_argument("--prompt", default="Describe a red cube in one sentence.")
    ap.add_argument("--slots", default="8,16,32")
    ap.add_argument("--tokens", type=int, default=256)
    args = ap.parse_args()

    status = request(args.base + "/v1/les/models")
    engine = status.get("engine", {})
    if not engine.get("available"):
        print("LES engine is not bundled:", engine.get("note", ""))
        return 2
    models = status.get("data", [])
    if not models:
        print("No LCO model installed. Put the GGUF + mmproj in models/<id>/.")
        return 2
    model = args.model or models[0]["id"]
    print("engine :", engine.get("engine"))
    print("model  :", model)
    print("files  :", models[0].get("model_mb"), "MB +",
          models[0].get("mmproj_mb"), "MB mmproj")

    for slots in [int(x) for x in args.slots.split(",") if x.strip()]:
        started = time.time()
        try:
            out = request(args.base + "/v1/les/generate", {
                "model": model,
                "prompt": args.prompt,
                "max_tokens": args.tokens,
                "slots": slots,
                "context": 4096,
            })
        except Exception as exc:  # noqa: BLE001 - CLI tool, report and continue
            print(f"slots={slots:>3}  FAILED: {exc}")
            continue
        answer = (out.get("text") or "").replace("\n", " ")[:100]
        print(
            f"slots={slots:>3}  wall={time.time() - started:6.1f}s  "
            f"engine={out.get('decode_tps')} tok/s  "
            f"tokens={out.get('max_tokens')}  text={answer!r}"
        )
    return 0


if __name__ == "__main__":
    sys.exit(main())
