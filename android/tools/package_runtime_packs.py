#!/usr/bin/env python3
"""Stage/verify Android optional engine packs referenced by runtime_catalog.json.

The base APK ships only the Kotlin core and platform libraries. Optional
engines (libsd.so, libffmpeg.so, libllamomni.so) are built locally by the
tools/build_*.ps1 scripts, verified against the hashes pinned in the catalog,
and uploaded to the runtime-v1 GitHub release. The app downloads only what the
user asks for.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ASSET = ROOT / "android/app/src/main/assets/runtime_catalog.json"
JNI = ROOT / "android/app/src/main/jniLibs/arm64-v8a"


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--stage", help="copy verified packs into this directory")
    args = ap.parse_args()
    if not ASSET.is_file():
        print(f"missing catalog asset: {ASSET}", file=sys.stderr)
        return 1
    cat = json.loads(ASSET.read_text(encoding="utf-8"))
    stage = Path(args.stage).resolve() if args.stage else None
    if stage:
        stage.mkdir(parents=True, exist_ok=True)
    missing = []
    for pkg in cat.get("packages", []):
        for f in pkg.get("files", []):
            src = JNI / f["name"]
            if not src.is_file():
                missing.append(str(src))
                continue
            actual = sha256(src)
            if actual != f["sha256"]:
                print(f"hash mismatch for {f['name']}: catalog pins {f['sha256']}, built {actual}", file=sys.stderr)
                return 1
            if stage:
                shutil.copy2(src, stage / f["name"])
    if missing:
        print("optional engine binaries not built locally (skipped): " + ", ".join(missing))
    if stage:
        print(f"staged runtime packs in {stage}")
    else:
        print("runtime catalog hashes verified")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
