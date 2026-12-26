"""Refuse a release APK that existing installs could not update to.

    python scripts/check_release_apk.py --apk new.apk --previous Lenswright-0.9.2-android.apk

Checks the application id, version, signing certificate, ABI, debug flag and
that every native library of the previous release is still inside.
"""
import argparse
import os
import re
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP_ID = "eu.odysseus.diffusion"
CERTIFICATE = "4adbef813f13fa25ebc335970a182905635aefefbf8ca1160f08a4aa0016f613"


def tool(name: str) -> list[str]:
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or \
        str(Path(os.environ.get("LOCALAPPDATA", "")) / "Android/Sdk")
    folder = Path(sdk) / "build-tools" / "34.0.0"
    if name == "apksigner":
        return ["java", "-jar", str(folder / "lib" / "apksigner.jar")]
    return [str(folder / (name + (".exe" if os.name == "nt" else "")))]


def run(*command: str) -> str:
    return subprocess.run(command, check=True, capture_output=True, encoding="utf-8").stdout


def facts(apk: Path) -> dict:
    badging = run(*tool("aapt2"), "dump", "badging", str(apk))
    name, code, version = re.search(
        r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging).groups()
    signature = run(*tool("apksigner"), "verify", "--print-certs", str(apk))
    with zipfile.ZipFile(apk) as archive:
        libraries = {entry for entry in archive.namelist() if entry.startswith("lib/")}
    return {
        "id": name, "code": int(code), "version": version, "debuggable": "application-debuggable" in badging,
        "certificates": re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", signature), "libraries": libraries,
    }


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk", required=True, type=Path)
    parser.add_argument("--previous", required=True, type=Path)
    args = parser.parse_args()
    new, old = facts(args.apk), facts(args.previous)
    version = (ROOT / "VERSION").read_text(encoding="utf-8").strip()
    problems = []
    if new["id"] != APP_ID:
        problems.append(f"application id is {new['id']}")
    if new["version"] != version:
        problems.append(f"versionName is {new['version']}, VERSION says {version}")
    if new["code"] <= old["code"]:
        problems.append(f"versionCode {new['code']} is not above {old['code']}")
    if new["certificates"] != [CERTIFICATE]:
        problems.append("the APK is not signed with the Lenswright release key")
    if new["debuggable"]:
        problems.append("the APK is debuggable")
    if {path.split("/")[1] for path in new["libraries"]} != {"arm64-v8a"}:
        problems.append("the APK must contain arm64-v8a libraries only")
    missing = sorted(old["libraries"] - new["libraries"])
    if missing:
        problems.append("libraries of the previous release are missing: " + ", ".join(missing))
    for problem in problems:
        print("ERROR:", problem)
    if not problems:
        print(f"OK: {new['version']} ({new['code']}), {args.apk.stat().st_size:,} bytes, "
              f"{len(new['libraries'])} libraries, release certificate")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
