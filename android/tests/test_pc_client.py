"""Small PC-as-client test suite against the Android Lenswright endpoint.

Unlike verify_device.py this installs and starts nothing: it talks to a server
that is already running, over the LAN or an adb forward.

    python tests/test_pc_client.py --base http://10.10.96.194:8101
    python tests/test_pc_client.py --base http://127.0.0.1:8101 --speech jfk.wav

Prints PASS/FAIL per check and exits non-zero on a failure.
"""
import argparse
import json
import math
import os
import pathlib
import struct
import sys
import urllib.error
import urllib.request
import wave

results = []


def check(name, ok, detail=""):
    results.append((name, bool(ok)))
    print(f"{'PASS' if ok else 'FAIL'} {name}" + (f": {detail}" if detail else ""))
    return ok


def skip(name, detail):
    print(f"SKIP {name}: {detail}")


def get(base, path, timeout=120):
    try:
        with urllib.request.urlopen(base + path, timeout=timeout) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as exc:
        return exc.code, exc.read()
    except Exception as exc:  # noqa: BLE001 - report, never crash the suite
        return 0, str(exc).encode()


def post_json(base, path, payload, timeout=600):
    req = urllib.request.Request(
        base + path, data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as exc:
        return exc.code, exc.read()
    except Exception as exc:  # noqa: BLE001
        return 0, str(exc).encode()


def tone_wav() -> bytes:
    path = pathlib.Path(os.environ.get("TEMP", "/tmp")) / "lenswright_client_tone.wav"
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(16000)
        w.writeframes(b"".join(
            struct.pack("<h", int(12000 * math.sin(2 * math.pi * 440 * i / 16000)))
            for i in range(16000)))
    return path.read_bytes()


def post_multipart(base, path, fields, name, data, mime="application/octet-stream"):
    boundary = "----lenswrightclient"
    parts = []
    for key, value in fields.items():
        parts.append(f"--{boundary}\r\nContent-Disposition: form-data; name=\"{key}\"\r\n\r\n{value}\r\n".encode())
    parts.append(
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{name}\"\r\n"
        f"Content-Type: {mime}\r\n\r\n".encode())
    parts.append(data)
    parts.append(f"\r\n--{boundary}--\r\n".encode())
    req = urllib.request.Request(
        base + path, data=b"".join(parts),
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"})
    try:
        with urllib.request.urlopen(req, timeout=600) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as exc:
        return exc.code, exc.read()
    except Exception as exc:  # noqa: BLE001
        return 0, str(exc).encode()


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:8101")
    ap.add_argument("--speech", default="", help="optional speech wav")
    args = ap.parse_args()
    base = args.base.rstrip("/")
    print(f"PC client -> {base}\n")

    code, body = get(base, "/healthz", timeout=15)
    if not check("healthz", code == 200, str(code)):
        print("\nendpoint unreachable; stopping")
        return 2

    for path, key in (
        ("/v1/models", "data"),
        ("/v1/models/catalog", "models"),
        ("/v1/settings", "engines"),
        ("/v1/outputs", ""),
        ("/v1/jobs", "jobs"),
        ("/v1/compatibility", "summary"),
        ("/v1/audio/voices", "voices"),
        ("/v1/mcp/servers", "servers"),
        ("/v1/device/profile", "soc"),
    ):
        code, body = get(base, path)
        ok = code == 200 and (not key or key in body.decode("utf-8", "replace"))
        check(f"GET {path}", ok, str(code))

    wav = tone_wav()
    code, body = post_multipart(base, "/v1/ffmpeg/run", {"arg": "-version"}, "tone.wav", wav, "audio/wav")
    check("POST /v1/ffmpeg/run -version", code == 200 and b"ffmpeg version" in body, str(code))

    code, body = post_json(
        base, "/v1/audio/speech", {"input": "client test", "language": "en"})
    check("POST /v1/audio/speech", code == 200 and len(body) > 1000, f"{len(body)} B")

    code, body = post_json(
        base, "/v1/mcp/servers", {"name": "ClientCheck", "transport": "http",
                                  "url": "http://127.0.0.1:9"})
    server_id = json.loads(body).get("id", "") if code == 200 else ""
    check("POST /v1/mcp/servers", bool(server_id), str(code))
    if server_id:
        req = urllib.request.Request(f"{base}/v1/mcp/servers/{server_id}", method="DELETE")
        try:
            with urllib.request.urlopen(req, timeout=30) as response:
                removed = json.loads(response.read()).get("removed")
        except Exception:  # noqa: BLE001
            removed = False
        check("DELETE /v1/mcp/servers/{id}", removed is True)

    if args.speech:
        speech = pathlib.Path(args.speech).read_bytes()
        code, body = post_multipart(
            base, "/v1/audio/transcriptions", {"language": "en", "output_format": "txt"},
            pathlib.Path(args.speech).name, speech, "audio/wav")
        text = body.decode("utf-8", "replace")
        check("POST /v1/audio/transcriptions", code == 200 and len(text.strip()) > 10, text[:80])
    else:
        skip("POST /v1/audio/transcriptions", "no --speech file")

    failed = [n for n, ok in results if not ok]
    print(f"\n{len(results) - len(failed)} passed, {len(failed)} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
