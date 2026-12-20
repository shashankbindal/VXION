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
from app.api import admin_router, auth_router, demo_router, merchant_router, router
from app.auth import CSRF_HEADER, ApiError, AuthService
from app.config import Settings
from app.service import VerifierService
from app.store import Store


def create_app(settings: Settings | None = None, clock: Callable[[], float] = time.time) -> FastAPI:
    settings = settings or Settings()

    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        store = Store(settings.db_path)
        app.state.service = VerifierService(store, settings, clock)
        app.state.auth = AuthService(store, settings, clock)
        if bootstrap_admin := settings.bootstrap_admin:
            app.state.auth.ensure_bootstrap_admin(*bootstrap_admin)
        if demo_login := settings.demo_login:
            app.state.auth.ensure_demo_user(*demo_login)
        app.state.demo_login = demo_login
        yield

    app = FastAPI(title="VIXION Backend Verifier", version="1.0.0", lifespan=lifespan)
    # Added before CORS so that 413/429 rejections still carry CORS headers and the console can read them.
    app.add_middleware(RateLimitMiddleware, limit=settings.rate_limit_requests, window_seconds=settings.rate_limit_window_seconds, clock=clock)
    app.add_middleware(BodyLimitMiddleware, max_bytes=settings.max_body_bytes)
    app.add_middleware(
        CORSMiddleware,
        allow_origins=settings.cors_origins,
        allow_credentials=True,  # the session cookie; only valid together with the explicit origins above
        allow_methods=["GET", "POST", "PATCH"],
        allow_headers=["Content-Type", CSRF_HEADER],
    )

    @app.exception_handler(ApiError)
    async def api_error(_: Request, exc: ApiError) -> JSONResponse:
        return JSONResponse({"detail": exc.detail, "reason": exc.reason}, status_code=exc.status, headers=exc.headers)

    @app.exception_handler(RequestValidationError)
    async def malformed_request(_: Request, exc: RequestValidationError) -> JSONResponse:
        # FastAPI's usual 422 body plus a stable machine-readable reason.
        return JSONResponse(
            {"detail": jsonable_encoder(exc.errors()), "reason": "MALFORMED_REQUEST"}, status_code=422
        )

    app.include_router(router)
    app.include_router(auth_router)
    app.include_router(merchant_router)
    app.include_router(admin_router)
    if settings.demo:
        app.include_router(demo_router)
    return app


app = create_app()
