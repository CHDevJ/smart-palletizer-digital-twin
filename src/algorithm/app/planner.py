"""Pick one layout per mode from the pool of heuristic and PCT layouts.

Every mode first drops layouts that break the FRAGILE rule (heuristic
layouts never do, so one always remains), then ranks by its own score
(temporary weights, docs/decisions.md #17). The number of boxes placed is
not compared: Spring sends what does not fit to the next pallet, and ranking
by it made one layout best for every mode (DT-73).

The modes share one pool, so the same layout is often best for several
modes and the user would see identical plans. To avoid that, each mode may
take a slightly worse layout (same FRAGILE result, mode score
at most DISTINCT_TOLERANCE below its best) when that makes the plans
differ (docs/decisions.md #20).
"""
from __future__ import annotations

import itertools
import os
from typing import Callable, Dict, List, Optional, Sequence

from .packer import Layout, fragile_violations, heuristic_layout, metrics, to_plan
from .pct_planner import PctPlanner
from .schemas import BoxIn, FixedBox, Metrics, Pallet, Plan, PlanMode

# C's fill weight: at 0.2 it emptied first pallets for a little stability and used 1-2 more pallets (DT-73).
STABLE_FILL_WEIGHT = 0.5

MODE_SCORE: Dict[PlanMode, Callable[[Metrics], float]] = {
    # A: fill rate, lower stack breaks ties.
    PlanMode.volume: lambda m: m.fill - 0.001 * m.height,
    # B: fill and stability together.
    PlanMode.balanced: lambda m: m.fill + 0.5 * m.support_min - 0.5 * m.com_offset,
    # C: stability first, fill a little.
    PlanMode.stable: lambda m: m.support_min - m.com_offset + STABLE_FILL_WEIGHT * m.fill,
}

# How much mode score a mode may give up to differ from the other plans.
DEFAULT_DISTINCT_TOLERANCE = 0.05
# Near-best layouts considered per mode when looking for distinct plans.
DISTINCT_CANDIDATES = 6


def distinct_tolerance() -> float:
    return max(0.0, float(os.getenv("PLAN_DISTINCT_TOLERANCE", DEFAULT_DISTINCT_TOLERANCE)))


def _rank(layout: Layout, pallet: Pallet, mode: PlanMode) -> tuple:
    m = metrics(layout.placed, pallet)
    return -fragile_violations(layout.placed), round(MODE_SCORE[mode](m), 6)


def _signature(layout: Layout) -> tuple:
    return tuple((p.box.box_id, round(p.x, 1), round(p.y, 1), round(p.z, 1), p.rot) for p in layout.placed)


def _dedupe(pool: Sequence[Layout]) -> List[Layout]:
    seen, out = set(), []
    for lay in pool:
        sig = _signature(lay)
        if sig not in seen:
            seen.add(sig)
            out.append(lay)
    return out


def choose(pool: Sequence[Layout], pallet: Pallet, modes: Sequence[PlanMode],
           tolerance: Optional[float] = None) -> Dict[PlanMode, Layout]:
    """Best layout per mode, preferring a set of mutually different layouts."""
    tol = distinct_tolerance() if tolerance is None else tolerance
    pool = _dedupe(pool)
    options: Dict[PlanMode, List[tuple]] = {}
    for mode in modes:
        ranked = sorted(((_rank(lay, pallet, mode), i) for i, lay in enumerate(pool)), reverse=True)
        best = ranked[0][0]
        near = [(best[1] - r[1], i) for r, i in ranked
                if r[0] == best[0] and r[1] >= best[1] - tol - 1e-9]
        options[mode] = near[:DISTINCT_CANDIDATES]

    # Most distinct layouts first, then the smallest total score loss.
    # At most 6^3 = 216 combinations.
    def key(combo):
        return (len({i for _, i in combo}), -round(sum(loss for loss, _ in combo), 6))

    combo = max(itertools.product(*(options[m] for m in modes)), key=key)
    return {mode: pool[i] for mode, (_, i) in zip(modes, combo)}


def make_plans(boxes: Sequence[BoxIn], pallet: Pallet, modes: Sequence[PlanMode],
               pct: Optional[PctPlanner] = None, seed: int = 0,
               fixed: Sequence[FixedBox] = ()) -> tuple[List[Plan], Dict[PlanMode, str]]:
    pool: List[Layout] = [heuristic_layout(boxes, pallet, m, fixed=fixed) for m in PlanMode]
    # shortcut: the PCT model cannot start from boxes already on the pallet, so a re-plan uses the heuristic only.
    if pct is not None and not fixed:
        pool += pct.layouts(boxes, pallet, seed=seed)

    chosen = choose(pool, pallet, modes)
    plans = [to_plan(mode, chosen[mode], pallet) for mode in modes]
    return plans, {mode: chosen[mode].source for mode in modes}
