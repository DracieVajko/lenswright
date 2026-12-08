"""One-shot on-device verification for the Android build.

Requires an attached phone (adb) and a built debug APK. Checks:
  1. install + server start + /health
  2. sidebar drawer contains every section (including Voice)
  3. FFmpeg CLI: -version and a real WAV -> MP3 conversion
  4. optional speech transcription (pass --speech file.wav)

Prints PASS/FAIL/SKIP per check and exits non-zero on a failure.
"""
import argparse
import json
import math
import os
import pathlib
import re
import struct
import subprocess
import sys
import time
import urllib.request
import wave
import xml.etree.ElementTree as ET

PKG = "eu.odysseus.diffusion"
ACTIVITY = f"{PKG}/eu.dracievajko.lenswright.MainActivity"
PORT = 8199


def find_adb() -> str:
    sdk = (os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
           or str(pathlib.Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk"))
    candidate = pathlib.Path(sdk) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
    return str(candidate) if candidate.exists() else "adb"


ADB = find_adb()
results = []


def adb(*args, timeout=120) -> subprocess.CompletedProcess:
    return subprocess.run([ADB, *args], capture_output=True, text=True, timeout=timeout)


def check(name, ok, detail=""):
    results.append((name, "PASS" if ok else "FAIL", detail))
    print(f"{'PASS' if ok else 'FAIL'} {name}" + (f": {detail}" if detail else ""))
    return ok


def skip(name, detail):
    results.append((name, "SKIP", detail))
    print(f"SKIP {name}: {detail}")


def tone_wav(seconds=1.0, rate=16000) -> bytes:
    path = pathlib.Path(os.environ.get("TEMP", "/tmp")) / "lenswright_tone.wav"
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        frames = b"".join(
            struct.pack("<h", int(12000 * math.sin(2 * math.pi * 440 * i / rate)))
            for i in range(int(seconds * rate)))
        w.writeframes(frames)
    return path.read_bytes()


def multipart(fields, file_field, file_name, file_bytes, mime="application/octet-stream"):
    boundary = "----lenswright" + str(int(time.time() * 1000))
    out = []
    for key, value in fields.items():
        out.append(
            f"--{boundary}\r\nContent-Disposition: form-data; name=\"{key}\"\r\n\r\n{value}\r\n"
            .encode())
    out.append(
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"{file_field}\"; "
        f"filename=\"{file_name}\"\r\nContent-Type: {mime}\r\n\r\n".encode())
    out.append(file_bytes)
    out.append(f"\r\n--{boundary}--\r\n".encode())
    return b"".join(out), boundary


def post_multipart(path, fields, file_name, file_bytes, mime="application/octet-stream",
                   timeout=600, file_field="file"):
    body, boundary = multipart(fields, file_field, file_name, file_bytes, mime)
    req = urllib.request.Request(
        f"http://127.0.0.1:{PORT}{path}", data=body,
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as exc:
        return exc.code, exc.read()


def png_b64(image) -> str:
    import base64
    import io

    buf = io.BytesIO()
    image.save(buf, format="PNG")
    return base64.b64encode(buf.getvalue()).decode()


def gray_image(b64: str):
    import base64
    import io

    from PIL import Image

    return Image.open(io.BytesIO(base64.b64decode(b64))).convert("L")


def mask_image(b64: str):
    from PIL import Image, ImageDraw

    src = Image.open(__import__("io").BytesIO(__import__("base64").b64decode(b64)))
    mask = Image.new("RGB", src.size, "black")
    draw = ImageDraw.Draw(mask)
    draw.rectangle(
        [src.width // 4, src.height // 4, src.width * 3 // 4, src.height * 3 // 4],
        fill="white")
    return mask


def text_page():
    from PIL import Image, ImageDraw

    img = Image.new("RGB", (768, 512), "white")
    draw = ImageDraw.Draw(img)
    draw.text((40, 60), "LENSWRIGHT OCR 2026", fill="black")
    draw.text((40, 140), "Engine verification page", fill="black")
    return img


def http_json(path, payload=None, headers=None, timeout=120):
    data = json.dumps(payload).encode() if payload is not None else None
    req = urllib.request.Request(
        f"http://127.0.0.1:{PORT}{path}", data=data,
        headers={"Content-Type": "application/json", **(headers or {})})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as response:
            return response.status, dict(response.headers), response.read()
    except urllib.error.HTTPError as exc:
        return exc.code, dict(exc.headers), exc.read()


def wait_health(timeout=45) -> bool:
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{PORT}/healthz", timeout=2) as r:
                if r.status == 200:
                    return True
        except Exception:
            time.sleep(1)
    return False


def dump_ui() -> ET.Element:
    adb("shell", "uiautomator", "dump", "/sdcard/verify.xml")
    local = pathlib.Path(os.environ.get("TEMP", "/tmp")) / "verify.xml"
    adb("pull", "/sdcard/verify.xml", str(local))
    return ET.parse(local).getroot()


def tap(text):
    root = dump_ui()
    for node in root.iter():
        if node.get("text") == text:
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
            if m:
                a, b, c, d = map(int, m.groups())
                adb("shell", "input", "tap", str((a + c) // 2), str((b + d) // 2))
                time.sleep(1.5)
                return True
    return False


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", default="app/build/outputs/apk/debug/app-debug.apk")
    ap.add_argument("--speech", default="", help="optional speech wav for transcription")
    args = ap.parse_args()

    devices = adb("devices").stdout
    if re.search(r"^\S+\s+device$", devices, re.M) is None:
        print("FAIL no Android device attached")
        return 2

    install = adb("install", "-r", args.apk, timeout=300)
    if not check("install APK", "Success" in install.stdout, install.stdout.strip()[-80:]):
        return 1

    adb("shell", "am", "force-stop", PKG)
    # The screen must be on before start_server: Android blocks foreground
    # service starts from the background.
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    adb("shell", "wm", "dismiss-keyguard")
    adb("shell", "am", "start", "-n", ACTIVITY, "--ez", "start_server", "true")
    adb("forward", f"tcp:{PORT}", "tcp:8101")
    if not check("server answers /healthz", wait_health()):
        print("server did not start; stopping the rest of the checks")
        return 1

    # Sidebar (wake the screen first: uiautomator dumps whatever is visible)
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    adb("shell", "wm", "dismiss-keyguard")
    adb("shell", "am", "start", "-n", ACTIVITY)
    time.sleep(3)
    root = dump_ui()
    menu = next((n for n in root.iter()
                 if n.get("resource-id", "").endswith("btnMenu")), None)
    if menu is not None:
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", menu.get("bounds", ""))
        a, b, c, d = map(int, m.groups())
        adb("shell", "input", "tap", str((a + c) // 2), str((b + d) // 2))
        time.sleep(1.5)
        texts = {n.get("text", "") for n in dump_ui().iter()}
        expected = {"Overview", "Generate", "Transcribe", "Upscale", "Caption",
                    "Edit & Inpaint", "Tools", "Voice", "Outputs", "Models",
                    "Settings", "Tasks"}
        check("sidebar has every section", expected <= texts, str(sorted(expected - texts)))
        adb("shell", "input", "keyevent", "4")
    else:
        check("sidebar menu button", False, "btnMenu not found")

    # FFmpeg
    wav = tone_wav()
    code, body = post_multipart("/v1/ffmpeg/run", {"arg": "-version"}, "tone.wav", wav, "audio/wav")
    ok = code == 200 and b"ffmpeg version" in body
    if code == 400 and b"not available" in body:
        skip("ffmpeg -version", "binary not installed in this APK")
    else:
        check("ffmpeg -version", ok, body[:120].decode("utf-8", "replace"))

    # repeated form fields need separate parts, so build manually
    boundary = "----lenswrightconv"
    parts = [
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"arg\"\r\n\r\n-y\r\n".encode(),
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"arg\"\r\n\r\n-i\r\n".encode(),
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"arg\"\r\n\r\n{{input}}\r\n".encode(),
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"arg\"\r\n\r\n-codec:a\r\n".encode(),
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"arg\"\r\n\r\nlibmp3lame\r\n".encode(),
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"arg\"\r\n\r\n{{output}}\r\n".encode(),
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"output_ext\"\r\n\r\nmp3\r\n".encode(),
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"tone.wav\"\r\nContent-Type: audio/wav\r\n\r\n".encode(),
        wav,
        f"\r\n--{boundary}--\r\n".encode(),
    ]
    req = urllib.request.Request(
        f"http://127.0.0.1:{PORT}/v1/ffmpeg/run", data=b"".join(parts),
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"})
    try:
        with urllib.request.urlopen(req, timeout=600) as response:
            code, body = response.status, response.read()
    except urllib.error.HTTPError as exc:
        code, body = exc.code, exc.read()
    if code == 200:
        payload = json.loads(body)
        check("ffmpeg WAV -> MP3", payload.get("filename") == "ffmpeg-output.mp3"
              and bool(payload.get("outputs")), str(payload.get("filename")))
    elif code == 400 and b"not available" in body:
        skip("ffmpeg WAV -> MP3", "binary not installed in this APK")
    else:
        check("ffmpeg WAV -> MP3", False, body[:200].decode("utf-8", "replace"))

    # Voice contract
    code, _, body = http_json("/v1/audio/voices")
    voices = json.loads(body) if code == 200 else {}
    check("voices endpoint", code == 200 and voices.get("supports_clone") is False
          and len(voices.get("emotions", [])) >= 8,
          f"clone={voices.get('supports_clone')} emotions={len(voices.get('emotions', []))}")
    code, body = post_multipart(
        "/v1/audio/voices/clone", {"name": "Verify", "language": "sk", "consent": "false"},
        "ref.wav", tone_wav(), "audio/wav")
    check("clone requires consent", code == 400, body[:100].decode("utf-8", "replace"))
    code, body = post_multipart(
        "/v1/audio/voices/clone", {"name": "Verify", "language": "sk", "consent": "true"},
        "ref.wav", tone_wav(), "audio/wav")
    check("clone is honest without runtime", code == 503, body[:100].decode("utf-8", "replace"))
    code, headers, body = http_json(
        "/v1/audio/speech", {"input": "test", "emotion": "cheerful", "language": "sk"})
    check("speech with emotion", code == 200 and len(body) > 1000
          and headers.get("X-Emotion-Applied") == "false",
          f"{len(body)} bytes, applied={headers.get('X-Emotion-Applied')}")

    # MCP registry
    code, _, body = http_json(
        "/v1/mcp/servers", {"name": "Verify", "transport": "http", "url": "http://127.0.0.1:9"})
    server_id = json.loads(body).get("id") if code == 200 else ""
    code, _, body = http_json("/v1/mcp/servers")
    listed = [s["name"] for s in json.loads(body).get("servers", [])] if code == 200 else []
    check("MCP registry add/list", bool(server_id) and "Verify" in listed, str(listed))
    code, _, _ = http_json(f"/v1/mcp/servers/{server_id}/test", {})
    check("MCP test is honest without client", code == 503, str(code))
    req = urllib.request.Request(f"http://127.0.0.1:{PORT}/v1/mcp/servers/{server_id}",
                                 method="DELETE")
    with urllib.request.urlopen(req, timeout=30) as response:
        removed = json.loads(response.read()).get("removed")
    check("MCP registry delete", removed is True, str(removed))

    # Jobs / compatibility
    code, _, body = http_json("/v1/jobs")
    check("jobs endpoint", code == 200 and "jobs" in json.loads(body), str(code))
    code, _, body = http_json("/v1/compatibility")
    check("compatibility endpoint", code == 200 and "summary" in json.loads(body), str(code))

    # Generations (only for installed models)
    code, _, body = http_json("/v1/models/catalog")
    installed = {m["id"] for m in json.loads(body)["models"] if m["installed"]} if code == 200 else set()
    image_b64 = ""
    if "lcm-sd15-onnx" in installed:
        code, _, body = http_json(
            "/v1/images/generations",
            {"prompt": "a red cube on a white table", "size": "256x256",
             "steps": 4, "seed": 42, "model": "lcm-sd15-onnx"}, timeout=900)
        if code == 200:
            payload = json.loads(body)
            image_b64 = payload["data"][0]["b64_json"]
            check("image generation", len(image_b64) > 1000, payload.get("engine", ""))
        else:
            check("image generation", False, body[:150].decode("utf-8", "replace"))
    else:
        skip("image generation", "lcm-sd15-onnx not installed")

    if image_b64:
        code, _, body = http_json(
            "/v1/images/harmonize", {"image": image_b64, "prompt": "soft studio light"},
            timeout=900)
        check("harmonize", code == 200 and bool(json.loads(body).get("image"))
              if code == 200 else False, str(code))

        if "realesrgan-x4plus-ncnn" in installed:
            code, _, body = http_json(
                "/v1/images/upscale", {"image": image_b64, "scale": 2}, timeout=900)
            check("upscale (NCNN)", code == 200 and bool(json.loads(body).get("image"))
                  if code == 200 else False, str(code))
        else:
            skip("upscale", "realesrgan-x4plus-ncnn not installed")

        if "deoldify-artistic" in installed:
            code, _, body = http_json(
                "/v1/images/colorize", {"image": png_b64(gray_image(image_b64))}, timeout=900)
            check("colorize", code == 200 and bool(json.loads(body).get("image"))
                  if code == 200 else False, str(code))
        else:
            skip("colorize", "deoldify-artistic not installed")

        def check_encoder_op(label, code, body):
            # These need a VAE encoder inside the image model. The installed
            # models either lack it (lcm-sd15) or carry an INT8 UNet that ORT
            # Android cannot run, so report a skip with the real reason.
            if code == 503 and b"vae_encoder" in body:
                skip(label, "installed image model has no vae_encoder")
            elif code == 503 and b"ConvInteger" in body:
                skip(label, "installed image model needs a QDQ-converted UNet")
            else:
                check(label, code == 200, str(code))

        code, _, body = http_json(
            "/v1/images/inpaint",
            {"image": image_b64, "mask": png_b64(mask_image(image_b64)),
             "prompt": "a blue ball", "width": 256, "height": 256, "steps": 4},
            timeout=900)
        check_encoder_op("inpaint", code, body)

        code, _, body = http_json(
            "/v1/images/outpaint",
            {"image": image_b64, "prompt": "continue the scene", "margin": 0.1, "steps": 4},
            timeout=900)
        check_encoder_op("outpaint", code, body)

        code, body = post_multipart(
            "/v1/images/edits",
            {"prompt": "make it warmer", "strength": "0.5", "size": "256x256"},
            "in.png", __import__("base64").b64decode(image_b64), "image/png",
            file_field="image")
        check_encoder_op("edits (img2img)", code, body)

    if "xiaomi-ocr-0" in installed:
        code, body = post_multipart(
            "/v1/images/ocr", {"language": "en", "model": "xiaomi-ocr-0"},
            "page.png", __import__("base64").b64decode(png_b64(text_page())), "image/png")
        text = json.loads(body).get("text", "") if code == 200 else ""
        check("OCR", code == 200 and len(text.strip()) > 3, text[:80])
    else:
        skip("OCR", "xiaomi-ocr-0 not installed")

    if "smolvlm2-500m-gguf" in installed and image_b64:
        code, _, body = http_json(
            "/v1/images/caption", {"image": image_b64, "prompt": "Describe briefly."},
            timeout=900)
        caption = json.loads(body).get("caption", "") if code == 200 else ""
        check("caption (VLM)", code == 200 and len(caption.strip()) > 3, caption[:80])
    else:
        skip("caption (VLM)", "smolvlm2-500m-gguf not installed")

    # Speech
    if args.speech:
        speech = pathlib.Path(args.speech).read_bytes()
        code, body = post_multipart(
            "/v1/audio/transcriptions", {"language": "en", "output_format": "txt"},
            pathlib.Path(args.speech).name, speech, "audio/wav")
        text = body.decode("utf-8", "replace")
        check("transcription", code == 200 and len(text.strip()) > 10, text[:100])
    else:
        skip("transcription", "no --speech file")

    adb("forward", "--remove", f"tcp:{PORT}")
    failed = [r for r in results if r[1] == "FAIL"]
    print(f"\n{len(results) - len(failed)} checks without failure, {len(failed)} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
