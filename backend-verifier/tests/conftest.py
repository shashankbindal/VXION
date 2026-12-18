import pytest
from fastapi.testclient import TestClient

from app.config import Settings
from app.main import create_app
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
def client(tmp_path, clock):
    settings = Settings(db_path=tmp_path / "test.db", demo=True)
    with TestClient(create_app(settings, clock)) as test_client:
        yield test_client


@pytest.fixture
def device() -> Device:
    return Device()


def request_nonce(client: TestClient, claim_id: str = "CLM-1") -> str:
    response = client.post("/api/v1/challenge", json={"claim_id": claim_id, "order_value_inr": 2500})
    assert response.status_code == 200
    return response.json()["nonce"]
