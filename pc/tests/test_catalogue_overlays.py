import json
from pathlib import Path

from unified import catalogue


def test_overlay_has_liquid_and_cloud_note():
    data = json.loads(Path("data/catalogue/additions.json").read_text(encoding="utf-8"))
    ids = {r["id"] for r in data["records"]}
    assert {"liquid-fusion-vl-2b", "qwen-audio-3-1-cloud"} <= ids
    assert all(r["installable"] is False for r in data["records"])


def test_pc_catalogue_merges_overlay_without_changing_snapshot():
    ids = {r["id"] for r in catalogue.all_models("pc")}
    assert "liquid-fusion-vl-2b" in ids
    assert "qwen-audio-3-1-cloud" in ids
    liquid = next(r for r in catalogue.all_models("pc") if r["id"] == "liquid-fusion-vl-2b")
    assert liquid["catalogue_only"] is True
    assert liquid["installable"] is False
    assert liquid["runtime_state"] == "runtime_pending"
