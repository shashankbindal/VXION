"""HTTP routes."""

from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, Path, Query, Request, Response

from app.schemas import MAX_EVIDENCE_FRAMES, ChallengeRequest, ChallengeResponse, ClaimRecord, ErrorBody, VerifyRequest
from app.service import ClaimNotFoundError, TamperError, VerifierService


def get_service(request: Request) -> VerifierService:
    return request.app.state.service


Service = Annotated[VerifierService, Depends(get_service)]

router = APIRouter(prefix="/api/v1")
ABUSE_RESPONSES: dict[int | str, dict[str, object]] = {
    413: {"model": ErrorBody, "description": "Body larger than the configured limit (reason REQUEST_TOO_LARGE)."},
    429: {"model": ErrorBody, "description": "Rate limit exceeded (reason RATE_LIMITED); see Retry-After."},
}
demo_router = APIRouter(prefix="/api/v1")
ABUSE_RESPONSES: dict[int | str, dict[str, object]] = {
    413: {"model": ErrorBody, "description": "Body larger than the configured limit (reason REQUEST_TOO_LARGE)."},
    429: {"model": ErrorBody, "description": "Rate limit exceeded (reason RATE_LIMITED); see Retry-After."},
}


@router.post("/challenge", response_model=ChallengeResponse, responses=ABUSE_RESPONSES)
def challenge(body: ChallengeRequest, service: Service) -> ChallengeResponse:
    return service.issue_challenge(body)


@router.post("/verify", response_model=ClaimRecord, responses=ABUSE_RESPONSES)
def verify(body: VerifyRequest, service: Service) -> ClaimRecord:
    return service.verify(body)


@router.get("/claims", response_model=list[ClaimRecord])
def list_claims(service: Service, limit: Annotated[int, Query(ge=1, le=500)] = 100) -> list[ClaimRecord]:
    return service.list_claims(limit)


@router.get("/claims/{claim_row_id}", response_model=ClaimRecord)
def get_claim(claim_row_id: str, service: Service) -> ClaimRecord:
    try:
        return service.get(claim_row_id)
    except ClaimNotFoundError:
        raise HTTPException(404, "claim not found") from None


@router.get("/claims/{claim_row_id}/image", response_class=Response, responses={200: {"content": {"image/jpeg": {}}}})
def claim_image(claim_row_id: str, service: Service) -> Response:
    try:
        return Response(service.image(claim_row_id), media_type="image/jpeg")
    except ClaimNotFoundError:
        raise HTTPException(404, "claim not found") from None


@router.get(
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


@demo_router.post("/claims/{claim_row_id}/tamper", response_model=ClaimRecord, summary="DEMO ONLY: flip one telemetry byte and re-verify")
def tamper_claim(claim_row_id: str, service: Service) -> ClaimRecord:
    """Demo-only; mounted only when VIXION_DEMO=1. Corrupts the stored telemetry."""
    try:
        return service.tamper(claim_row_id)
    except ClaimNotFoundError:
        raise HTTPException(404, "claim not found") from None
    except TamperError as exc:
        raise HTTPException(409, str(exc)) from None
