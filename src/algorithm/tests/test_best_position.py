"""The numpy spot search must pick the same spots as checking them one by one (DT-74)."""
import numpy as np
import pytest

from app import packer
from app.packer import EPS, Placed, _candidates, boxes_below, footprint_overlap, fragile_ok, heuristic_layout, max_height
from app.schemas import BoxIn, FixedBox, Handling, Pallet, PlanMode

PALLET = Pallet(length=110, width=110, max_height=135)


def _one_by_one(box, placed, pallet, cfg, min_support, gap):
    best = None
    for rot, (rw, rl) in ((0, (box.w, box.l)), (1, (box.l, box.w))):
        if rot == 1 and abs(box.w - box.l) < EPS:
            continue
        w, l = rw + gap, rl + gap
        xs, ys = _candidates(placed, w, l, pallet)
        for x in xs:
            for y in ys:
                if x + w > pallet.length + EPS or y + l > pallet.width + EPS:
                    continue
                z = max((o.top for o in placed if footprint_overlap(x, y, w, l, o) > EPS), default=0.0)
                spot = Placed(box, x, y, z, w, l, box.h, rot, rw, rl, box.h)
                below = boxes_below(spot, placed)
                support = 1.0 if z < EPS else sum(footprint_overlap(x, y, w, l, o) for o in below) / (w * l)
                if z + box.h > max_height(pallet) + EPS or support < min_support - EPS or not fragile_ok(box, below):
                    continue
                key = cfg.score(x, y, z, w, l, box.h, pallet) + (rot,)
                if best is None or key < best[0]:
                    best = (key, spot)
    return best[1] if best else None


@pytest.mark.parametrize("mode", list(PlanMode))
@pytest.mark.parametrize("seed", range(4))
def test_same_layout_as_checking_spots_one_by_one(monkeypatch, seed, mode):
    rng = np.random.default_rng(seed)
    boxes = [BoxIn(box_id=i, w=round(float(rng.uniform(20, 50)), 1), l=round(float(rng.uniform(15, 40)), 1),
                   h=round(float(rng.uniform(10, 30)), 1), weight_kg=round(float(rng.uniform(1, 15)), 1),
                   handling=[Handling.FRAGILE] if rng.random() < 0.2 else []) for i in range(26)]

    def replan():
        base = sorted(heuristic_layout(boxes[:18], PALLET, PlanMode.volume).placed, key=lambda p: p.z)
        fixed = [FixedBox(box_id=p.box.box_id, x=p.x, y=p.y, z=p.z, w=p.out_w, l=p.out_l, h=p.out_h) for p in base[:-3]]
        out = heuristic_layout([p.box for p in base[-3:]] + boxes[18:], PALLET, mode, fixed=fixed)
        return [(p.box.box_id, p.x, p.y, p.z, p.rot) for p in base + out.placed], out.unplaced

    fast = replan()
    monkeypatch.setattr(packer, "_best_position", _one_by_one)
    assert fast == replan()
