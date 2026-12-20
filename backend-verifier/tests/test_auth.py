"""Merchant sign-in, roles, CSRF guard, user management and the review audit trail."""

import secrets
import sqlite3

import pytest
from fastapi.testclient import TestClient

from app.auth import CSRF_HEADER, CSRF_VALUE, SESSION_COOKIE, hash_password, token_hash, verify_password
from app.config import Settings
from app.schemas import Role
from app.main import create_app
from tests.conftest import make_user, request_nonce, sign_in, sign_in_as_admin
from tests.device import Device

CSRF = {CSRF_HEADER: CSRF_VALUE}
NEW_PASSWORD = "correct-horse-battery"


def make_reviewer(admin: TestClient, email: str = "rita@example.test") -> tuple[str, str]:
    password = secrets.token_urlsafe(16)
    response = admin.post("/api/v1/users", json={"email": email, "display_name": "Rita", "role": "reviewer", "password": password})
    assert response.status_code == 201, response.text
    return email, password


@pytest.fixture
def reviewer(client):
    """A second browser signed in as a reviewer of the same app."""
    email, password = make_reviewer(client)
    other = TestClient(client.app)
    assert sign_in(other, email, password).status_code == 200
    other.headers.update(CSRF)
    return other


def claim_id(client, device: Device) -> str:
    nonce = request_nonce(client)
    response = client.post("/api/v1/verify", json=device.submission("CLM-1", nonce))
    assert response.status_code == 200
    return response.json()["id"]


# --- hashing ---


def test_password_hash_is_salted_and_verifies():
    first, second = hash_password("a-long-enough-password", 2**4), hash_password("a-long-enough-password", 2**4)
    assert first != second  # per-user salt
    assert first.startswith("scrypt$16$8$1$")
    assert verify_password("a-long-enough-password", first)
    assert not verify_password("a-long-enough-passwore", first)
    assert not verify_password("anything", "not-a-hash")


def test_stored_values_are_hashes_not_secrets(client, tmp_path):
    token = client.cookies.get(SESSION_COOKIE)
    with sqlite3.connect(tmp_path / "test.db") as db:
        assert db.execute("SELECT COUNT(*) FROM sessions WHERE token_hash = ?", (token_hash(token),)).fetchone()[0] == 1
        assert db.execute("SELECT COUNT(*) FROM sessions WHERE token_hash = ?", (token,)).fetchone()[0] == 0
        assert not any("password" in str(v).lower() for v in db.execute("SELECT email, display_name FROM users").fetchone())


# --- login / logout ---


def test_login_sets_an_httponly_lax_cookie_and_me_works(anon_client):
    email, password = make_user(anon_client)
    response = sign_in(anon_client, email, password)
    assert response.status_code == 200
    assert response.json()["email"] == email and response.json()["role"] == "admin" and "password" not in response.text
    cookie = response.headers["set-cookie"].lower()
    assert "httponly" in cookie and "samesite=lax" in cookie and "max-age=28800" in cookie and "secure" not in cookie
    assert anon_client.get("/api/v1/auth/me").json()["email"] == email


def test_cookie_is_secure_over_https(tmp_path, clock):
    app = create_app(Settings(db_path=tmp_path / "s.db", scrypt_n=2**4), clock)
    with TestClient(app, base_url="https://testserver") as secure:
        email, password = make_user(secure)
        assert "secure" in sign_in(secure, email, password).headers["set-cookie"].lower()


def test_login_failures_are_generic_and_do_not_enumerate_users(anon_client):
    email, _ = make_user(anon_client)
    wrong_password = sign_in(anon_client, email, "not-the-password")
    unknown_user = sign_in(anon_client, "nobody@example.test", "not-the-password")
    assert wrong_password.status_code == unknown_user.status_code == 401
    assert wrong_password.json() == unknown_user.json() == {"detail": "Invalid email or password", "reason": "INVALID_CREDENTIALS"}


def test_email_is_case_insensitive(anon_client):
    email, password = make_user(anon_client, email="Owner@Example.Test")
    assert sign_in(anon_client, email.upper(), password).status_code == 200


def test_login_requires_the_csrf_header(anon_client):
    email, password = make_user(anon_client)
    response = anon_client.post("/api/v1/auth/login", json={"email": email, "password": password})
    assert response.status_code == 403 and response.json()["reason"] == "CSRF_REJECTED"


