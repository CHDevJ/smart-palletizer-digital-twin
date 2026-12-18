import json
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from app.main import app

EXAMPLES = Path(__file__).resolve().parents[3] / "examples"
client = TestClient(app)  # not used as context manager: lifespan (PCT loading) does not run

PALLET = {"length": 110.0, "width": 110.0, "max_height": None}


def _boxes(n, w=40.0, l=30.0, h=25.0, **extra):
    return [{"box_id": i + 1, "w": w, "l": l, "h": h, **extra} for i in range(n)]


def _overlaps(a, b):
    def ov(a0, a1, b0, b1):
        return min(a1, b1) - max(a0, b0) > 1e-6

    return (
        ov(a["x"], a["x"] + a["w"], b["x"], b["x"] + b["w"])
        and ov(a["y"], a["y"] + a["l"], b["y"], b["y"] + b["l"])
        and ov(a["z"], a["z"] + a["h"], b["z"], b["z"] + b["h"])
    )


def _assert_valid(plan, pallet, boxes):
    by_id = {b["box_id"]: b for b in boxes}
    ps = plan["placements"]
    assert [p["order"] for p in ps] == list(range(1, len(ps) + 1))
    placed_ids = [p["box_id"] for p in ps]
    assert sorted(placed_ids + plan["unplaced_box_ids"]) == sorted(by_id)
    for p in ps:
        b = by_id[p["box_id"]]
        assert p["x"] >= 0 and p["y"] >= 0 and p["z"] >= 0
        assert p["x"] + p["w"] <= pallet["length"] + 1e-6
        assert p["y"] + p["l"] <= pallet["width"] + 1e-6
        assert p["h"] == b["h"]
        expected = (b["w"], b["l"]) if p["rot"] == 0 else (b["l"], b["w"])
        assert (p["w"], p["l"]) == expected
    for i, a in enumerate(ps):
        for b in ps[i + 1 :]:
            assert not _overlaps(a, b), (a, b)
    m = plan["metrics"]
    assert 0 <= m["fill"] <= 1 and 0 <= m["support_min"] <= 1 and 0 <= m["com_offset"] <= 1
    assert plan["pallet_full"] == bool(plan["unplaced_box_ids"])


def test_health():
    r = client.get("/health")
    assert r.status_code == 200
    assert r.json() == {"status": "UP", "model_loaded": False}  # no lifespan -> heuristic only


def test_example_request_returns_three_modes():
    req = json.loads((EXAMPLES / "algorithm_plan_request.json").read_text(encoding="utf-8"))
    r = client.post("/plan", json=req)
    assert r.status_code == 200, r.text
    body = r.json()
    assert body["load_job_id"] == req["load_job_id"]
    assert [p["mode"] for p in body["plans"]] == ["volume", "balanced", "stable"]
    for plan in body["plans"]:
        _assert_valid(plan, req["pallet"], req["boxes"])
        assert plan["unplaced_box_ids"] == []


def test_modes_default_and_dedupe():
    r = client.post("/plan", json={"load_job_id": 1, "pallet": PALLET, "boxes": _boxes(2)})
    assert [p["mode"] for p in r.json()["plans"]] == ["volume", "balanced", "stable"]
    r = client.post(
        "/plan",
        json={"load_job_id": 1, "pallet": PALLET, "boxes": _boxes(2), "modes": ["stable", "stable"]},
    )
    assert [p["mode"] for p in r.json()["plans"]] == ["stable"]


@pytest.mark.parametrize("mode", ["volume", "balanced", "stable"])
def test_ten_mixed_boxes_valid(mode):
    sizes = [(60, 40, 30), (40, 30, 25), (50, 50, 40), (30, 30, 30), (60, 40, 30),
             (45, 35, 20), (40, 30, 25), (55, 45, 35), (30, 20, 15), (50, 40, 30)]
    boxes = [
        {"box_id": 100 + i, "w": w, "l": l, "h": h, "weight_kg": float(i + 1)}
        for i, (w, l, h) in enumerate(sizes)
    ]
    r = client.post("/plan", json={"load_job_id": 7, "pallet": PALLET, "boxes": boxes, "modes": [mode]})
    assert r.status_code == 200, r.text
    _assert_valid(r.json()["plans"][0], PALLET, boxes)


