"""Merchant sign-in: scrypt passwords, opaque server-side sessions, login throttling, request guards.

Never logs or returns secrets. Session tokens are random and only their SHA-256 is stored; the browser holds the token in
an HttpOnly cookie, never in a URL or in script-readable storage.
"""

import hashlib
import hmac
import logging
import re
import secrets
import sqlite3
import uuid
from collections.abc import Callable
from dataclasses import dataclass
from typing import Annotated

from fastapi import Depends, Request

from app.config import Settings
from app.schemas import EMAIL_PATTERN, PASSWORD_MIN_LENGTH, Role, UserRecord, iso_utc
from app.store import Store

log = logging.getLogger("vixion.auth")

SESSION_COOKIE = "vixion_session"
CSRF_HEADER = "X-Requested-With"
CSRF_VALUE = "vixion-console"
_SCRYPT_R = 8
_SCRYPT_P = 1
_SCRYPT_DKLEN = 32
_EMAIL_RE = re.compile(EMAIL_PATTERN)


class ApiError(Exception):
    """An HTTP error that carries the stable machine-readable `reason` (rendered by the handler in main)."""

    def __init__(self, status: int, reason: str, detail: str, headers: dict[str, str] | None = None) -> None:
        super().__init__(detail)
        self.status, self.reason, self.detail, self.headers = status, reason, detail, headers


class UserError(ValueError):
    """Invalid user input (weak password, bad email, duplicate email)."""


def _scrypt(password: str, salt: bytes, n: int, r: int, p: int) -> bytes:
    return hashlib.scrypt(password.encode(), salt=salt, n=n, r=r, p=p, dklen=_SCRYPT_DKLEN, maxmem=256 * r * n + (1 << 20))


def hash_password(password: str, n: int) -> str:
    """`scrypt$n$r$p$salt_hex$hash_hex`: a fresh 16-byte salt per call; the cost parameters travel with the hash."""
    salt = secrets.token_bytes(16)
    digest = _scrypt(password, salt, n, _SCRYPT_R, _SCRYPT_P)
    return f"scrypt${n}${_SCRYPT_R}${_SCRYPT_P}${salt.hex()}${digest.hex()}"


def verify_password(password: str, stored: str) -> bool:
    try:
        scheme, n, r, p, salt_hex, hash_hex = stored.split("$")
        if scheme != "scrypt":
            return False
        digest = _scrypt(password, bytes.fromhex(salt_hex), int(n), int(r), int(p))
        return hmac.compare_digest(digest, bytes.fromhex(hash_hex))
    except (ValueError, TypeError):
        return False


def normalize_email(email: str) -> str:
    return email.strip().lower()


def token_hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


@dataclass(frozen=True)
class User:
    id: str
    email: str
    display_name: str
    role: Role
    active: bool
    created_at: float

    @property
    def is_admin(self) -> bool:
        return self.role is Role.ADMIN

    def record(self) -> UserRecord:
        return UserRecord(
            id=self.id, email=self.email, display_name=self.display_name, role=self.role, active=self.active,
            created_at_utc=iso_utc(self.created_at),
        )


def _user(row: sqlite3.Row) -> User:
    return User(row["id"], row["email"], row["display_name"], Role(row["role"]), bool(row["active"]), row["created_at"])


