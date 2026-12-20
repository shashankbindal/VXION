"""HTTP routes.

Device routes (`/challenge`, `/verify`) are open by design: the nonce, the signature and the attestation protect them.
Every merchant-facing route requires a signed-in user; state-changing ones also require the CSRF header (see auth.py).
"""

from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, Path, Query, Request, Response

from app.auth import (
    SESSION_COOKIE,
    AdminUser,
    ApiError,
    AuthService,
    CurrentUser,
    UserError,
    admin_user,
    check_csrf,
    current_user,
    get_auth,
)
from app.schemas import (
    MAX_EVIDENCE_FRAMES,
    AuthErrorBody,
    ChallengeRequest,
    ChallengeResponse,
    ClaimRecord,
    CreateUserRequest,
    DemoLogin,
    ErrorBody,
    LoginRequest,
    ReviewRecord,
    ReviewRequest,
    UpdateUserRequest,
    UserRecord,
    VerifyRequest,
)
from app.service import ClaimNotFoundError, TamperError, VerifierService


def get_service(request: Request) -> VerifierService:
    return request.app.state.service


Service = Annotated[VerifierService, Depends(get_service)]
Auth = Annotated[AuthService, Depends(get_auth)]

ABUSE_RESPONSES: dict[int | str, dict[str, object]] = {
    413: {"model": ErrorBody, "description": "Body larger than the configured limit (reason REQUEST_TOO_LARGE)."},
    429: {"model": ErrorBody, "description": "Rate limit exceeded (reason RATE_LIMITED); see Retry-After."},
}
AUTH_RESPONSES: dict[int | str, dict[str, object]] = {
    401: {"model": AuthErrorBody, "description": "No valid session (reason NOT_AUTHENTICATED)."},
    403: {"model": AuthErrorBody, "description": "Role not allowed (FORBIDDEN) or missing CSRF header / JSON type (CSRF_REJECTED)."},
}

router = APIRouter(prefix="/api/v1")  # device-facing, unauthenticated by design
auth_router = APIRouter(prefix="/api/v1/auth", tags=["auth"])
merchant_router = APIRouter(prefix="/api/v1", dependencies=[Depends(current_user)], responses=AUTH_RESPONSES)
admin_router = APIRouter(prefix="/api/v1", dependencies=[Depends(admin_user)], tags=["users"], responses=AUTH_RESPONSES)
demo_router = APIRouter(prefix="/api/v1", dependencies=[Depends(current_user)], responses=AUTH_RESPONSES)  # mounted only in demo mode


@router.post("/challenge", response_model=ChallengeResponse, responses=ABUSE_RESPONSES)
def challenge(body: ChallengeRequest, service: Service) -> ChallengeResponse:
    return service.issue_challenge(body)


@router.post("/verify", response_model=ClaimRecord, responses=ABUSE_RESPONSES)
def verify(body: VerifyRequest, service: Service) -> ClaimRecord:
    return service.verify(body)


# --- sign-in ---


@auth_router.post(
    "/login",
    response_model=UserRecord,
    responses={
        401: {"model": AuthErrorBody, "description": "Wrong email or password (reason INVALID_CREDENTIALS, deliberately generic)."},
        403: AUTH_RESPONSES[403],
        429: {"model": AuthErrorBody, "description": "Too many failed attempts (reason RATE_LIMITED); see Retry-After."},
    },
    summary="Sign in; sets the HttpOnly session cookie",
)
def login(body: LoginRequest, request: Request, response: Response, auth: Auth) -> UserRecord:
    check_csrf(request)
    ip = request.client.host if request.client else "unknown"
    token, user = auth.login(body.email, body.password, ip, request.headers.get("user-agent", ""))
    response.set_cookie(
        SESSION_COOKIE, token, max_age=auth.session_ttl, httponly=True, samesite="lax", secure=request.url.scheme == "https", path="/"
    )
    return user.record()


@auth_router.post("/logout", status_code=204, responses={403: AUTH_RESPONSES[403]}, summary="End the session and clear the cookie")
def logout(request: Request, auth: Auth) -> Response:
    check_csrf(request)
    auth.logout(request.cookies.get(SESSION_COOKIE))
    response = Response(status_code=204)
    response.delete_cookie(SESSION_COOKIE, path="/", httponly=True, samesite="lax", secure=request.url.scheme == "https")
    return response


@auth_router.get(
    "/demo",
    response_model=DemoLogin,
    responses={404: {"description": "Not in demo mode, or no demo account configured."}},
    summary="DEMO ONLY: the public demo reviewer's credentials (404 unless VIXION_DEMO=1 and the demo account is configured)",
)
def demo_login(request: Request) -> DemoLogin:
    login = request.app.state.demo_login
    if login is None:
        raise HTTPException(404, "not found")
    return DemoLogin(
        email=login[0], password=login[1],
        note="Demo workspace for evaluation. This account can review claims but not manage users. Do not enter real customer data.",
    )


