"""Request/response models matching openapi-algorithm.yaml (0.2.0-draft)."""
from __future__ import annotations

from enum import Enum
from typing import Any, List, Literal, Optional

from pydantic import BaseModel, Field, field_validator


class PlanMode(str, Enum):
    volume = "volume"      # A: maximize fill
    balanced = "balanced"  # B: balance
    stable = "stable"      # C: maximize stability


class Handling(str, Enum):
    NO_TIP = "NO_TIP"
    FRAGILE = "FRAGILE"


class Pallet(BaseModel):
    length: float = Field(gt=0, description="x direction, cm")
    width: float = Field(gt=0, description="y direction, cm")
    max_height: Optional[float] = Field(default=None, gt=0, description="cm, null = server default")


class BoxIn(BaseModel):
    box_id: int
    w: float = Field(gt=0)
    l: float = Field(gt=0)
    h: float = Field(gt=0)
    weight_kg: Optional[float] = Field(default=None, ge=0)
    handling: List[Handling] = Field(default_factory=list)


class FixedBox(BaseModel):
    """A box that already has its spot on the pallet (placed, or planned and kept). Corner + rotated size, cm."""
    box_id: int
    x: float
    y: float
    z: float
    w: float = Field(gt=0)
    l: float = Field(gt=0)
    h: float = Field(gt=0)


class PlanRequest(BaseModel):
    load_job_id: int
    pallet: Pallet
    boxes: List[BoxIn] = Field(min_length=1)
    # Re-plan around these (DT-34: a rejected box leaves a hole). Only the heuristic supports it.
    fixed: List[FixedBox] = Field(default_factory=list)
    modes: List[PlanMode] = Field(
        default_factory=lambda: [PlanMode.volume, PlanMode.balanced, PlanMode.stable]
    )

    @field_validator("boxes")
    @classmethod
    def unique_box_ids(cls, boxes: List[BoxIn]) -> List[BoxIn]:
        seen = set()
        dup = sorted({b.box_id for b in boxes if b.box_id in seen or seen.add(b.box_id)})
        if dup:
            raise ValueError(f"duplicate box_id: {dup}")
        return boxes

    @field_validator("modes")
    @classmethod
    def dedupe_modes(cls, modes: List[PlanMode]) -> List[PlanMode]:
        # Keep the first occurrence of each mode, in request order.
        return list(dict.fromkeys(modes))


class Placement(BaseModel):
    order: int
    box_id: int
    x: float
    y: float
    z: float
    w: float
    l: float
    h: float
    rot: Literal[0, 1]


class Metrics(BaseModel):
    fill: float
    height: float
    support_min: float
    com_offset: float
    stability_score: int = Field(ge=0, le=100, description="0..100, from support_min and com_offset")


class Plan(BaseModel):
    mode: PlanMode
    placements: List[Placement]
    unplaced_box_ids: List[int]
    metrics: Metrics
    pallet_full: bool


class PlanResponse(BaseModel):
    load_job_id: int
    plans: List[Plan]


class ErrorBody(BaseModel):
    code: str
    message: str
    details: Optional[dict[str, Any]] = None


class ErrorResponse(BaseModel):
    error: ErrorBody


class Health(BaseModel):
    status: Literal["UP"] = "UP"
    model_loaded: bool
