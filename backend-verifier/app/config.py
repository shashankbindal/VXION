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
