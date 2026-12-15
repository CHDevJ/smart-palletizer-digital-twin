"""Pick one layout per mode from the pool of heuristic and PCT layouts.

Every mode first drops layouts that break the FRAGILE rule (heuristic
layouts never do, so one always remains), then prefers layouts that place
more boxes, then ranks by its own score (temporary weights,
docs/decisions.md #17).
"""
from __future__ import annotations

from typing import Callable, Dict, List, Optional, Sequence

from .packer import Layout, fragile_violations, heuristic_layout, metrics, to_plan
from .pct_planner import PctPlanner
from .schemas import BoxIn, Metrics, Pallet, Plan, PlanMode

MODE_SCORE: Dict[PlanMode, Callable[[Metrics], float]] = {
    # A: fill rate, lower stack breaks ties.
    PlanMode.volume: lambda m: m.fill - 0.001 * m.height,
    # B: fill and stability together.
    PlanMode.balanced: lambda m: m.fill + 0.5 * m.support_min - 0.5 * m.com_offset,
    # C: stability first, fill a little.
    PlanMode.stable: lambda m: m.support_min - m.com_offset + 0.2 * m.fill,
}


def _rank(layout: Layout, pallet: Pallet, mode: PlanMode) -> tuple:
    m = metrics(layout.placed, pallet)
    return (-fragile_violations(layout.placed), len(layout.placed), round(MODE_SCORE[mode](m), 6))


def make_plans(boxes: Sequence[BoxIn], pallet: Pallet, modes: Sequence[PlanMode],
               pct: Optional[PctPlanner] = None, seed: int = 0) -> tuple[List[Plan], Dict[PlanMode, str]]:
    pool: List[Layout] = [heuristic_layout(boxes, pallet, m) for m in PlanMode]
    if pct is not None:
        pool += pct.layouts(boxes, pallet, seed=seed)

    plans, sources = [], {}
    for mode in modes:
        best = max(pool, key=lambda lay: _rank(lay, pallet, mode))
        plans.append(to_plan(mode, best, pallet))
        sources[mode] = best.source
    return plans, sources