def test_login_is_throttled_per_email_with_backoff_and_a_success_resets_nothing_for_others(anon_client, clock):
    email, password = make_user(anon_client)
    for _ in range(5):
        assert sign_in(anon_client, email, "wrong-password").status_code == 401
    blocked = sign_in(anon_client, email, password)  # even the right password is refused while blocked
    assert blocked.status_code == 429 and blocked.json()["reason"] == "RATE_LIMITED"
    assert 1 <= int(blocked.headers["retry-after"]) <= 31
    clock.now += 31
    assert sign_in(anon_client, email, "wrong-password").status_code == 401  # 6th failure: backoff doubles to 60 s
    assert sign_in(anon_client, email, password).status_code == 429
    clock.now += 61
    assert sign_in(anon_client, email, password).status_code == 200


def test_login_is_throttled_per_ip_across_emails(tmp_path, clock):
    app = create_app(Settings(db_path=tmp_path / "t.db", scrypt_n=2**4, login_max_failures_per_ip=3, rate_limit_requests=0), clock)
    with TestClient(app) as stranger:
        statuses = [sign_in(stranger, f"user{i}@example.test", "wrong-password").status_code for i in range(5)]
    assert statuses == [401, 401, 401, 429, 429]


def test_sessions_expire_after_eight_hours(client, clock):
    assert client.get("/api/v1/auth/me").status_code == 200
    clock.now += 8 * 3600 - 1
    assert client.get("/api/v1/auth/me").status_code == 200
    clock.now += 2
    expired = client.get("/api/v1/auth/me")
    assert expired.status_code == 401 and expired.json()["reason"] == "NOT_AUTHENTICATED"


def test_logout_invalidates_the_session_server_side(client):
    stolen = client.cookies.get(SESSION_COOKIE)
    assert client.post("/api/v1/auth/logout").status_code == 204
    assert client.get("/api/v1/auth/me").status_code == 401
    replay = TestClient(client.app, cookies={SESSION_COOKIE: stolen})
    assert replay.get("/api/v1/auth/me").status_code == 401


# --- protection and CSRF ---

MERCHANT_GETS = ["/api/v1/claims", "/api/v1/claims/x", "/api/v1/claims/x/image", "/api/v1/claims/x/frames/1", "/api/v1/claims/x/reviews", "/api/v1/users", "/api/v1/auth/me"]


@pytest.mark.parametrize("path", MERCHANT_GETS)
def test_merchant_routes_need_a_session(anon_client, path):
    response = anon_client.get(path)
    assert response.status_code == 401 and response.json()["reason"] == "NOT_AUTHENTICATED"


def test_state_changing_merchant_routes_need_a_session(anon_client):
    for path, body in [("/api/v1/claims/x/reviews", {"decision": "ESCALATE"}), ("/api/v1/users", {}), ("/api/v1/claims/x/tamper", None)]:
        assert anon_client.post(path, json=body, headers=CSRF).status_code == 401


def test_device_routes_stay_open_without_a_session(anon_client, device):
    nonce = request_nonce(anon_client)
    response = anon_client.post("/api/v1/verify", json=device.submission("CLM-1", nonce))
    assert response.status_code == 200 and response.json()["verified"] is True


def test_csrf_header_is_required_for_state_changes(client):
    del client.headers[CSRF_HEADER]
    response = client.post("/api/v1/claims/x/reviews", json={"decision": "ESCALATE"})
    assert response.status_code == 403 and response.json()["reason"] == "CSRF_REJECTED"
    assert client.get("/api/v1/claims").status_code == 200  # reads do not need it


def test_json_content_type_is_required_for_state_changes(client):
    response = client.post("/api/v1/claims/x/reviews", content='{"decision":"ESCALATE"}', headers={"content-type": "text/plain"})
    assert response.status_code == 403 and response.json()["reason"] == "CSRF_REJECTED"


def test_cors_allows_credentials_for_the_configured_origin_only(client):
    ok = client.options(
        "/api/v1/auth/login",
        headers={"origin": "http://localhost:3000", "access-control-request-method": "POST", "access-control-request-headers": "content-type,x-requested-with"},
    )
    assert ok.headers["access-control-allow-origin"] == "http://localhost:3000"
    assert ok.headers["access-control-allow-credentials"] == "true"
    assert "x-requested-with" in ok.headers["access-control-allow-headers"].lower()
    other = client.options("/api/v1/auth/login", headers={"origin": "http://evil.example", "access-control-request-method": "POST"})
    assert "access-control-allow-origin" not in other.headers


