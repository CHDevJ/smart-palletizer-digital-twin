"""Heuristic pallet packer used until the PCT model is wired in (DT-15).

Places boxes one by one at candidate corner positions with gravity (a box
drops onto whatever is below it). Each mode uses a different box order,
minimum support ratio and position score. Only horizontal rotation
(rot 0/1) is allowed, as agreed in docs/decisions.md.

Coordinates: origin at the pallet's left-front-bottom corner, x along
pallet length, y along pallet width, z up. A placement's x, y, z is the
box's own left-front-bottom corner. Units are cm and kg.
"""
from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Callable, Dict, List, Optional, Sequence, Tuple

from .schemas import BoxIn, Handling, Metrics, Pallet, Placement, Plan, PlanMode

EPS = 1e-6

# Used while the pallet height limit is undecided (decisions.md #8).
DEFAULT_MAX_HEIGHT_CM = 180.0


@dataclass(frozen=True)
class ModeConfig:
    min_support: float
    order_key: Callable[[BoxIn], tuple]
    # Lower score wins. Args: x, y, z, w, l, h, pallet
    score: Callable[[float, float, float, float, float, float, Pallet], tuple]


def _volume(b: BoxIn) -> float:
    return b.w * b.l * b.h


def _weight(b: BoxIn) -> float:
    # Weight unknown -> treat density as uniform (1 kg per 1000 cm^3).
    return b.weight_kg if b.weight_kg is not None else _volume(b) / 1000.0


def _center_dist(x, y, w, l, p: Pallet) -> float:
    return math.hypot(x + w / 2 - p.length / 2, y + l / 2 - p.width / 2)


def _fragile_last(b: BoxIn) -> int:
    # Fragile boxes go late so fewer boxes end up on top of them.
    return 1 if Handling.FRAGILE in b.handling else 0


MODES: Dict[PlanMode, ModeConfig] = {
    # A: big boxes first, fill bottom-left-low, accept partial support.
    PlanMode.volume: ModeConfig(
        min_support=0.6,
        order_key=lambda b: (_fragile_last(b), -_volume(b), -b.h),
        score=lambda x, y, z, w, l, h, p: (round(z + h, 3), round(x + y, 3)),
    ),
    # B: heavy-ish and big first, prefer low and near the center.
    PlanMode.balanced: ModeConfig(
        min_support=0.8,
        order_key=lambda b: (_fragile_last(b), -(_weight(b) * _volume(b)) ** 0.5),
        score=lambda x, y, z, w, l, h, p: (
            round(z + h, 3),
            round(_center_dist(x, y, w, l, p), 3),
        ),
    ),
    # C: heaviest and widest first, full support, keep weight centered.
    PlanMode.stable: ModeConfig(
        min_support=0.95,
        order_key=lambda b: (_fragile_last(b), -_weight(b), -(b.w * b.l)),
        score=lambda x, y, z, w, l, h, p: (
            round(z, 3),
            round(_center_dist(x, y, w, l, p), 3),
            round(h, 3),
        ),
    ),
}


@dataclass
class _Placed:
    box: BoxIn
    x: float
    y: float
    z: float
    w: float
    l: float
    h: float
    rot: int
    support: float

    @property
    def top(self) -> float:
        return self.z + self.h


def _overlap_1d(a0, a1, b0, b1) -> float:
    return max(0.0, min(a1, b1) - max(a0, b0))


def _footprint_overlap(x, y, w, l, o: _Placed) -> float:
    return _overlap_1d(x, x + w, o.x, o.x + o.w) * _overlap_1d(y, y + l, o.y, o.y + o.l)


def _drop(x, y, w, l, placed: Sequence[_Placed]) -> Tuple[float, List[_Placed]]:
    """Return resting z for a footprint and the boxes it rests on."""
    under = [o for o in placed if _footprint_overlap(x, y, w, l, o) > EPS]
    if not under:
        return 0.0, []
    z = max(o.top for o in under)
    return z, [o for o in under if abs(o.top - z) < EPS]


def _support_ratio(x, y, w, l, z, below: Sequence[_Placed]) -> float:
    if z < EPS:
        return 1.0
    area = sum(_footprint_overlap(x, y, w, l, o) for o in below)
    return min(1.0, area / (w * l))


