"""Curated catalogue loading and read-only API."""
from fastapi.testclient import TestClient

import unified_server as us
from unified import catalogue


def test_catalogue_has_both_platform_snapshots():
    pc = catalogue.list_models("pc")
    android = catalogue.list_models("android")
    assert len(pc) == 30
    assert len(android) == 19
    assert len({r["model_id"] for r in pc}) == len(pc)
    assert len({r["model_id"] for r in android}) == len(android)


def test_catalogue_is_metadata_not_an_install_claim():
    row = catalogue.get_model("flux2-klein-4b", "pc")
    assert row is not None
    assert row["catalogue_only"] is True
    assert row["installable"] is False
    assert row["installed"] is False
    assert row["local_model_id"] is None
    assert row["license"] == "Apache-2.0"


def test_catalogue_filters_and_search():
    images = catalogue.list_models("pc", category="image_generation")
    assert images
    assert all(row["category"] == "image_generation" for row in images)
    found = catalogue.list_models("pc", q="whisper")
    assert any("whisper" in row["name"].lower() for row in found)
    assert catalogue.list_models("pc", tier="S")


def test_catalogue_api_lists_and_filters():
    client = TestClient(us.app)
    response = client.get("/v1/catalogue/models?platform=pc")
    assert response.status_code == 200
    payload = response.json()
    assert payload["count"] == 30
    assert all(row["platform"] == "pc" for row in payload["data"])

    one = client.get("/v1/catalogue/models/z-image-turbo?platform=pc")
    assert one.status_code == 200
    assert one.json()["model_id"] == "z-image-turbo"

    assert client.get("/v1/catalogue/models/nope").status_code == 404
    assert client.get("/v1/catalogue/models?platform=windows").status_code == 400


def test_catalogue_categories_api():
    client = TestClient(us.app)
    response = client.get("/v1/catalogue/categories?platform=android")
    assert response.status_code == 200
    rows = response.json()["categories"]
    assert rows
    assert all(row["platform"] == "android" for row in rows)
