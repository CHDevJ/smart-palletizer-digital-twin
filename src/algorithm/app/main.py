"""Algorithm server (internal, called only by Spring). Spec: openapi-algorithm.yaml."""
from __future__ import annotations

import logging
import os
import threading
import time
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from .pct_planner import PctPlanner
from .planner import make_plans
from .schemas import ErrorResponse, Health, PlanRequest, PlanResponse

log = logging.getLogger("algorithm")

# PCT model status: "loading" -> "ready", or "unavailable" (heuristic only).
STATUS_LOADING, STATUS_READY, STATUS_UNAVAILABLE = "loading", "ready", "unavailable"


def _load_pct(app: FastAPI) -> None:
    planner = PctPlanner()
    try:
        planner.load()
    except Exception:  # missing torch, submodule or model file
        log.exception("PCT model could not be loaded; serving heuristic plans only")
        app.state.pct, app.state.pct_status = None, STATUS_UNAVAILABLE
        return
    app.state.pct, app.state.pct_status = planner, STATUS_READY


@asynccontextmanager
async def lifespan(app: FastAPI):
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    # ALGO_PLANNER=heuristic skips PCT entirely (e.g. machines without torch).
    if os.getenv("ALGO_PLANNER", "pct").lower() != "heuristic":
        app.state.pct_status = STATUS_LOADING
        threading.Thread(target=_load_pct, args=(app,), daemon=True).start()
    yield


app = FastAPI(title="적재 알고리즘 서버 API (FastAPI, 내부)", version="0.2.0-draft", lifespan=lifespan)
app.state.pct = None
app.state.pct_status = STATUS_UNAVAILABLE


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
    return Health(model_loaded=app.state.pct_status == STATUS_READY)


@app.post(
    "/plan",
    response_model=PlanResponse,
    tags=["plan"],
    responses={400: {"model": ErrorResponse}, 422: {"model": ErrorResponse}, 503: {"model": ErrorResponse}},
)
def plan(req: PlanRequest) -> PlanResponse:
    if app.state.pct_status == STATUS_LOADING:
        raise ApiError(503, "MODEL_NOT_READY", "모델을 불러오는 중입니다.")

    t0 = time.perf_counter()
    plans, sources = make_plans(req.boxes, req.pallet, req.modes, pct=app.state.pct, seed=req.load_job_id,
                                fixed=req.fixed)
    if all(not p.placements for p in plans):
        raise ApiError(
            422,
            "PLAN_INFEASIBLE",
            "어떤 상자도 팔레트에 놓을 수 없습니다.",
            {"box_ids": [b.box_id for b in req.boxes]},
        )

    log.info(
        "load_job_id=%s boxes=%d %.2fs %s",
        req.load_job_id,
        len(req.boxes),
        time.perf_counter() - t0,
        " ".join(f"{p.mode.value}:{sources[p.mode]}:fill={p.metrics.fill},unplaced={len(p.unplaced_box_ids)}"
                 for p in plans),
    )
    return PlanResponse(load_job_id=req.load_job_id, plans=plans)
