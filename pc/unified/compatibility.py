"""Model/device/runtime compatibility evaluation.

The evaluator is deliberately conservative: it never upgrades an unknown
requirement to SAFE and it never claims a backend was validated. A catalogue
entry is metadata; the result explains whether the current host has enough
known resources and an installed runtime, not whether output quality is good.
"""
from __future__ import annotations

import logging
from typing import Any

logger = logging.getLogger(__name__)

SAFE = "SAFE"
SAFE_REDUCED = "SAFE_REDUCED"
TOO_SMALL_OR_INEFFICIENT = "TOO_SMALL_OR_INEFFICIENT"
UNSUPPORTED_BACKEND = "UNSUPPORTED_BACKEND"
UNSUPPORTED_OPERATORS = "UNSUPPORTED_OPERATORS"
UNKNOWN_REQUIREMENTS = "UNKNOWN_REQUIREMENTS"
UNSAFE_MEMORY = "UNSAFE_MEMORY"
INSUFFICIENT_DISK = "INSUFFICIENT_DISK"
TEMPORARILY_BLOCKED = "TEMPORARILY_BLOCKED"
UNSTABLE = "UNSTABLE"

STATUSES = (
    SAFE, SAFE_REDUCED, TOO_SMALL_OR_INEFFICIENT, UNSUPPORTED_BACKEND,
    UNSUPPORTED_OPERATORS, UNKNOWN_REQUIREMENTS, UNSAFE_MEMORY,
    INSUFFICIENT_DISK, TEMPORARILY_BLOCKED, UNSTABLE,
)

_RUNTIME_HINTS = (
    ("diffusers", "torch-diffusers"),
    ("torch", "torch-diffusers"),
    ("onnx", "onnxruntime"),
    ("whisper", "faster-whisper"),
    ("ctranslate", "faster-whisper"),
    ("llama", "llama-cpp"),
    ("mlx", "mlx"),
    ("openvino", "openvino"),
    ("ffmpeg", "ffmpeg"),
    ("sherpa", "sherpa-onnx"),
    ("executorch", "executorch"),
    ("litert", "litert"),
)


def _number(value: Any) -> float | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


def _runtime_hint(model: dict[str, Any]) -> str | None:
    text = str(model.get("runtime") or "").lower()
    for needle, runtime_id in _RUNTIME_HINTS:
        if needle in text:
            return runtime_id
    return None


def _max_free_vram(profile: dict[str, Any]) -> tuple[float | None, float | None]:
    free = []
    total = []
    for gpu in profile.get("gpus") or []:
        if not isinstance(gpu, dict):
            continue
        free_v = _number(gpu.get("free_vram_gb"))
        total_v = _number(gpu.get("dedicated_vram_gb"))
        if free_v is not None:
            free.append(free_v)
        if total_v is not None:
            total.append(total_v)
    return (max(free) if free else None, max(total) if total else None)


