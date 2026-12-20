import secrets

import pytest
from fastapi.testclient import TestClient

from app.auth import CSRF_HEADER, CSRF_VALUE
from app.config import Settings
from app.main import create_app
from app.schemas import Role
from tests.device import Device


class Clock:
    def __init__(self) -> None:
        self.now = 1_800_000_000.0

    def __call__(self) -> float:
        return self.now


@pytest.fixture
def clock() -> Clock:
    return Clock()


@pytest.fixture
def anon_client(tmp_path, clock):
    """Not signed in, and without the CSRF header: what a stranger's browser or script looks like."""
    settings = Settings(db_path=tmp_path / "test.db", demo=True, scrypt_n=2**4)  # cheap hashing keeps the suite fast
    with TestClient(create_app(settings, clock)) as test_client:
        yield test_client


def make_user(client: TestClient, role: Role = Role.ADMIN, email: str = "admin@example.test") -> tuple[str, str]:
    password = secrets.token_urlsafe(16)
    client.app.state.auth.create_user(email, email.split("@")[0].title(), role, password)
    return email, password


def sign_in(client: TestClient, email: str, password: str):
    return client.post(
        "/api/v1/auth/login", json={"email": email, "password": password}, headers={CSRF_HEADER: CSRF_VALUE}
    )


def sign_in_as_admin(client: TestClient) -> TestClient:
    """Signs in as a new admin; the client then sends the CSRF header like the console does."""
    email, password = make_user(client)
    assert sign_in(client, email, password).status_code == 200
    client.headers[CSRF_HEADER] = CSRF_VALUE
    return client


@pytest.fixture
def client(anon_client):
    return sign_in_as_admin(anon_client)


@pytest.fixture
def device() -> Device:
    return Device()


def request_nonce(client: TestClient, claim_id: str = "CLM-1") -> str:
    response = client.post("/api/v1/challenge", json={"claim_id": claim_id, "order_value_inr": 2500})
    assert response.status_code == 200
    return response.json()["nonce"]