def _fragile_ok(box: BoxIn, below: Sequence[_Placed]) -> bool:
    # FRAGILE: nothing heavier than the fragile box may sit on it.
    for o in below:
        if Handling.FRAGILE in o.box.handling and _weight(box) > _weight(o.box) + EPS:
            return False
    return True


def _candidates(placed: Sequence[_Placed]) -> Tuple[List[float], List[float]]:
    xs = {0.0} | {round(o.x + o.w, 6) for o in placed} | {o.x for o in placed}
    ys = {0.0} | {round(o.y + o.l, 6) for o in placed} | {o.y for o in placed}
    return sorted(xs), sorted(ys)


def _best_position(
    box: BoxIn, placed: Sequence[_Placed], pallet: Pallet, max_h: float, cfg: ModeConfig
) -> Optional[_Placed]:
    xs, ys = _candidates(placed)
    best: Optional[Tuple[tuple, _Placed]] = None
    for rot, (w, l) in ((0, (box.w, box.l)), (1, (box.l, box.w))):
        if rot == 1 and abs(box.w - box.l) < EPS:
            continue
        for x in xs:
            if x + w > pallet.length + EPS:
                continue
            for y in ys:
                if y + l > pallet.width + EPS:
                    continue
                z, below = _drop(x, y, w, l, placed)
                if z + box.h > max_h + EPS:
                    continue
                support = _support_ratio(x, y, w, l, z, below)
                if support < cfg.min_support - EPS:
                    continue
                if not _fragile_ok(box, below):
                    continue
                key = cfg.score(x, y, z, w, l, box.h, pallet) + (rot,)
                if best is None or key < best[0]:
                    best = (key, _Placed(box, x, y, z, w, l, box.h, rot, support))
    return best[1] if best else None


def _metrics(placed: Sequence[_Placed], pallet: Pallet) -> Metrics:
    if not placed:
        return Metrics(fill=0.0, height=0.0, support_min=0.0, com_offset=0.0)
    height = max(o.top for o in placed)
    vol = sum(o.w * o.l * o.h for o in placed)
    fill = vol / (pallet.length * pallet.width * height)

    total_w = sum(_weight(o.box) for o in placed)
    if total_w > EPS:
        cx = sum(_weight(o.box) * (o.x + o.w / 2) for o in placed) / total_w
        cy = sum(_weight(o.box) * (o.y + o.l / 2) for o in placed) / total_w
    else:
        cx, cy = pallet.length / 2, pallet.width / 2
    # Denominator: half the pallet diagonal (decisions.md #10 draft).
    half_diag = math.hypot(pallet.length, pallet.width) / 2
    com = math.hypot(cx - pallet.length / 2, cy - pallet.width / 2) / half_diag

    return Metrics(
        fill=round(min(1.0, fill), 4),
        height=round(height, 1),
        support_min=round(min(o.support for o in placed), 4),
        com_offset=round(min(1.0, com), 4),
    )


def pack(boxes: Sequence[BoxIn], pallet: Pallet, mode: PlanMode) -> Plan:
    cfg = MODES[mode]
    max_h = pallet.max_height or DEFAULT_MAX_HEIGHT_CM
    placed: List[_Placed] = []
    unplaced: List[int] = []
    for box in sorted(boxes, key=cfg.order_key):
        spot = _best_position(box, placed, pallet, max_h, cfg)
        if spot is None:
            unplaced.append(box.box_id)
        else:
            placed.append(spot)

    placements = [
        Placement(
            order=i,
            box_id=o.box.box_id,
            x=round(o.x, 1),
            y=round(o.y, 1),
            z=round(o.z, 1),
            w=round(o.w, 1),
            l=round(o.l, 1),
            h=round(o.h, 1),
            rot=o.rot,
        )
        for i, o in enumerate(placed, start=1)
    ]
    return Plan(
        mode=mode,
        placements=placements,
        unplaced_box_ids=unplaced,
        metrics=_metrics(placed, pallet),
        pallet_full=bool(unplaced),
    )
