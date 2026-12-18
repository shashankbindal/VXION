"""SQLite persistence (stdlib sqlite3, no ORM)."""

import json
import sqlite3
from collections.abc import Iterator
from contextlib import contextmanager
from dataclasses import dataclass
from pathlib import Path
from typing import Any

_SCHEMA = """
CREATE TABLE IF NOT EXISTS challenges (
    nonce TEXT PRIMARY KEY,
    claim_id TEXT NOT NULL,
    order_value_inr INTEGER NOT NULL,
    expires_at REAL NOT NULL,
    used INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS claims (
    id TEXT PRIMARY KEY,
    claim_id TEXT NOT NULL,
    nonce TEXT NOT NULL,
    schema_version TEXT NOT NULL,
    verdict TEXT NOT NULL,
    signals TEXT NOT NULL,
    device TEXT NOT NULL,
    received_at REAL NOT NULL,
    nonce_ok INTEGER NOT NULL,
    signature_valid INTEGER NOT NULL,
    reason TEXT NOT NULL,
    attestation_security_level TEXT,
    attestation_challenge_match INTEGER,
    payload_sha256 TEXT NOT NULL,
    tampered INTEGER NOT NULL DEFAULT 0,
    keyframe BLOB NOT NULL,
    telemetry BLOB NOT NULL,
    signature BLOB NOT NULL,
    cert_chain TEXT NOT NULL,
    capture_label TEXT,
    integrity TEXT
);
"""

# Columns added after the first release, applied to databases created before them.
_MIGRATIONS = {"claims": {"capture_label": "TEXT", "integrity": "TEXT"}}


@dataclass(frozen=True)
class Challenge:
    nonce: str
    claim_id: str
    expires_at: float
    used: bool


class Store:
    def __init__(self, db_path: Path) -> None:
        self._path = db_path
        db_path.parent.mkdir(parents=True, exist_ok=True)
        with self._connect() as db:
            db.executescript(_SCHEMA)
            for table, columns in _MIGRATIONS.items():
                existing = {row["name"] for row in db.execute(f"PRAGMA table_info({table})")}
                for name, kind in columns.items():
                    if name not in existing:
                        db.execute(f"ALTER TABLE {table} ADD COLUMN {name} {kind}")

    @contextmanager
    def _connect(self) -> Iterator[sqlite3.Connection]:
        db = sqlite3.connect(self._path)
        db.row_factory = sqlite3.Row
        try:
            with db:  # commit or roll back
                yield db
        finally:
            db.close()

    def add_challenge(self, nonce: str, claim_id: str, order_value_inr: int, expires_at: float) -> None:
        with self._connect() as db:
            db.execute(
                "INSERT INTO challenges (nonce, claim_id, order_value_inr, expires_at) VALUES (?, ?, ?, ?)",
                (nonce, claim_id, order_value_inr, expires_at),
            )

    def get_challenge(self, nonce: str) -> Challenge | None:
        with self._connect() as db:
            row = db.execute("SELECT * FROM challenges WHERE nonce = ?", (nonce,)).fetchone()
        if row is None:
            return None
        return Challenge(row["nonce"], row["claim_id"], row["expires_at"], bool(row["used"]))

    def consume_challenge(self, nonce: str, claim_id: str, now: float) -> bool:
        """Atomically mark an active, unexpired nonce bound to claim_id as used."""
        with self._connect() as db:
            cur = db.execute(
                "UPDATE challenges SET used = 1 WHERE nonce = ? AND claim_id = ? AND used = 0 AND expires_at > ?",
                (nonce, claim_id, now),
            )
        return cur.rowcount == 1

    def add_claim(self, row: dict[str, Any]) -> None:
        columns = ", ".join(row)
        placeholders = ", ".join(f":{key}" for key in row)
        with self._connect() as db:
            db.execute(f"INSERT INTO claims ({columns}) VALUES ({placeholders})", row)

    def get_claim(self, claim_row_id: str) -> sqlite3.Row | None:
        with self._connect() as db:
            return db.execute("SELECT * FROM claims WHERE id = ?", (claim_row_id,)).fetchone()

    def list_claims(self, limit: int) -> list[sqlite3.Row]:
        with self._connect() as db:
            return db.execute(
                "SELECT * FROM claims ORDER BY received_at DESC, rowid DESC LIMIT ?", (limit,)
            ).fetchall()

    def update_claim(self, claim_row_id: str, **fields: Any) -> None:
        assignments = ", ".join(f"{key} = :{key}" for key in fields)
        with self._connect() as db:
            db.execute(f"UPDATE claims SET {assignments} WHERE id = :id", {**fields, "id": claim_row_id})


def dump_json(value: dict[str, Any] | list[str]) -> str:
    return json.dumps(value, separators=(",", ":"))
