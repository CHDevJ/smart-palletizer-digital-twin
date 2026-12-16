"""Algorithm server (internal, called only by Spring). Spec: openapi-algorithm.yaml."""
from __future__ import annotations

import logging

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from .packer import pack
from .schemas import ErrorResponse, Health, PlanRequest, PlanResponse

log = logging.getLogger("algorithm")

app = FastAPI(title="적재 알고리즘 서버 API (FastAPI, 내부)", version="0.2.0-draft")

# Heuristic packer needs no model. Becomes False while the PCT model loads.
app.state.model_loaded = True


class ApiError(Exception):
    def __init__(self, status: int, code: str, message: str, details: dict | None = None):
        self.status, self.code, self.message, self.details = status, code, message, details


def _error(status: int, code: str, message: str, details: dict | None = None) -> JSONResponse:
    body = {"error": {"code": code, "message": message}}
    if details is not None:
        body["error"]["details"] = details
    return JSONResponse(status_code=status, content=body)


@app.exception_handler(ApiError)
async def _api_error(_: Request, exc: ApiError) -> JSONResponse:
    return _error(exc.status, exc.code, exc.message, exc.details)


@app.exception_handler(RequestValidationError)
async def _validation_error(_: Request, exc: RequestValidationError) -> JSONResponse:
    # Spec: FastAPI's default 422 detail array becomes 400 VALIDATION_ERROR.
    errors = [
        {"loc": [str(p) for p in e.get("loc", ())], "msg": e.get("msg", ""), "type": e.get("type", "")}
        for e in exc.errors()
    ]
    return _error(400, "VALIDATION_ERROR", "입력 형식이 올바르지 않습니다.", {"errors": errors})


@app.get("/health", response_model=Health, tags=["system"])
def health() -> Health:
    return Health(model_loaded=bool(app.state.model_loaded))


@app.post(
    "/plan",
    response_model=PlanResponse,
    tags=["plan"],
    responses={400: {"model": ErrorResponse}, 422: {"model": ErrorResponse}, 503: {"model": ErrorResponse}},
)
def plan(req: PlanRequest) -> PlanResponse:
    if not app.state.model_loaded:
        raise ApiError(503, "MODEL_NOT_READY", "모델을 불러오는 중입니다.")

    plans = [pack(req.boxes, req.pallet, mode) for mode in req.modes]
    if all(not p.placements for p in plans):
        raise ApiError(
            422,
            "PLAN_INFEASIBLE",
            "어떤 상자도 팔레트에 놓을 수 없습니다.",
            {"box_ids": [b.box_id for b in req.boxes]},
        )

    log.info(
        "load_job_id=%s boxes=%d %s",
        req.load_job_id,
        len(req.boxes),
        " ".join(f"{p.mode.value}:fill={p.metrics.fill},unplaced={len(p.unplaced_box_ids)}" for p in plans),
    )
    return PlanResponse(load_job_id=req.load_job_id, plans=plans)
