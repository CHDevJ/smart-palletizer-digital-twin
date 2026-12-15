"""Layouts, metrics, and the heuristic packer.

A *layout* is one complete way to put a job's boxes on a pallet. Layouts
come from the heuristic below and from PCT (pct_planner.py). planner.py
pools them and picks the best layout for each mode.

Coordinates: origin at the pallet's left-front-bottom corner, x along
pallet length, y along pallet width, z up. A placement's x, y, z is the
box's own left-front-bottom corner. Units are cm and kg. Only horizontal
rotation (rot 0/1) is allowed, as agreed in docs/decisions.md.
"""
from __future__ import annotations

import math
from dataclasses import dataclass, field
from typing import Callable, Dict, List, Optional, Sequence, Tuple

from .schemas import BoxIn, Handling, Metrics, Pallet, Placement, Plan, PlanMode

EPS = 1e-6

# Used while the pallet height limit is undecided (decisions.md #8).
DEFAULT_MAX_HEIGHT_CM = 180.0


def max_height(pallet: Pallet) -> float:
    return pallet.max_height or DEFAULT_MAX_HEIGHT_CM


def weight(b: BoxIn) -> float:
    # Weight unknown -> treat density as uniform (1 kg per 1000 cm^3).
    return b.weight_kg if b.weight_kg is not None else b.w * b.l * b.h / 1000.0


@dataclass
class Placed:
    """One placed box.

    x..h is the footprint used for collision and support checks. PCT works
    on a 1 cm grid, so its footprint is the box size rounded up; out_w/l/h
    keep the real (rotated) size that is reported to Spring.
    """

    box: BoxIn
    x: float
    y: float
    z: float
    w: float
    l: float
    h: float
    rot: int
    out_w: float = 0.0
    out_l: float = 0.0
    out_h: float = 0.0

    def __post_init__(self):
        self.out_w = self.out_w or self.w
        self.out_l = self.out_l or self.l
        self.out_h = self.out_h or self.h

    @property
    def top(self) -> float:
        return self.z + self.h


@dataclass
class Layout:
    source: str  # e.g. "heuristic:stable", "pct:order-3"
    placed: List[Placed]
    unplaced: List[int] = field(default_factory=list)


def _overlap_1d(a0, a1, b0, b1) -> float:
    return max(0.0, min(a1, b1) - max(a0, b0))


def footprint_overlap(x, y, w, l, o: Placed) -> float:
    return _overlap_1d(x, x + w, o.x, o.x + o.w) * _overlap_1d(y, y + l, o.y, o.y + o.l)


def boxes_below(p: Placed, placed: Sequence[Placed]) -> List[Placed]:
    """Boxes whose top touches p's bottom inside p's footprint."""
    if p.z < EPS:
        return []
    return [o for o in placed if o is not p and abs(o.top - p.z) < EPS
            and footprint_overlap(p.x, p.y, p.w, p.l, o) > EPS]


def support_ratio(x, y, w, l, z, below: Sequence[Placed]) -> float:
    if z < EPS:
        return 1.0
    area = sum(footprint_overlap(x, y, w, l, o) for o in below)
    return min(1.0, area / (w * l))


def fragile_ok(box: BoxIn, below: Sequence[Placed]) -> bool:
    # FRAGILE: nothing heavier than the fragile box may sit directly on it.
    return all(not (Handling.FRAGILE in o.box.handling and weight(box) > weight(o.box) + EPS) for o in below)


def fragile_violations(placed: Sequence[Placed]) -> int:
    return sum(0 if fragile_ok(p.box, boxes_below(p, placed)) else 1 for p in placed)


def metrics(placed: Sequence[Placed], pallet: Pallet) -> Metrics:
    if not placed:
        return Metrics(fill=0.0, height=0.0, support_min=0.0, com_offset=0.0)
    height = max(p.z + p.out_h for p in placed)
    vol = sum(p.out_w * p.out_l * p.out_h for p in placed)
    fill = vol / (pallet.length * pallet.width * height)

    total_w = sum(weight(p.box) for p in placed)
    if total_w > EPS:
        cx = sum(weight(p.box) * (p.x + p.out_w / 2) for p in placed) / total_w
        cy = sum(weight(p.box) * (p.y + p.out_l / 2) for p in placed) / total_w
    else:
        cx, cy = pallet.length / 2, pallet.width / 2
    # Denominator: half the pallet diagonal (decisions.md #10 draft).
    half_diag = math.hypot(pallet.length, pallet.width) / 2
    com = math.hypot(cx - pallet.length / 2, cy - pallet.width / 2) / half_diag
    support = min(support_ratio(p.x, p.y, p.w, p.l, p.z, boxes_below(p, placed)) for p in placed)

    return Metrics(
        fill=round(min(1.0, fill), 4),
        height=round(height, 1),
        support_min=round(support, 4),
        com_offset=round(min(1.0, com), 4),
    )


def to_plan(mode: PlanMode, layout: Layout, pallet: Pallet) -> Plan:
    placements = [
        Placement(order=i, box_id=p.box.box_id, x=round(p.x, 1), y=round(p.y, 1), z=round(p.z, 1),
                  w=round(p.out_w, 1), l=round(p.out_l, 1), h=round(p.out_h, 1), rot=p.rot)
        for i, p in enumerate(layout.placed, start=1)
    ]
    return Plan(mode=mode, placements=placements, unplaced_box_ids=list(layout.unplaced),
                metrics=metrics(layout.placed, pallet), pallet_full=bool(layout.unplaced))


