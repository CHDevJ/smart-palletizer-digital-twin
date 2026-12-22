"""Box gap (decisions.md #14) and stability score (decisions.md #10)."""
import numpy as np
import pytest

from app.packer import heuristic_layout, metrics, stability_score
from app.planner import make_plans
from app.schemas import BoxIn, Pallet, PlanMode

PALLET = Pallet(length=110, width=110, max_height=180)


def _job(seed, n=10):
    rng = np.random.default_rng(seed)
    return [BoxIn(box_id=i + 1, w=float(rng.integers(20, 61)) + 0.3, l=float(rng.integers(20, 61)),
                  h=float(rng.integers(15, 46)), weight_kg=float(rng.uniform(1, 15))) for i in range(n)]


def _gap_between(a, b):
    """Horizontal clearance between two real boxes whose heights overlap (inf if they don't)."""
    if min(a.z + a.h, b.z + b.h) - max(a.z, b.z) <= 1e-6:
        return float("inf")
    dx = max(b.x - (a.x + a.w), a.x - (b.x + b.w))
    dy = max(b.y - (a.y + a.l), a.y - (b.y + b.l))
    return max(dx, dy)


def _check_gap(placements, gap):
    for p in placements:
        assert p.x >= -1e-6 and p.y >= -1e-6
        assert p.x + p.w <= PALLET.length + 1e-6 and p.y + p.l <= PALLET.width + 1e-6
    for i, a in enumerate(placements):
        for b in placements[i + 1:]:
            assert _gap_between(a, b) >= gap - 0.05, (a, b)  # 0.05: output is rounded to 0.1 cm


@pytest.mark.parametrize("mode", list(PlanMode))
@pytest.mark.parametrize("seed", range(5))
def test_heuristic_keeps_gap(mode, seed):
    boxes = _job(seed)
    plan = make_plans(boxes, PALLET, [mode])[0][0]
    _check_gap(plan.placements, 1.0)


def test_gap_env_zero_lets_boxes_touch(monkeypatch):
    monkeypatch.setenv("BOX_GAP_CM", "0")
    boxes = [BoxIn(box_id=i, w=55, l=55, h=20) for i in range(4)]
    layout = heuristic_layout(boxes, PALLET, PlanMode.volume)
    assert len(layout.placed) == 4 and not layout.unplaced  # 2x2 fills 110x110 exactly


def test_gap_can_still_use_pallet_edges():
    # 54.5 + 1 + 54.5 = 110: two rows fit only if boxes may touch the pallet edges.
    boxes = [BoxIn(box_id=i, w=54.5, l=54.5, h=20) for i in range(4)]
    layout = heuristic_layout(boxes, PALLET, PlanMode.volume, gap=1.0)
    assert len(layout.placed) == 4 and all(p.z == 0 for p in layout.placed)


def test_stability_score_formula():
    assert stability_score(1.0, 0.0) == 100
    assert stability_score(0.0, 0.5) == 0
    assert stability_score(1.0, 1.0) == 60
    assert stability_score(0.8, 0.1) == 80  # 0.6*0.8 + 0.4*0.8
    boxes = _job(0)
    m = metrics(heuristic_layout(boxes, PALLET, PlanMode.stable).placed, PALLET)
    assert m.stability_score == stability_score(m.support_min, m.com_offset)


# ------------------------------------------------- distinct plans (decisions.md #20)

from app.packer import Layout, Placed  # noqa: E402
from app.planner import choose  # noqa: E402


def _layout(name, spots, h=20):
    boxes = {i: BoxIn(box_id=i, w=50, l=50, h=h, weight_kg=5) for i in range(len(spots))}
    return Layout(name, [Placed(boxes[i], x, y, 0.0, 50, 50, h, 0) for i, (x, y) in enumerate(spots)])


def test_choose_prefers_different_layouts_within_tolerance():
    centered = _layout("centered", [(5, 30), (55, 30)])  # best for every mode
    corner = _layout("corner", [(0, 0), (50, 0)], h=25)   # same fill, taller, weight off-center
    modes = [PlanMode.volume, PlanMode.stable]
    same = choose([centered, corner], PALLET, modes, tolerance=0.0)
    assert same[PlanMode.volume] is same[PlanMode.stable]
    diff = choose([centered, corner], PALLET, modes, tolerance=1.0)
    assert diff[PlanMode.volume] is not diff[PlanMode.stable]
    assert centered in diff.values()  # one mode still gets the best layout


def test_choose_takes_free_difference_on_ties():
    # Equal volume score: picking different layouts costs nothing, even at tolerance 0.
    a, b = _layout("a", [(5, 30), (55, 30)]), _layout("b", [(0, 0), (50, 0)])
    got = choose([a, b], PALLET, [PlanMode.volume, PlanMode.stable], tolerance=0.0)
    assert got[PlanMode.stable] is a and got[PlanMode.volume] is b


def test_choose_ranks_by_mode_score_not_by_boxes_placed():
    # The rest goes to the next pallet (Spring), so a mode may place fewer boxes for its own score (DT-73).
    full = _layout("full", [(0, 0), (55, 0)])       # more fill, weight off-center
    partial = _layout("partial", [(30, 30)])        # one box, centered
    partial.unplaced = [1]
    got = choose([full, partial], PALLET, list(PlanMode), tolerance=0.0)
    assert got[PlanMode.volume] is full and got[PlanMode.balanced] is full
    assert got[PlanMode.stable] is partial


def test_choose_ignores_duplicate_layouts():
    a, a_copy = _layout("a", [(0, 0)]), _layout("a-copy", [(0, 0)])
    b = _layout("b", [(30, 30)])
    got = choose([a, a_copy, b], PALLET, [PlanMode.volume, PlanMode.stable], tolerance=1.0)
    assert {lay.source for lay in got.values()} in ({"a", "b"}, {"a-copy", "b"})
