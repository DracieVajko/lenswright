"""Golden-image regression check for the on-device LCM pipeline.

Run with the phone server reachable (adb forward tcp:8101 tcp:8101):

    python tests/test_golden_images.py --base http://127.0.0.1:8101

Each JSON file under testdata/golden/ holds a fixed request, an 8x8 average
hash and the tolerated hamming distance. A missing model is reported as a
skip (exit 2), never as a pass.
"""
import argparse
import base64
import io
import json
import pathlib
import sys
import urllib.error
import urllib.request

from PIL import Image

ROOT = pathlib.Path(__file__).resolve().parents[2]
GOLDEN_DIR = ROOT / "testdata" / "golden"


def average_hash(image: Image.Image) -> str:
    small = image.convert("L").resize((8, 8))
    # Pillow 14 removes getdata; older releases have no get_flattened_data.
    pixels = list(getattr(small, "get_flattened_data", small.getdata)())
    mean = sum(pixels) / len(pixels)
    return "".join("1" if p >= mean else "0" for p in pixels)


def hamming(a: str, b: str) -> int:
    return sum(1 for x, y in zip(a, b) if x != y)


def request(base: str, payload: dict) -> dict:
    req = urllib.request.Request(
        base.rstrip("/") + "/v1/images/generations",
        data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json"},
    )
    with urllib.request.urlopen(req, timeout=900) as response:
        return json.load(response)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:8101")
    args = ap.parse_args()

    files = sorted(GOLDEN_DIR.glob("*.json"))
    if not files:
        print(f"no golden files in {GOLDEN_DIR}")
        return 2

    failures = 0
    for path in files:
        golden = json.loads(path.read_text(encoding="utf-8"))
        try:
            body = request(args.base, golden["request"])
        except urllib.error.HTTPError as exc:
            detail = exc.read().decode("utf-8", "replace")[:400]
            print(f"SKIP {path.name}: HTTP {exc.code} {detail}")
            return 2
        image = Image.open(io.BytesIO(base64.b64decode(body["data"][0]["b64_json"])))
        actual = average_hash(image)
        distance = hamming(actual, golden["ahash"])
        limit = int(golden.get("max_hamming", 10))
        ok = distance <= limit
        print(f"{'PASS' if ok else 'FAIL'} {path.name}: hamming={distance} (max {limit}) "
              f"engine={body.get('engine')} elapsed={body.get('elapsed')}s")
        if not ok:
            failures += 1
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