# ---------------------------------------------------------------- heuristic

@dataclass(frozen=True)
class HeuristicConfig:
    min_support: float
    order_key: Callable[[BoxIn], tuple]
    # Lower score wins. Args: x, y, z, w, l, h, pallet
    score: Callable[[float, float, float, float, float, float, Pallet], tuple]


# If no spot meets min_support, retry with these lower limits before giving up.
SUPPORT_FALLBACK = (0.8, 0.6)


def _volume(b: BoxIn) -> float:
    return b.w * b.l * b.h


def _center_dist(x, y, w, l, p: Pallet) -> float:
    return math.hypot(x + w / 2 - p.length / 2, y + l / 2 - p.width / 2)


def _fragile_last(b: BoxIn) -> int:
    # Fragile boxes go late so fewer boxes end up on top of them.
    return 1 if Handling.FRAGILE in b.handling else 0


HEURISTICS: Dict[PlanMode, HeuristicConfig] = {
    # A: big boxes first, fill bottom-left-low, accept partial support.
    PlanMode.volume: HeuristicConfig(
        min_support=0.6,
        order_key=lambda b: (_fragile_last(b), -_volume(b), -b.h),
        score=lambda x, y, z, w, l, h, p: (round(z + h, 3), round(x + y, 3)),
    ),
    # B: heavy-ish and big first, prefer low and near the center.
    PlanMode.balanced: HeuristicConfig(
        min_support=0.8,
        order_key=lambda b: (_fragile_last(b), -(weight(b) * _volume(b)) ** 0.5),
        score=lambda x, y, z, w, l, h, p: (round(z + h, 3), round(_center_dist(x, y, w, l, p), 3)),
    ),
    # C: heaviest and widest first, full support, keep weight centered.
    PlanMode.stable: HeuristicConfig(
        min_support=0.95,
        order_key=lambda b: (_fragile_last(b), -weight(b), -(b.w * b.l)),
        score=lambda x, y, z, w, l, h, p: (round(z, 3), round(_center_dist(x, y, w, l, p), 3), round(h, 3)),
    ),
}


def _drop(x, y, w, l, placed: Sequence[Placed]) -> Tuple[float, List[Placed]]:
    """Return resting z for a footprint and the boxes it rests on."""
    under = [o for o in placed if footprint_overlap(x, y, w, l, o) > EPS]
    if not under:
        return 0.0, []
    z = max(o.top for o in under)
    return z, [o for o in under if abs(o.top - z) < EPS]


def _candidates(placed: Sequence[Placed], w: float, l: float, pallet: Pallet) -> Tuple[List[float], List[float]]:
    # Corners of placed boxes, plus spots that line a box's far edge up with
    # a placed box or the pallet edge (needed for full support on top).
    xs = {0.0, pallet.length - w}
    ys = {0.0, pallet.width - l}
    for o in placed:
        xs |= {o.x, o.x + o.w, o.x + o.w - w}
        ys |= {o.y, o.y + o.l, o.y + o.l - l}
    return sorted(round(v, 6) for v in xs if v > -EPS), sorted(round(v, 6) for v in ys if v > -EPS)


def _best_position(box: BoxIn, placed: Sequence[Placed], pallet: Pallet, cfg: HeuristicConfig,
                   min_support: float) -> Optional[Placed]:
    max_h = max_height(pallet)
    best: Optional[Tuple[tuple, Placed]] = None
    for rot, (w, l) in ((0, (box.w, box.l)), (1, (box.l, box.w))):
        if rot == 1 and abs(box.w - box.l) < EPS:
            continue
        xs, ys = _candidates(placed, w, l, pallet)
        for x in xs:
            if x + w > pallet.length + EPS:
                continue
            for y in ys:
                if y + l > pallet.width + EPS:
                    continue
                z, below = _drop(x, y, w, l, placed)
                if z + box.h > max_h + EPS:
                    continue
                if support_ratio(x, y, w, l, z, below) < min_support - EPS:
                    continue
                if not fragile_ok(box, below):
                    continue
                key = cfg.score(x, y, z, w, l, box.h, pallet) + (rot,)
                if best is None or key < best[0]:
                    best = (key, Placed(box, x, y, z, w, l, box.h, rot))
    return best[1] if best else None


def heuristic_layout(boxes: Sequence[BoxIn], pallet: Pallet, mode: PlanMode) -> Layout:
    cfg = HEURISTICS[mode]
    limits = [cfg.min_support] + [s for s in SUPPORT_FALLBACK if s < cfg.min_support]
    placed: List[Placed] = []
    unplaced: List[int] = []
    for box in sorted(boxes, key=cfg.order_key):
        spot = None
        for limit in limits:
            spot = _best_position(box, placed, pallet, cfg, limit)
            if spot:
                break
        if spot is None:
            unplaced.append(box.box_id)
        else:
            placed.append(spot)
    return Layout(f"heuristic:{mode.value}", placed, unplaced)