# --- roles and team management ---


def test_reviewer_cannot_manage_users(client, reviewer, device):
    cid = claim_id(client, device)
    assert reviewer.get("/api/v1/users").status_code == 403
    assert reviewer.post("/api/v1/users", json={"email": "x@example.test", "display_name": "X", "role": "admin", "password": NEW_PASSWORD}).status_code == 403
    assert reviewer.patch("/api/v1/users/anything", json={"active": False}).json()["reason"] == "FORBIDDEN"
    assert reviewer.get(f"/api/v1/claims/{cid}").status_code == 200  # but reading claims is allowed


def test_admin_creates_and_lists_users_without_exposing_hashes(client):
    created = client.post("/api/v1/users", json={"email": "Rita@Example.Test", "display_name": " Rita ", "role": "reviewer", "password": NEW_PASSWORD})
    assert created.status_code == 201
    assert created.json()["email"] == "rita@example.test" and created.json()["display_name"] == "Rita" and created.json()["active"] is True
    listing = client.get("/api/v1/users")
    assert [u["role"] for u in listing.json()] == ["admin", "reviewer"]
    assert "hash" not in listing.text and NEW_PASSWORD not in listing.text


def test_user_creation_validates_password_email_and_duplicates(client):
    base = {"email": "a@example.test", "display_name": "A", "role": "reviewer", "password": NEW_PASSWORD}
    assert client.post("/api/v1/users", json={**base, "password": "short"}).status_code == 422
    assert client.post("/api/v1/users", json={**base, "email": "not-an-email"}).status_code == 422
    assert client.post("/api/v1/users", json={**base, "role": "owner"}).status_code == 422
    assert client.post("/api/v1/users", json=base).status_code == 201
    duplicate = client.post("/api/v1/users", json={**base, "email": "A@example.test"})
    assert duplicate.status_code == 409 and duplicate.json()["reason"] == "CONFLICT"


def test_deactivation_ends_sessions_and_blocks_login(client, reviewer):
    rita = next(u for u in client.get("/api/v1/users").json() if u["role"] == "reviewer")
    assert client.patch(f"/api/v1/users/{rita['id']}", json={"active": False}).json()["active"] is False
    assert reviewer.get("/api/v1/auth/me").status_code == 401
    assert sign_in(reviewer, rita["email"], "whatever-password").status_code == 401
    assert client.patch(f"/api/v1/users/{rita['id']}", json={"active": True}).json()["active"] is True


def test_password_reset_ends_sessions_and_changes_the_password(client, reviewer):
    rita = next(u for u in client.get("/api/v1/users").json() if u["role"] == "reviewer")
    assert client.patch(f"/api/v1/users/{rita['id']}", json={"password": NEW_PASSWORD}).status_code == 200
    assert reviewer.get("/api/v1/auth/me").status_code == 401
    assert sign_in(reviewer, rita["email"], NEW_PASSWORD).status_code == 200
    assert client.patch(f"/api/v1/users/{rita['id']}", json={"password": "short"}).status_code == 422


def test_admin_cannot_lock_the_team_out(client):
    me = client.get("/api/v1/auth/me").json()
    refused = client.patch(f"/api/v1/users/{me['id']}", json={"active": False})
    assert refused.status_code == 409 and client.get("/api/v1/auth/me").status_code == 200
    assert client.patch("/api/v1/users/missing", json={"active": False}).status_code == 404
    assert client.patch(f"/api/v1/users/{me['id']}", json={}).status_code == 422


# --- reviews ---


