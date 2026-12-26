"""Copy the prebuilt engines out of a verified release APK into the build.

    python scripts/restore_engines.py Lenswright-0.9.2-android.apk

Five engines (stable-diffusion.cpp, FFmpeg, llama.cpp-omni and two helpers) are
built by hand and are not in git. The published 0.9.2 APK contains them. Each
file must match its SHA-256 in runtime_catalog.json; one mismatch stops the build.
"""
import hashlib
import json
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APK_SHA256 = "0a848a07bf31a30cf3ad9865d9a5f6632c7f6b4393fd74c47e08635e752cf2d7"


def main() -> int:
    apk = Path(sys.argv[1])
    if hashlib.sha256(apk.read_bytes()).hexdigest() != APK_SHA256:
        print("ERROR: this is not the published 0.9.2 APK")
        return 1
    catalogue = json.loads((ROOT / "android/app/src/main/assets/runtime_catalog.json").read_text(encoding="utf-8"))
    target = ROOT / "android/app/src/main/jniLibs/arm64-v8a"
    target.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(apk) as archive:
        for entry in (file for package in catalogue["packages"] for file in package["files"]):
            name = Path(entry["name"]).name
            data = archive.read(f"lib/arm64-v8a/{name}")
            if hashlib.sha256(data).hexdigest() != entry["sha256"]:
                print(f"ERROR: {name} does not match the runtime catalogue")
                return 1
            (target / name).write_bytes(data)
            print(f"{name}: {len(data):,} bytes, SHA-256 matches")
    return 0


if __name__ == "__main__":
    sys.exit(main())
