"""Application factory."""

import time
from collections.abc import AsyncIterator, Callable
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request
from fastapi.encoders import jsonable_encoder
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse

from app.abuse import BodyLimitMiddleware, RateLimitMiddleware
from app.api import demo_router, router
from app.config import Settings
from app.service import VerifierService
from app.store import Store


def create_app(settings: Settings | None = None, clock: Callable[[], float] = time.time) -> FastAPI:
    settings = settings or Settings()

    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        app.state.service = VerifierService(Store(settings.db_path), settings, clock)
        yield

    app = FastAPI(title="VIXION Backend Verifier", version="1.0.0", lifespan=lifespan)
    # Added before CORS so that 413/429 rejections still carry CORS headers and the console can read them.
    app.add_middleware(RateLimitMiddleware, limit=settings.rate_limit_requests, window_seconds=settings.rate_limit_window_seconds, clock=clock)
    app.add_middleware(BodyLimitMiddleware, max_bytes=settings.max_body_bytes)
    app.add_middleware(
        CORSMiddleware,
        allow_origins=settings.cors_origins,
        allow_methods=["GET", "POST"],
        allow_headers=["Content-Type"],
    )

    @app.exception_handler(RequestValidationError)
    async def malformed_request(_: Request, exc: RequestValidationError) -> JSONResponse:
        # FastAPI's usual 422 body plus a stable machine-readable reason.
        return JSONResponse(
            {"detail": jsonable_encoder(exc.errors()), "reason": "MALFORMED_REQUEST"}, status_code=422
        )

    app.include_router(router)
    if settings.demo:
        app.include_router(demo_router)
    return app


app = create_app()
