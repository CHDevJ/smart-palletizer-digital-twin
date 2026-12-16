"""PCT planner tests. Skipped when torch or the RoboBPP submodule is missing."""
import numpy as np
import pytest

torch = pytest.importorskip("torch")

from app.packer import heuristic_layout, metrics  # noqa: E402
from app.pct_planner import DEFAULT_MODEL, PctPlanner  # noqa: E402
from app.planner import make_plans  # noqa: E402
from app.schemas import BoxIn, Pallet, PlanMode  # noqa: E402

pytestmark = pytest.mark.skipif(not DEFAULT_MODEL.exists(), reason="RoboBPP submodule not checked out")

PALLET = Pallet(length=110, width=110, max_height=180)


@pytest.fixture(scope="module")
def pct():
    p = PctPlanner(orders=16)
    p.load()
    return p


def _job(seed, n=10):
    rng = np.random.default_rng(seed)
    out = []
    for i in range(n):
        w, l = sorted(rng.integers(20, 61, 2).tolist(), reverse=True)
        out.append(BoxIn(box_id=i + 1, w=w + 0.3, l=l, h=int(rng.integers(15, 46)) + 0.1,
                         weight_kg=float(rng.uniform(1, 15))))
    return out


def _check(layout_or_plan_placements, boxes, pallet):
    by_id = {b.box_id: b for b in boxes}
    ps = layout_or_plan_placements
    for p in ps:
        b = by_id[p.box_id]
        assert p.x + p.w <= pallet.length + 1e-6 and p.y + p.l <= pallet.width + 1e-6
        assert p.z + p.h <= pallet.max_height + 1e-6
        assert (p.w, p.l) == ((b.w, b.l) if p.rot == 0 else (b.l, b.w))
    for i, a in enumerate(ps):
        for c in ps[i + 1:]:
            ov = lambda a0, a1, b0, b1: min(a1, b1) - max(a0, b0) > 1e-6  # noqa: E731
            assert not (ov(a.x, a.x + a.w, c.x, c.x + c.w) and ov(a.y, a.y + a.l, c.y, c.y + c.l)
                        and ov(a.z, a.z + a.h, c.z, c.z + c.h)), (a, c)


def test_rollout_valid(pct):
    boxes = _job(1, 30)
    lay = pct.rollout(boxes, PALLET)
    assert len(lay.placed) + len(lay.unplaced) == 30
    assert len(lay.placed) > 0


@pytest.mark.parametrize("seed", [3, 7, 11])
def test_plans_valid_and_not_worse_than_heuristic(pct, seed):
    boxes = _job(seed)
    plans, sources = make_plans(boxes, PALLET, list(PlanMode), pct=pct, seed=seed)
    for plan in plans:
        _check(plan.placements, boxes, PALLET)
        assert sorted([p.box_id for p in plan.placements] + plan.unplaced_box_ids) == sorted(b.box_id for b in boxes)
    volume = plans[0]
    h = metrics(heuristic_layout(boxes, PALLET, PlanMode.volume).placed, PALLET)
    assert len(volume.placements) == len(boxes)
    assert volume.metrics.fill >= h.fill - 1e-9


def test_orders_deterministic(pct):
    boxes = _job(5)
    a = [tuple(b.box_id for b in o) for o in pct.candidate_orders(boxes, seed=42)]
    b = [tuple(b.box_id for b in o) for o in pct.candidate_orders(boxes, seed=42)]
    assert a == b and len(set(a)) == len(a) == 16


def test_fragile_rule_holds_with_pct(pct):
    from app.packer import fragile_violations, Placed  # noqa: F401
    from app.schemas import Handling
    boxes = _job(9)
    boxes[0] = boxes[0].model_copy(update={"weight_kg": 0.5, "handling": [Handling.FRAGILE], "w": 60.0, "l": 60.0})
    plans, _ = make_plans(boxes, PALLET, list(PlanMode), pct=pct, seed=9)
    by_id = {b.box_id: b for b in boxes}
    for plan in plans:
        ps = plan.placements
        frag = [p for p in ps if p.box_id == boxes[0].box_id]
        for f in frag:
            for p in ps:
                on_top = abs(p.z - (f.z + f.h)) < 1.0 and min(p.x + p.w, f.x + f.w) - max(p.x, f.x) > 1e-6 \
                    and min(p.y + p.l, f.y + f.l) - max(p.y, f.y) > 1e-6
                assert not (on_top and (by_id[p.box_id].weight_kg or 0) > 0.5), (plan.mode, p)


def test_pct_keeps_gap(pct):
    from test_gap_score import _check_gap

    for seed in range(3):
        for layout in pct.layouts(_job(seed), PALLET, seed=seed)[:4]:
            ps = [type("P", (), dict(x=p.x, y=p.y, z=p.z, w=p.out_w, l=p.out_l, h=p.out_h)) for p in layout.placed]
            _check_gap(ps, 1.0)