def test_review_flow_sets_status_and_keeps_the_audit_trail(client, reviewer, device, clock):
    cid = claim_id(client, device)
    assert client.get(f"/api/v1/claims/{cid}").json()["review_status"] == "NEW"
    assert client.get(f"/api/v1/claims/{cid}").json()["latest_review"] is None

    first = client.post(f"/api/v1/claims/{cid}/reviews", json={"decision": "STANDARD_REVIEW", "note": "  needs a second look "})
    assert first.status_code == 201 and first.json()["note"] == "needs a second look" and first.json()["reviewer_name"] == "Admin"
    assert client.get(f"/api/v1/claims/{cid}").json()["review_status"] == "IN_REVIEW"

    clock.now += 60
    second = reviewer.post(f"/api/v1/claims/{cid}/reviews", json={"decision": "PROCEED_ORDINARY_CHECKS"})
    assert second.status_code == 201 and second.json()["reviewer_name"] == "Rita"

    trail = client.get(f"/api/v1/claims/{cid}/reviews").json()
    assert [r["decision"] for r in trail] == ["PROCEED_ORDINARY_CHECKS", "STANDARD_REVIEW"]  # newest first
    record = client.get(f"/api/v1/claims/{cid}").json()
    assert record["review_status"] == "DECIDED" and record["latest_review"]["id"] == second.json()["id"]
    assert record["verdict"] == "CAPTURE_CHECKS_PASSED"  # a human decision never rewrites the verdict
    assert [c["review_status"] for c in client.get("/api/v1/claims").json()] == ["DECIDED"]


@pytest.mark.parametrize("decision,status", [("REQUEST_RETRY", "DECIDED"), ("ESCALATE", "IN_REVIEW")])
def test_decisions_map_to_review_status(client, device, decision, status):
    cid = claim_id(client, device)
    client.post(f"/api/v1/claims/{cid}/reviews", json={"decision": decision})
    assert client.get(f"/api/v1/claims/{cid}").json()["review_status"] == status


def test_review_validation(client, device):
    cid = claim_id(client, device)
    url = f"/api/v1/claims/{cid}/reviews"
    assert client.post(url, json={"decision": "APPROVED"}).status_code == 422
    assert client.post(url, json={"decision": "ESCALATE", "note": "x" * 501}).status_code == 422
    assert client.post(url, json={"decision": "ESCALATE", "note": "x" * 500}).status_code == 201
    assert client.post("/api/v1/claims/missing/reviews", json={"decision": "ESCALATE"}).status_code == 404
    assert client.get("/api/v1/claims/missing/reviews").status_code == 404


def test_review_trail_is_append_only_in_the_database(client, device, tmp_path):
    cid = claim_id(client, device)
    client.post(f"/api/v1/claims/{cid}/reviews", json={"decision": "ESCALATE"})
    with sqlite3.connect(tmp_path / "test.db") as db:
        with pytest.raises(sqlite3.DatabaseError, match="append-only"):
            db.execute("UPDATE review_decisions SET decision = 'REQUEST_RETRY'")
        with pytest.raises(sqlite3.DatabaseError, match="append-only"):
            db.execute("DELETE FROM review_decisions")


def test_a_database_from_before_sign_in_upgrades_in_place(tmp_path, clock):
    path = tmp_path / "old.db"
    with sqlite3.connect(path) as db:
        db.execute("CREATE TABLE challenges (nonce TEXT PRIMARY KEY, claim_id TEXT NOT NULL, order_value_inr INTEGER NOT NULL, expires_at REAL NOT NULL, used INTEGER NOT NULL DEFAULT 0)")
    with TestClient(create_app(Settings(db_path=path, scrypt_n=2**4), clock)) as upgraded:
        assert sign_in_as_admin(upgraded).get("/api/v1/claims").json() == []


def test_bootstrap_admin_is_created_from_startup_settings_only_when_no_admin_exists(tmp_path, clock):
    path = tmp_path / "bootstrap.db"
    seed_settings = Settings(
        db_path=path,
        scrypt_n=2**4,
        bootstrap_admin_email="owner@example.test",
        bootstrap_admin_password=NEW_PASSWORD,
    )
    with TestClient(create_app(seed_settings, clock)) as browser:
        assert sign_in(browser, "owner@example.test", NEW_PASSWORD).status_code == 200
        assert browser.app.state.auth.list_users()[0].role is Role.ADMIN

    replacement_settings = Settings(
        db_path=path,
        scrypt_n=2**4,
        bootstrap_admin_email="owner@example.test",
        bootstrap_admin_password="another-strong-password",
    )
    with TestClient(create_app(replacement_settings, clock)) as browser:
        assert sign_in(browser, "owner@example.test", NEW_PASSWORD).status_code == 200
        assert sign_in(browser, "owner@example.test", "another-strong-password").status_code == 401
        assert len(browser.app.state.auth.list_users()) == 1


