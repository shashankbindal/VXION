"""Runtime configuration, read from VIXION_* environment variables."""

from pathlib import Path

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_prefix="VIXION_")

    demo: bool = False
    db_path: Path = Path("data/vixion.db")
    cors_origins: list[str] = ["http://localhost:3000"]
    challenge_ttl_seconds: int = 300
