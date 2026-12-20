"""Runtime configuration, read from VIXION_* environment variables."""

from pathlib import Path

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_prefix="VIXION_")

    demo: bool = False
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
