"""PCT (Packing Configuration Tree) layouts with order search.

PCT places boxes one at a time in the order it is given. The job's boxes
are all known up front, so we run PCT on several box orders and let
planner.py pick the best result per mode ("PCT + order search",
docs/decisions.md).

- Model weights: RoboBPP pretrained `PCT-occupancy.pt` (real parcel data,
  1 grid cell = 1 cm, horizontal rotation only, stability check).
- Bin state (EMS leaf nodes, stability check): RoboBPP's training-time
  `Space` class, loaded from the submodule at runtime. RoboBPP has no
  license file, so its code is not copied into this repo.
- Network code: vendored from the official PCT repo (MIT), see app/pct/.
"""
from __future__ import annotations

import importlib.util
import logging
import math
import os
import sys
import types
from pathlib import Path
from typing import List, Optional, Sequence

import numpy as np

from .packer import EPS, Layout, Placed, box_gap, footprint_overlap, max_height, real_support_ratio, weight
from .schemas import BoxIn, Pallet

log = logging.getLogger("algorithm.pct")

BACKEND_DIR = Path(__file__).resolve().parents[3]
ROBOBPP = BACKEND_DIR / "third_party" / "RoboBPP"
DEFAULT_MODEL = ROBOBPP / "test/model/pct/PCT-occupancy.pt"
DEFAULT_SPACE_DIR = ROBOBPP / "code/learning_based/PCT/pct_envs/PctDiscrete0"

INTERNAL_NODES = 80  # max boxes per pallet the model can see
LEAF_NODES = 50
SETTING = 1  # PCT setting 1: 2 horizontal orientations + stability check
# PCT's own stability check accepts some spots that rest on a box corner or
# float (about 6 % of placements in our tests). Spots whose real support
# ratio is below this are removed before the model chooses.
MIN_SUPPORT = 0.6


def _load_space_class(space_dir: Path):
    """Import RoboBPP's space.py without running its package __init__ (needs gym/pandas)."""
    pkg_name = "_robobpp_pct_env"
    if pkg_name not in sys.modules:
        pkg = types.ModuleType(pkg_name)
        pkg.__path__ = [str(space_dir)]
        sys.modules[pkg_name] = pkg
    spec = importlib.util.spec_from_file_location(f"{pkg_name}.space", space_dir / "space.py")
    mod = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = mod
    # Don't leave __pycache__ inside the submodule (it shows up as a dirty submodule).
    prev, sys.dont_write_bytecode = sys.dont_write_bytecode, True
    try:
        spec.loader.exec_module(mod)
    finally:
        sys.dont_write_bytecode = prev
    return mod.Space


