"""Regression checks for the CI workflow's Schemathasis invocation."""
from pathlib import Path

import pytest

yaml = pytest.importorskip("yaml")

REPO_ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = REPO_ROOT / ".github" / "workflows" / "ci.yml"


def _schemathesis_run_text() -> str:
    assert WORKFLOW.is_file(), f"missing workflow: {WORKFLOW}"
    data = yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))
    jobs = data.get("jobs", {})
    pc_job = jobs.get("pc", {})
    for step in pc_job.get("steps", []):
        run = step.get("run") or ""
        if "schemathesis run" in run:
            return run
    raise AssertionError("no Schemathesis step found in pc job")


def _android_build_text() -> str:
    data = yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))
    for step in data.get("jobs", {}).get("android", {}).get("steps", []):
        run = step.get("run") or ""
        if "gradlew" in run:
            return run
    raise AssertionError("no Gradle build step found in android job")


def test_workflow_checks_task_scheduler_before_schemathesis():
    run = _schemathesis_run_text()
    assert "/v1/tasks" in run
    assert "task scheduler is not running" in run
    assert "isinstance(data.get('tasks'), list)" in run


def test_android_build_retries_only_maven_rate_limits():
    run = _android_build_text()
    assert "--stacktrace" in run
    assert "429|Too Many Requests" in run
    assert "sleep" in run



def test_no_unsupported_schemathasis_option():
    run = _schemathesis_run_text()
    assert "--exit-code-on-first-failure" not in run, (
        "Schemathasis 4.x removed --exit-code-on-first-failure"
    )


def test_schemathasis_fail_fast_and_nonzero_exit():
    run = _schemathesis_run_text()
    assert "--max-failures" in run
    assert "exit $SCHEMATHESIS_EXIT" in run
    assert "schemathesis run" in run


def test_schemathasis_checks_meaningful():
    run = _schemathesis_run_text()
    assert "--checks not_a_server_error" in run
    assert "--exclude-checks" not in run


def test_schemathasis_has_network_resilience():
    run = _schemathesis_run_text()
    assert "--request-timeout" in run
    assert "--request-retries" in run


def test_schemathasis_runs_stateful_links():
    run = _schemathesis_run_text()
    assert "--phases coverage,fuzzing,stateful" in run
    assert "/v1/settings/secrets/test/" in run
    assert "/v1/update/" in run