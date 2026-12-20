"""Runtime configuration, read from VIXION_* environment variables."""

from pathlib import Path

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_prefix="VIXION_")

    demo: bool = False
    # Demo mode only: a separate reviewer account whose credentials GET /api/v1/auth/demo shows on the sign-in page.
    # Both must be set (never committed; scripts/serve-lan.ps1 generates the password locally). Never an admin account.
    demo_login_email: str | None = None
    demo_login_password: str | None = None
    bootstrap_admin_email: str | None = None
    bootstrap_admin_password: str | None = None
    db_path: Path = Path("data/vixion.db")
    cors_origins: list[str] = ["http://localhost:3000"]
    challenge_ttl_seconds: int = 300
    # PEM file with Google's Android attestation roots. Unset: attestation is reported UNANCHORED, never TRUSTED.
    attestation_roots_path: Path | None = None
    # Largest accepted POST body: an 8 MiB keyframe grows by a third in base64, plus telemetry and chain.
    max_body_bytes: int = 12 * 1024 * 1024
    # POST requests allowed per client IP per window (challenge + verify share it); 0 disables the limit.
    rate_limit_requests: int = 60
    rate_limit_window_seconds: int = 60

    # Merchant sign-in. Sessions are opaque random tokens kept server-side as a SHA-256; the cookie is HttpOnly.
    session_ttl_seconds: int = 8 * 3600
    password_min_length: int = 10
    # scrypt cost (stored per user, so it can be raised later without invalidating existing hashes).
    scrypt_n: int = 2**15
    # Failed logins tolerated per email / per client IP inside the window before exponential backoff starts.
    login_max_failures_per_email: int = 5
    login_max_failures_per_ip: int = 20
    login_window_seconds: int = 900

    @property
    def demo_login(self) -> tuple[str, str] | None:
        """The (email, password) of the public demo account, only in demo mode with both values set."""
        if self.demo and self.demo_login_email and self.demo_login_password:
            return self.demo_login_email, self.demo_login_password
        return None

    @property
    def bootstrap_admin(self) -> tuple[str, str] | None:
        """Credentials for creating the first admin, without resetting an existing admin."""
        email, password = self.bootstrap_admin_email, self.bootstrap_admin_password
        if email is None and password is None:
            return None
        if not email or not password:
            raise ValueError("VIXION_BOOTSTRAP_ADMIN_EMAIL and VIXION_BOOTSTRAP_ADMIN_PASSWORD must both be set")
        return email, password
