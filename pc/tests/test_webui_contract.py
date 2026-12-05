from pathlib import Path


def test_webui_exposes_new_contract():
    html = Path("pc/webui_unified.html").read_text(encoding="utf-8")
    for token in (
        "trOutput",
        "trDelete",
        "batchFolder",
        "batchRun",
        "batchProgress",
        "webConsole",
        "webConsoleClear",
        "appendConsole(",
        "output_format",
        "delete_source",
        "startBatch(",
        "cancelBatch(",
    ):
        assert token in html, f"missing {token}"