def test_bootstrap_admin_can_be_added_after_demo_reviewer_without_resetting_either(tmp_path, clock):
    path = tmp_path / "demo-and-admin.db"
    with TestClient(create_app(Settings(
        db_path=path,
        demo=True,
        demo_login_email=DEMO_EMAIL,
        demo_login_password=NEW_PASSWORD,
        scrypt_n=2**4,
    ), clock)):
        pass

    with TestClient(create_app(Settings(
        db_path=path,
        demo=True,
        demo_login_email=DEMO_EMAIL,
        demo_login_password=NEW_PASSWORD,
        bootstrap_admin_email="owner@example.test",
        bootstrap_admin_password="another-strong-password",
        scrypt_n=2**4,
    ), clock)) as browser:
        assert sign_in(browser, "owner@example.test", "another-strong-password").status_code == 200
        assert sign_in(browser, DEMO_EMAIL, NEW_PASSWORD).status_code == 200
        assert {user.role for user in browser.app.state.auth.list_users()} == {Role.ADMIN, Role.REVIEWER}


def test_bootstrap_admin_requires_both_credentials(tmp_path, clock):
    app = create_app(
        Settings(db_path=tmp_path / "incomplete.db", bootstrap_admin_email="owner@example.test"),
        clock,
    )
    with pytest.raises(ValueError, match="must both be set"), TestClient(app):
        pass


# --- first-run CLI ---


def test_bootstrap_creates_one_admin_with_a_random_password_in_a_file(tmp_path, monkeypatch, capsys):
    from app import users

    monkeypatch.setenv("VIXION_DB_PATH", str(tmp_path / "cli.db"))
    monkeypatch.setenv("VIXION_SCRYPT_N", "16")
    out = tmp_path / "login.txt"
    assert users.main(["bootstrap", "--out", str(out)]) == 0
    email, password = (line.split(": ", 1)[1] for line in out.read_text(encoding="utf-8").splitlines())
    assert email == "admin@vixion.local" and len(password) >= 10
    assert password not in capsys.readouterr().out  # never echoed

    out.unlink()
    assert users.main(["bootstrap", "--out", str(out)]) == 0  # users exist: nothing happens
    assert not out.exists()

    app = create_app(Settings(db_path=tmp_path / "cli.db", scrypt_n=16))
    with TestClient(app) as browser:
        assert sign_in(browser, email, password).status_code == 200


def test_create_command_reads_the_password_from_the_environment(tmp_path, monkeypatch):
    from app import users

    monkeypatch.setenv("VIXION_DB_PATH", str(tmp_path / "cli.db"))
    monkeypatch.setenv("VIXION_SCRYPT_N", "16")
    monkeypatch.setenv(users.PASSWORD_ENV, NEW_PASSWORD)
    assert users.main(["create", "--email", "o@example.test", "--name", "Owner", "--role", "admin"]) == 0
    assert users.main(["create", "--email", "o@example.test", "--name", "Owner", "--role", "admin"]) == 1  # duplicate
    monkeypatch.setenv(users.PASSWORD_ENV, "short")
    assert users.main(["create", "--email", "p@example.test", "--name", "P"]) == 1


# --- demo account (demo mode only) ---

DEMO_EMAIL = "demo@vixion.local"


def demo_app(tmp_path, clock, **overrides):
    settings = dict(db_path=tmp_path / "d.db", demo=True, scrypt_n=2**4, demo_login_email=DEMO_EMAIL, demo_login_password=NEW_PASSWORD)
    return create_app(Settings(**{**settings, **overrides}), clock)


def test_demo_endpoint_returns_credentials_only_in_demo_mode_with_env_set(tmp_path, clock):
    with TestClient(demo_app(tmp_path, clock)) as browser:
        response = browser.get("/api/v1/auth/demo")  # no session, no CSRF header
        assert response.status_code == 200
        assert response.json()["email"] == DEMO_EMAIL and response.json()["password"] == NEW_PASSWORD
        assert response.json()["note"] and "set-cookie" not in response.headers
    for name, overrides in {
        "demo off": {"demo": False},
        "no email": {"demo_login_email": None},
        "no password": {"demo_login_password": None},
    }.items():
        with TestClient(demo_app(tmp_path, clock, **overrides)) as other:
            assert other.get("/api/v1/auth/demo").status_code == 404, name
    with TestClient(create_app(Settings(db_path=tmp_path / "e.db", scrypt_n=2**4), clock)) as plain:
        assert plain.get("/api/v1/auth/demo").status_code == 404