def evaluate(
    model: dict[str, Any],
    profile: dict[str, Any],
    runtimes: list[dict[str, Any]] | None = None,
) -> dict[str, Any]:
    """Return a compatibility report for one catalogue/model record."""
    platform = str(model.get("platform") or profile.get("platform") or "pc")
    evidence: list[str] = []
    warnings: list[str] = []
    status = SAFE
    selected_profile = "android-default" if platform == "android" else "desktop-default"

    def worse(candidate: str) -> None:
        nonlocal status
        order = {
            SAFE: 0, SAFE_REDUCED: 1, TOO_SMALL_OR_INEFFICIENT: 2,
            UNKNOWN_REQUIREMENTS: 3, UNSUPPORTED_OPERATORS: 4,
            UNSUPPORTED_BACKEND: 5, INSUFFICIENT_DISK: 6, UNSAFE_MEMORY: 7,
            TEMPORARILY_BLOCKED: 8, UNSTABLE: 9,
        }
        if order[candidate] > order[status]:
            status = candidate

    memory = profile.get("memory") or {}
    available_ram = _number(memory.get("available_gb"))
    total_ram = _number(memory.get("total_gb"))
    ram_min = _number(model.get("ram_min_gb"))
    ram_recommended = _number(model.get("ram_recommended_gb"))
    ram_target = _number(model.get("free_ram_target_gb"))
    required_ram = ram_min if ram_min is not None else ram_target
    if required_ram is None:
        worse(UNKNOWN_REQUIREMENTS)
        warnings.append("peak RAM requirement is unknown")
    elif available_ram is None:
        worse(UNKNOWN_REQUIREMENTS)
        warnings.append("available RAM could not be measured")
    else:
        reserve = 2.0 if available_ram >= 8 else 1.0
        if available_ram < required_ram + reserve:
            worse(UNSAFE_MEMORY)
            evidence.append(
                f"available RAM {available_ram:.1f} GB < required "
                f"{required_ram:.1f} GB + {reserve:.1f} GB reserve")
        else:
            evidence.append(f"RAM headroom: {available_ram:.1f} GB available")
            if ram_recommended is not None and available_ram < ram_recommended:
                worse(SAFE_REDUCED)
                warnings.append("below the recommended RAM; expect a reduced profile")

    required_vram = _number(model.get("vram_min_gb"))
    recommended_vram = _number(model.get("vram_recommended_gb"))
    if required_vram is not None and required_vram > 0:
        free_vram, total_vram = _max_free_vram(profile)
        if free_vram is None:
            worse(UNKNOWN_REQUIREMENTS)
            warnings.append("no GPU VRAM was measured; GPU path is unverified")
        elif free_vram < required_vram:
            worse(UNSAFE_MEMORY)
            evidence.append(
                f"free VRAM {free_vram:.1f} GB < required {required_vram:.1f} GB")
        else:
            evidence.append(f"VRAM headroom: {free_vram:.1f} GB free")
            if recommended_vram is not None and free_vram < recommended_vram:
                worse(SAFE_REDUCED)
                warnings.append("below the recommended VRAM")

    download_gb = _number(model.get("download_gb"))
    free_disk = _number((profile.get("storage") or {}).get("free_gb"))
    if download_gb is not None and free_disk is not None:
        if download_gb + 1.0 > free_disk:
            worse(INSUFFICIENT_DISK)
            evidence.append(
                f"download {download_gb:.1f} GB + 1 GB workspace > "
                f"{free_disk:.1f} GB free")
        else:
            evidence.append(f"disk: {free_disk:.1f} GB free")
    elif download_gb is not None:
        warnings.append("free disk space could not be measured")

    runtime_id = _runtime_hint(model)
    rows = runtimes if runtimes is not None else (profile.get("runtimes") or [])
    if runtime_id:
        match = next((r for r in rows if r.get("runtime_id") == runtime_id), None)
        if match is None:
            worse(UNSUPPORTED_BACKEND)
            evidence.append(f"runtime {runtime_id} is not installed")
        elif not match.get("installed"):
            worse(UNSUPPORTED_BACKEND)
            evidence.append(f"runtime {runtime_id} probe failed")
        else:
            evidence.append(f"runtime {runtime_id} installed")
    else:
        warnings.append("runtime mapping is not available; backend unverified")

    if status == SAFE and warnings:
        status = SAFE_REDUCED
    return {
        "model_id": model.get("model_id") or model.get("id"),
        "name": model.get("name") or model.get("label"),
        "platform": platform,
        "status": status,
        "selected_profile": selected_profile,
        "runtime_id": runtime_id,
        "backend": None,
        "evidence": evidence,
        "warnings": warnings,
        "requirements": {
            "ram_min_gb": ram_min,
            "ram_recommended_gb": ram_recommended,
            "free_ram_target_gb": ram_target,
            "vram_min_gb": required_vram,
            "vram_recommended_gb": recommended_vram,
            "download_gb": download_gb,
        },
        "measured": {
            "available_ram_gb": available_ram,
            "total_ram_gb": total_ram,
            "free_vram_gb": _max_free_vram(profile)[0],
            "free_disk_gb": free_disk,
        },
        "validated": False,
    }
