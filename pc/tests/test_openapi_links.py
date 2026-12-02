"""Stateful OpenAPI links consumed by Schemathesis."""
from fastapi.testclient import TestClient

import unified_server as us


def _spec() -> dict:
    return TestClient(us.app).get("/openapi.json").json()


def test_live_session_create_links_to_append_close_and_status():
    links = _spec()["paths"]["/v1/live/sessions"]["post"]["responses"]["200"]["links"]
    assert links["append"]["operationId"] == "append_live_session"
    assert links["close"]["operationId"] == "close_live_session"
    assert links["status"]["operationId"] == "get_live_session"
    for link in links.values():
        assert link["parameters"]["sid"] == "$response.body#/id"


def test_generation_links_to_job_cancel():
    links = _spec()["paths"]["/v1/images/generations"]["post"]["responses"]["200"]["links"]
    assert links["cancel"]["operationId"] == "cancel_job"
    assert links["cancel"]["parameters"]["rid"] == "$response.body#/request_id"


def test_task_create_links_to_update_delete_and_run():
    links = _spec()["paths"]["/v1/tasks"]["post"]["responses"]["200"]["links"]
    assert links["update"]["operationId"] == "update_task"
    assert links["delete"]["operationId"] == "delete_task"
    assert links["run"]["operationId"] == "run_task"
    for link in links.values():
        assert link["parameters"]["task_id"] == "$response.body#/id"