class PctPlanner:
    def __init__(self, model_path: Optional[Path] = None, space_dir: Optional[Path] = None,
                 orders: Optional[int] = None):
        self.model_path = Path(model_path or os.getenv("PCT_MODEL_PATH") or DEFAULT_MODEL)
        self.space_dir = Path(space_dir or os.getenv("PCT_SPACE_DIR") or DEFAULT_SPACE_DIR)
        self.orders = int(orders or os.getenv("PCT_ORDERS") or 32)
        self.policy = None
        self.Space = None

    def load(self) -> None:
        import torch  # imported lazily so the heuristic works without torch

        from .pct.model import DRL_GAT, load_policy

        if not self.model_path.exists():
            raise FileNotFoundError(f"PCT model not found: {self.model_path} (git submodule update --init)")
        self.Space = _load_space_class(self.space_dir)
        policy = DRL_GAT(64, 128, 1, INTERNAL_NODES, 6, LEAF_NODES)
        load_policy(str(self.model_path), policy)
        policy.eval()
        torch.set_num_threads(max(1, min(4, os.cpu_count() or 1)))
        self.policy = policy
        log.info("PCT model loaded: %s", self.model_path)

    # ---------------------------------------------------------------- orders

    def candidate_orders(self, boxes: Sequence[BoxIn], seed: int) -> List[List[BoxIn]]:
        vol = lambda b: b.w * b.l * b.h  # noqa: E731
        fixed = [
            list(boxes),
            sorted(boxes, key=lambda b: -vol(b)),
            sorted(boxes, key=lambda b: -(b.w * b.l)),
            sorted(boxes, key=lambda b: -weight(b)),
            sorted(boxes, key=lambda b: (-b.h, -vol(b))),
        ]
        rng = np.random.default_rng(seed)
        orders, seen = [], set()
        tries = 0
        while len(orders) < self.orders and tries < self.orders * 5:
            o = fixed[tries] if tries < len(fixed) else [boxes[i] for i in rng.permutation(len(boxes))]
            tries += 1
            key = tuple(b.box_id for b in o)
            if key not in seen:
                seen.add(key)
                orders.append(o)
        return orders

    def layouts(self, boxes: Sequence[BoxIn], pallet: Pallet, seed: int = 0) -> List[Layout]:
        if self.policy is None or len(boxes) > INTERNAL_NODES:
            return []
        gap = box_gap()
        return [self.rollout(order, pallet, f"pct:order-{i}", gap)
                for i, order in enumerate(self.candidate_orders(boxes, seed))]

    # --------------------------------------------------------------- rollout

    def rollout(self, order: Sequence[BoxIn], pallet: Pallet, source: str = "pct", gap: float = 0.0) -> Layout:
        import torch

        # Boxes and pallet both grow by the gap (see packer.heuristic_layout),
        # so real boxes keep at least `gap` between them but may touch the
        # pallet edges.
        L, W = int(math.floor(pallet.length + gap)), int(math.floor(pallet.width + gap))
        H = int(math.floor(max_height(pallet)))
        grid = {b.box_id: (math.ceil(b.w + gap - 1e-6), math.ceil(b.l + gap - 1e-6), math.ceil(b.h - 1e-6))
                for b in order}
        size_min = min(min(s) for s in grid.values())
        space = self.Space(L, W, H, size_min, INTERNAL_NODES)
        factor = 1.0 / max(L, W, H)  # same normalization RoboBPP uses at test time

        placed: List[Placed] = []
        unplaced: List[int] = []
        for box in order:
            gw, gl, gh = grid[box.box_id]
            leaves = []
            for xs, ys, zs, xe, ye, ze in space.EMSPoint([gw, gl, gh], SETTING):
                if (space.drop_box_virtual([xe - xs, ye - ys, ze - zs], (xs, ys), False, 1, SETTING)
                        and self._supported(box, xs, ys, xe - xs, ye - ys, gw, gl, placed)):
                    leaves.append([xs, ys, zs, xe, ye, H, 0, 0, 1])
                    if len(leaves) >= LEAF_NODES:
                        break
            if not leaves:
                unplaced.append(box.box_id)
                continue

            leaf_vec = np.zeros((LEAF_NODES, 9))
            leaf_vec[: len(leaves)] = leaves
            nxt = np.zeros((1, 9))
            nxt[0, 3:6] = sorted((gw, gl, gh))
            nxt[0, 0] = 1  # density, unused in setting 1
            nxt[0, -1] = 1
            obs = torch.as_tensor(np.concatenate((space.box_vec, leaf_vec, nxt)), dtype=torch.float32)[None]
            with torch.no_grad():
                _, idx, _, _ = self.policy(obs, True, normFactor=factor)
            leaf = leaf_vec[int(idx.squeeze())]
            x0, y0 = int(leaf[0]), int(leaf[1])
            sx, sy = int(leaf[3] - leaf[0]), int(leaf[4] - leaf[1])
            rot = 0 if (sx, sy) == (gw, gl) else 1

            if not space.drop_box((sx, sy, gh), (x0, y0), 0, 1, SETTING):
                unplaced.append(box.box_id)
                continue
            pb = space.boxes[-1]
            space.GENEMS([pb.lx, pb.ly, pb.lz, pb.lx + pb.x, pb.ly + pb.y, pb.lz + pb.z])
            out_w, out_l = (box.w, box.l) if rot == 0 else (box.l, box.w)
            placed.append(Placed(box, float(pb.lx), float(pb.ly), float(pb.lz), float(pb.x), float(pb.y),
                                 float(pb.z), rot, out_w, out_l, box.h))
        return Layout(source, placed, unplaced)

    @staticmethod
    def _supported(box: BoxIn, x: float, y: float, sx: float, sy: float, gw: int, gl: int,
                   placed: Sequence[Placed]) -> bool:
        """Real support ratio of `box` dropped at grid spot (x, y) with footprint sx x sy."""
        under = [o for o in placed if footprint_overlap(x, y, sx, sy, o) > EPS]
        if not under:
            return True
        z = max(o.top for o in under)
        out_w, out_l = (box.w, box.l) if (sx, sy) == (gw, gl) else (box.l, box.w)
        probe = Placed(box, x, y, z, sx, sy, 1.0, 0, out_w, out_l, box.h)
        below = [o for o in under if abs(o.top - z) < EPS]
        return real_support_ratio(probe, below) >= MIN_SUPPORT - EPS