@auth_router.get("/me", response_model=UserRecord, responses={401: AUTH_RESPONSES[401]}, summary="The signed-in user")
def me(user: CurrentUser) -> UserRecord:
    return user.record()


# --- team (admin) ---


@admin_router.get("/users", response_model=list[UserRecord])
def list_users(auth: Auth) -> list[UserRecord]:
    return [u.record() for u in auth.list_users()]


@admin_router.post("/users", response_model=UserRecord, status_code=201, responses={409: {"model": AuthErrorBody}})
def create_user(body: CreateUserRequest, auth: Auth) -> UserRecord:
    try:
        return auth.create_user(body.email, body.display_name, body.role, body.password).record()
    except UserError as exc:
        raise ApiError(409, "CONFLICT", str(exc)) from None


@admin_router.patch(
    "/users/{user_id}",
    response_model=UserRecord,
    responses={409: {"model": AuthErrorBody}},
    summary="Deactivate or reactivate a user, and/or reset their password (ends their sessions)",
)
def update_user(user_id: str, body: UpdateUserRequest, acting: AdminUser, auth: Auth) -> UserRecord:
    if body.active is None and body.password is None:
        raise HTTPException(422, "send active and/or password")
    try:
        user = auth.get_user(user_id)
        if body.active is not None:
            user = auth.set_active(user_id, body.active, acting)
        if body.password is not None and user is not None:
            user = auth.reset_password(user_id, body.password, acting)
    except UserError as exc:
        raise ApiError(409, "CONFLICT", str(exc)) from None
    if user is None:
        raise HTTPException(404, "user not found")
    return user.record()


# --- claims ---


@merchant_router.get("/claims", response_model=list[ClaimRecord])
def list_claims(service: Service, limit: Annotated[int, Query(ge=1, le=500)] = 100) -> list[ClaimRecord]:
    return service.list_claims(limit)


@merchant_router.get("/claims/{claim_row_id}", response_model=ClaimRecord)
def get_claim(claim_row_id: str, service: Service) -> ClaimRecord:
    try:
        return service.get(claim_row_id)
    except ClaimNotFoundError:
        raise HTTPException(404, "claim not found") from None


@merchant_router.get("/claims/{claim_row_id}/image", response_class=Response, responses={200: {"content": {"image/jpeg": {}}}})
def claim_image(claim_row_id: str, service: Service) -> Response:
    try:
        return Response(service.image(claim_row_id), media_type="image/jpeg")
    except ClaimNotFoundError:
        raise HTTPException(404, "claim not found") from None


@merchant_router.get(
    "/claims/{claim_row_id}/frames/{n}",
    response_class=Response,
    responses={200: {"content": {"image/jpeg": {}}}},
    summary="An extra evidence frame (1-based) whose bytes matched the signed hash",
)
def claim_frame(claim_row_id: str, n: Annotated[int, Path(ge=1, le=MAX_EVIDENCE_FRAMES)], service: Service) -> Response:
    try:
        return Response(service.frame(claim_row_id, n), media_type="image/jpeg")
    except ClaimNotFoundError:
        raise HTTPException(404, "frame not found") from None


@merchant_router.post(
    "/claims/{claim_row_id}/reviews",
    response_model=ReviewRecord,
    status_code=201,
    summary="Record the human reviewer's decision (append-only audit trail)",
)
def add_review(claim_row_id: str, body: ReviewRequest, user: CurrentUser, service: Service) -> ReviewRecord:
    try:
        return service.add_review(claim_row_id, user.id, body)
    except ClaimNotFoundError:
        raise HTTPException(404, "claim not found") from None


@merchant_router.get("/claims/{claim_row_id}/reviews", response_model=list[ReviewRecord], summary="Audit trail, newest first")
def list_reviews(claim_row_id: str, service: Service) -> list[ReviewRecord]:
    try:
        return service.reviews(claim_row_id)
    except ClaimNotFoundError:
        raise HTTPException(404, "claim not found") from None


@demo_router.post("/claims/{claim_row_id}/tamper", response_model=ClaimRecord, summary="DEMO ONLY, any signed-in user: flip one telemetry byte and re-verify")
def tamper_claim(claim_row_id: str, service: Service) -> ClaimRecord:
    """Demo-only; mounted only when VIXION_DEMO=1. Corrupts the stored telemetry."""
    try:
        return service.tamper(claim_row_id)
    except ClaimNotFoundError:
        raise HTTPException(404, "claim not found") from None
    except TamperError as exc:
        raise HTTPException(409, str(exc)) from None