class LoginLimiter:
    """Failed-login throttle per client IP and per email (in memory, per process, like the POST limiter).

    After `max_failures` failures inside the window the key is blocked for 30 s, doubling with every further failure up to
    the window length. A success clears the email key only, so an attacker cannot reset the IP counter with their own account.
    """

    _MAX_KEYS = 10_000

    def __init__(self, window: int, per_email: int, per_ip: int, clock: Callable[[], float]) -> None:
        self._window, self._limits, self._clock = window, {"email": per_email, "ip": per_ip}, clock
        self._failures: dict[str, list[float]] = {}

    def _recent(self, key: str, now: float) -> list[float]:
        recent = [t for t in self._failures.get(key, []) if t > now - self._window]
        if recent:
            self._failures[key] = recent
        else:
            self._failures.pop(key, None)
        return recent

    def retry_after(self, ip: str, email: str) -> int:
        """Seconds the caller must wait (0 = allowed)."""
        now = self._clock()
        wait = 0.0
        for kind, value in (("ip", ip), ("email", email)):
            recent = self._recent(f"{kind}:{value}", now)
            over = len(recent) - self._limits[kind]
            if over >= 0:
                delay = min(self._window, 30 * 2**over)
                wait = max(wait, recent[-1] + delay - now)
        return 0 if wait <= 0 else int(wait) + 1

    def failed(self, ip: str, email: str) -> None:
        now = self._clock()
        if len(self._failures) > self._MAX_KEYS:
            for key in list(self._failures):
                self._recent(key, now)
        for key in (f"ip:{ip}", f"email:{email}"):
            self._failures.setdefault(key, []).append(now)

    def succeeded(self, email: str) -> None:
        self._failures.pop(f"email:{email}", None)


class AuthService:
    def __init__(self, store: Store, settings: Settings, clock: Callable[[], float]) -> None:
        self._store, self._clock = store, clock
        self._ttl = settings.session_ttl_seconds
        self._scrypt_n = settings.scrypt_n
        self.limiter = LoginLimiter(
            settings.login_window_seconds, settings.login_max_failures_per_email, settings.login_max_failures_per_ip, clock
        )
        # A real hash to burn the same time on when the email is unknown (no user enumeration by timing).
        self._dummy_hash = hash_password(secrets.token_urlsafe(16), self._scrypt_n)

    # --- users ---
    def create_user(self, email: str, display_name: str, role: Role, password: str) -> User:
        email = normalize_email(email)
        if not _EMAIL_RE.match(email):
            raise UserError("email address is not valid")
        if not display_name.strip():
            raise UserError("name is required")
        self._check_password(password)
        user_id = uuid.uuid4().hex
        try:
            self._store.add_user(
                {
                    "id": user_id, "email": email, "display_name": display_name.strip(), "role": Role(role).value,
                    "password_hash": hash_password(password, self._scrypt_n), "created_at": self._clock(),
                }
            )
        except sqlite3.IntegrityError:
            raise UserError("a user with this email already exists") from None
        log.info("user created id=%s role=%s", user_id, role)
        return self.get_user(user_id)  # type: ignore[return-value]

    def ensure_demo_user(self, email: str, password: str) -> User:
        """Idempotent: create the demo reviewer, or reset its password and re-activate it, so the shown password works.

        Refuses to touch an existing account that is not a reviewer, so this can never reset a real admin.
        """
        email = normalize_email(email)
        row = self._store.get_user_by_email(email)
        if row is None:
            return self.create_user(email, "Demo Reviewer", Role.REVIEWER, password)
        if Role(row["role"]) is not Role.REVIEWER:
            raise UserError("the demo account email belongs to a non-reviewer account; choose another email")
        self._check_password(password)
        self._store.update_user(row["id"], password_hash=hash_password(password, self._scrypt_n), active=1)
        self._store.delete_user_sessions(row["id"])
        log.info("demo user refreshed id=%s", row["id"])
        return self.get_user(row["id"])  # type: ignore[return-value]

    def ensure_bootstrap_admin(self, email: str, password: str) -> User | None:
        """Create an admin when none exists; never changes an existing admin or its password."""
        if any(user.is_admin for user in self.list_users()):
            log.info("bootstrap admin skipped: an admin already exists")
            return None
        return self.create_user(email, "VIXION Admin", Role.ADMIN, password)

    def _check_password(self, password: str) -> None:
        if len(password) < PASSWORD_MIN_LENGTH:
            raise UserError(f"password must be at least {PASSWORD_MIN_LENGTH} characters")

    def get_user(self, user_id: str) -> User | None:
        row = self._store.get_user(user_id)
        return None if row is None else _user(row)

    def list_users(self) -> list[User]:
        return [_user(r) for r in self._store.list_users()]

    def set_active(self, user_id: str, active: bool, acting: User) -> User | None:
        target = self.get_user(user_id)
        if target is None:
            return None
        if not active:
            if target.id == acting.id:
                raise UserError("you cannot deactivate your own account")
            if target.is_admin and target.active and self._store.count_active_admins() <= 1:
                raise UserError("at least one active admin is required")
        self._store.update_user(user_id, active=int(active))
        if not active:
            self._store.delete_user_sessions(user_id)
        log.info("user %s active=%s by=%s", user_id, active, acting.id)
        return self.get_user(user_id)

    def reset_password(self, user_id: str, password: str, acting: User) -> User | None:
        if self.get_user(user_id) is None:
            return None
        self._check_password(password)
        self._store.update_user(user_id, password_hash=hash_password(password, self._scrypt_n))
        self._store.delete_user_sessions(user_id)
        log.info("password reset user=%s by=%s", user_id, acting.id)
        return self.get_user(user_id)

    # --- sessions ---
    def login(self, email: str, password: str, ip: str, user_agent: str) -> tuple[str, User]:
        email = normalize_email(email)
        wait = self.limiter.retry_after(ip, email)
        if wait:
            log.warning("login throttled ip=%s", ip)
            raise ApiError(429, "RATE_LIMITED", "too many sign-in attempts; try again later", {"Retry-After": str(wait)})
        row = self._store.get_user_by_email(email)
        ok = verify_password(password, row["password_hash"] if row else self._dummy_hash)
        if row is None or not ok or not row["active"]:
            self.limiter.failed(ip, email)
            log.warning("login failed ip=%s", ip)
            raise ApiError(401, "INVALID_CREDENTIALS", "Invalid email or password")
        self.limiter.succeeded(email)
        now = self._clock()
        self._store.purge_expired_sessions(now)
        token = secrets.token_urlsafe(32)
        self._store.add_session(token_hash(token), row["id"], now + self._ttl, now, user_agent[:200])
        log.info("login ok user=%s", row["id"])
        return token, _user(row)

    def authenticate(self, token: str | None) -> User | None:
        if not token:
            return None
        row = self._store.session_user(token_hash(token), self._clock())
        return None if row is None else _user(row)

    def logout(self, token: str | None) -> None:
        if token:
            self._store.delete_session(token_hash(token))

    @property
    def session_ttl(self) -> int:
        return self._ttl


