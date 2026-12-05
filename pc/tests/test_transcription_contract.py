from pathlib import Path

from unified.media_routes import (
    _delete_source_if_allowed,
    _resolve_output_format,
)


def test_resolve_output_format_prefers_response_format_for_openai_clients():
    assert _resolve_output_format("srt", "txt") == "srt"


def test_both_outputs_before_delete(tmp_path):
    outputs = [{"path": "a.txt", "size": 10}, {"path": "a.srt", "size": 20}]
    assert _delete_source_if_allowed(tmp_path / "a.mp3", True, outputs, "done") is True


def test_single_file_upload_never_deletes(tmp_path):
    assert _delete_source_if_allowed(None, True, [{"path": "a.txt", "size": 1}], "done") is False


def test_no_delete_on_failure_or_cancel(tmp_path):
    src = tmp_path / "a.mp3"
    src.write_bytes(b"x")
    assert _delete_source_if_allowed(src, True, [{"path": "a.txt", "size": 1}], "error") is False
    assert src.exists()