def test_demo_account_signs_in_as_a_reviewer_without_admin_rights(tmp_path, clock, device):
    with TestClient(demo_app(tmp_path, clock)) as browser:
        assert sign_in(browser, DEMO_EMAIL, NEW_PASSWORD).json()["role"] == "reviewer"
        browser.headers.update(CSRF)
        assert browser.get("/api/v1/users").status_code == 403
        body = {"email": "x@example.test", "display_name": "X", "role": "admin", "password": NEW_PASSWORD}
        assert browser.post("/api/v1/users", json=body).status_code == 403
        assert browser.get("/api/v1/claims").status_code == 200


def test_demo_user_is_refreshed_on_every_start(tmp_path, clock):
    with TestClient(demo_app(tmp_path, clock, demo_login_password="first-demo-password")):
        pass
    with TestClient(demo_app(tmp_path, clock, demo_login_password="second-demo-password")) as browser:
        assert sign_in(browser, DEMO_EMAIL, "first-demo-password").status_code == 401
        assert sign_in(browser, DEMO_EMAIL, "second-demo-password").status_code == 200
        auth = browser.app.state.auth
        admin = auth.create_user("root@example.test", "Root", Role.ADMIN, NEW_PASSWORD)
        auth.set_active(auth.list_users()[0].id if auth.list_users()[0].id != admin.id else auth.list_users()[1].id, False, admin)
    with TestClient(demo_app(tmp_path, clock, demo_login_password="second-demo-password")) as browser:  # re-activated
        assert sign_in(browser, DEMO_EMAIL, "second-demo-password").status_code == 200


def test_demo_email_cannot_take_over_an_admin(tmp_path, clock):
    from app.auth import UserError

    from app.auth import AuthService
    from app.store import Store

    with TestClient(demo_app(tmp_path, clock, demo_login_email="boss@example.test")):
        pass
    auth = AuthService(Store(tmp_path / "d.db"), Settings(scrypt_n=2**4), lambda: 1.0)
    auth.create_user("root@example.test", "Root", Role.ADMIN, NEW_PASSWORD)
    with pytest.raises(UserError):
        auth.ensure_demo_user("root@example.test", "another-password-1")


def test_tamper_is_open_to_any_signed_in_user_in_demo_mode_and_absent_otherwise(tmp_path, clock, device):
    with TestClient(demo_app(tmp_path, clock)) as browser:
        assert browser.post("/api/v1/claims/x/tamper", headers=CSRF).status_code == 401
        assert sign_in(browser, DEMO_EMAIL, NEW_PASSWORD).status_code == 200
        browser.headers.update(CSRF)
        cid = claim_id(browser, device)
        assert browser.post(f"/api/v1/claims/{cid}/tamper").status_code == 200
        assert browser.post(f"/api/v1/claims/{cid}/tamper").status_code == 409
    plain = create_app(Settings(db_path=tmp_path / "n.db", scrypt_n=2**4), clock)
    with TestClient(plain) as browser:
        email, password = make_user(browser, Role.ADMIN, "a@example.test")
        assert sign_in(browser, email, password).status_code == 200
        browser.headers.update(CSRF)
        assert browser.post("/api/v1/claims/x/tamper").status_code == 404  # route not mounted outside demo mode


def test_demo_user_command(tmp_path, monkeypatch, capsys):
    from app import users

    monkeypatch.setenv("VIXION_DB_PATH", str(tmp_path / "cli.db"))
    monkeypatch.setenv("VIXION_SCRYPT_N", "16")
    assert users.main(["demo-user"]) == 0  # not in demo mode: nothing created
    assert "nothing done" in capsys.readouterr().out
    monkeypatch.setenv("VIXION_DEMO", "1")
    monkeypatch.setenv("VIXION_DEMO_LOGIN_EMAIL", DEMO_EMAIL)
    monkeypatch.setenv("VIXION_DEMO_LOGIN_PASSWORD", NEW_PASSWORD)
    assert users.main(["demo-user"]) == 0
    monkeypatch.setenv("VIXION_DEMO_LOGIN_PASSWORD", "changed-demo-password")
    assert users.main(["demo-user"]) == 0  # idempotent: resets the password
    assert NEW_PASSWORD not in capsys.readouterr().out
    with TestClient(create_app(Settings(db_path=tmp_path / "cli.db", scrypt_n=16))) as browser:
        assert sign_in(browser, DEMO_EMAIL, "changed-demo-password").status_code == 200