def get_auth(request: Request) -> AuthService:
    return request.app.state.auth


def check_csrf(request: Request) -> None:
    """State-changing requests must carry the custom header (which a cross-site form cannot set, and which forces a
    CORS preflight for other origins) and, when they have a body, JSON content type."""
    if request.headers.get(CSRF_HEADER) != CSRF_VALUE:
        raise ApiError(403, "CSRF_REJECTED", f"missing {CSRF_HEADER} header")
    has_body = request.headers.get("content-length", "0") not in ("", "0") or "transfer-encoding" in request.headers
    if has_body and not request.headers.get("content-type", "").lower().startswith("application/json"):
        raise ApiError(403, "CSRF_REJECTED", "content type must be application/json")


def current_user(request: Request, auth: Annotated[AuthService, Depends(get_auth)]) -> User:
    """Session check for every merchant-facing route, plus the CSRF guard on state-changing methods."""
    if request.method not in ("GET", "HEAD", "OPTIONS"):
        check_csrf(request)
    user = auth.authenticate(request.cookies.get(SESSION_COOKIE))
    if user is None:
        raise ApiError(401, "NOT_AUTHENTICATED", "sign in required")
    return user


def admin_user(user: Annotated[User, Depends(current_user)]) -> User:
    if not user.is_admin:
        raise ApiError(403, "FORBIDDEN", "admin role required")
    return user


CurrentUser = Annotated[User, Depends(current_user)]
AdminUser = Annotated[User, Depends(admin_user)]