def test_stable_mode_has_full_support():
    boxes = _boxes(12, w=50.0, l=35.0, h=20.0)
    r = client.post("/plan", json={"load_job_id": 2, "pallet": PALLET, "boxes": boxes, "modes": ["stable"]})
    plan = r.json()["plans"][0]
    _assert_valid(plan, PALLET, boxes)
    assert plan["metrics"]["support_min"] >= 0.95


def test_rotation_used_when_needed():
    pallet = {"length": 40.0, "width": 100.0, "max_height": 50.0}
    boxes = [{"box_id": 1, "w": 90.0, "l": 35.0, "h": 10.0}]
    plan = client.post("/plan", json={"load_job_id": 3, "pallet": pallet, "boxes": boxes}).json()["plans"][0]
    assert plan["placements"][0]["rot"] == 1
    assert (plan["placements"][0]["w"], plan["placements"][0]["l"]) == (35.0, 90.0)


def test_partial_placement_sets_pallet_full():
    pallet = {"length": 110.0, "width": 110.0, "max_height": 30.0}
    boxes = _boxes(1, w=100.0, l=100.0, h=20.0) + [{"box_id": 2, "w": 50.0, "l": 50.0, "h": 20.0}]
    plan = client.post("/plan", json={"load_job_id": 4, "pallet": pallet, "boxes": boxes}).json()["plans"][0]
    assert plan["unplaced_box_ids"] == [2]
    assert plan["pallet_full"] is True


def test_fragile_not_under_heavier_box():
    pallet = {"length": 40.0, "width": 30.0, "max_height": 100.0}
    boxes = [
        {"box_id": 1, "w": 40.0, "l": 30.0, "h": 20.0, "weight_kg": 2.0, "handling": ["FRAGILE"]},
        {"box_id": 2, "w": 40.0, "l": 30.0, "h": 20.0, "weight_kg": 9.0},
    ]
    for plan in client.post("/plan", json={"load_job_id": 5, "pallet": pallet, "boxes": boxes}).json()["plans"]:
        order = [p["box_id"] for p in sorted(plan["placements"], key=lambda p: p["z"])]
        assert order == [2, 1]  # heavy at the bottom, fragile on top


def test_infeasible_returns_422():
    boxes = [{"box_id": 9, "w": 200.0, "l": 200.0, "h": 10.0}]
    r = client.post("/plan", json={"load_job_id": 6, "pallet": PALLET, "boxes": boxes})
    assert r.status_code == 422
    assert r.json()["error"]["code"] == "PLAN_INFEASIBLE"


@pytest.mark.parametrize(
    "payload",
    [
        {"load_job_id": 1, "pallet": PALLET, "boxes": []},
        {"load_job_id": 1, "pallet": PALLET, "boxes": [{"box_id": 1, "w": 0, "l": 10, "h": 10}]},
        {"load_job_id": 1, "pallet": PALLET, "boxes": _boxes(1), "modes": ["fast"]},
        {"load_job_id": 1, "pallet": PALLET, "boxes": _boxes(1) + _boxes(1)},
        {"pallet": PALLET, "boxes": _boxes(1)},
    ],
)
def test_validation_error_is_400(payload):
    r = client.post("/plan", json=payload)
    assert r.status_code == 400
    body = r.json()
    assert body["error"]["code"] == "VALIDATION_ERROR"
    assert body["error"]["details"]["errors"]


def test_model_not_ready_503():
    app.state.pct_status = "loading"
    try:
        r = client.post("/plan", json={"load_job_id": 1, "pallet": PALLET, "boxes": _boxes(1)})
        assert r.status_code == 503
        assert r.json()["error"]["code"] == "MODEL_NOT_READY"
        assert client.get("/health").json()["model_loaded"] is False
    finally:
        app.state.pct_status = "unavailable"


def test_replan_keeps_clear_of_fixed_boxes():
    # DT-34: a rejected box left a hole; re-plan the rest around boxes that keep their spots.
    fixed = [{"box_id": 100, "x": 0, "y": 0, "z": 0, "w": 60, "l": 110, "h": 50}]
    boxes = _boxes(3, w=40.0, l=30.0, h=25.0)
    r = client.post("/plan", json={"load_job_id": 1, "pallet": PALLET, "boxes": boxes, "fixed": fixed,
                                   "modes": ["volume"]})
    assert r.status_code == 200
    plan = r.json()["plans"][0]
    _assert_valid(plan, PALLET, boxes)
    assert [p["box_id"] for p in plan["placements"]] and 100 not in [p["box_id"] for p in plan["placements"]]
    for p in plan["placements"]:
        assert not _overlaps(p, fixed[0])
