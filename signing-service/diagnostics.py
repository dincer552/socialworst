"""Bounded, write-only mobile diagnostics ingestion for the central signer host."""
from __future__ import annotations

import hashlib
import json
import os
import re
import secrets
import sqlite3
import time
import uuid
from datetime import datetime, timezone
from contextlib import contextmanager
from pathlib import Path
from typing import Any

from fastapi import APIRouter, Header, HTTPException, Query, Request

router = APIRouter(tags=["mobile-diagnostics"])

DB_PATH = Path(os.environ.get("DIAGNOSTICS_DB_PATH", "/var/lib/apk-signing/diagnostics.sqlite3"))
MAX_BODY_BYTES = 1_048_576
MAX_EVENTS_PER_BATCH = 2_000
MAX_EVENT_CHARS = 12_000
MAX_EVENTS_STORED = 100_000
RATE_LIMIT_PER_MINUTE = 20

# These are the Android APK projects currently connected to this GitHub installation.
APP_PACKAGES = {
    "tv-apk": "com.dincer552.tvremote",
    "dyssh": "com.dincer552.dyssh",
    "instaviewer": "com.dincer552.instaviewer",
    "socialworst": "com.dincer552.hattrickssh",
    "fasterfast": "com.dincer552.testpak2",
}

_SECRET_PATTERNS = [
    re.compile(r"(?i)(authorization|cookie|set-cookie|access[_-]?token|refresh[_-]?token|token|password|passwd|api[_-]?key|client[_-]?secret|signature|secret)(\s*[=:]\s*)[\x22\x27]?([^\s,;}\x22\x27]+)"),
    re.compile(r"(?i)([?&](?:token|access_token|refresh_token|signature|sig|api_key|key)=)[^&#\s]+"),
    re.compile(r"(?i)Bearer\s+[A-Za-z0-9._~+/=-]+"),
]


def _redact(value: Any) -> Any:
    if isinstance(value, str):
        result = value[:MAX_EVENT_CHARS]
        for pattern in _SECRET_PATTERNS:
            if "Bearer" in pattern.pattern:
                result = pattern.sub("Bearer <redacted>", result)
            else:
                result = pattern.sub(lambda match: match.group(1) + match.group(2) + "<redacted>", result)
        return result
    if isinstance(value, list):
        return [_redact(item) for item in value[:500]]
    if isinstance(value, dict):
        output = {}
        for key, item in list(value.items())[:100]:
            if re.search(r"(?i)(authorization|cookie|token|password|passwd|secret|api[_-]?key)", str(key)):
                output[str(key)[:80]] = "<redacted>"
            else:
                output[str(key)[:80]] = _redact(item)
        return output
    if value is None or isinstance(value, (bool, int, float)):
        return value
    return str(value)[:MAX_EVENT_CHARS]


@contextmanager
def _db():
    DB_PATH.parent.mkdir(parents=True, exist_ok=True)
    connection = sqlite3.connect(DB_PATH, timeout=10)
    connection.row_factory = sqlite3.Row
    try:
        connection.execute("PRAGMA journal_mode=WAL")
        connection.execute("PRAGMA synchronous=NORMAL")
        connection.executescript(
        """
        CREATE TABLE IF NOT EXISTS diagnostic_events (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            batch_id TEXT NOT NULL,
            received_at TEXT NOT NULL,
            app_id TEXT NOT NULL,
            package_name TEXT NOT NULL,
            version_name TEXT NOT NULL,
            version_code INTEGER,
            device TEXT NOT NULL,
            android_version TEXT NOT NULL,
            event_time TEXT NOT NULL,
            level TEXT NOT NULL,
            event_name TEXT NOT NULL,
            message TEXT NOT NULL,
            event_json TEXT NOT NULL,
            ip_hash TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_diag_app_received ON diagnostic_events(app_id, received_at DESC);
        CREATE INDEX IF NOT EXISTS idx_diag_level_received ON diagnostic_events(level, received_at DESC);
        CREATE TABLE IF NOT EXISTS diagnostic_rate (
            app_id TEXT NOT NULL,
            ip_hash TEXT NOT NULL,
            minute_bucket INTEGER NOT NULL,
            request_count INTEGER NOT NULL,
            PRIMARY KEY(app_id, ip_hash, minute_bucket)
        );
        """
        )
        try:
            os.chmod(DB_PATH, 0o600)
        except OSError:
            pass
        yield connection
        connection.commit()
    except Exception:
        connection.rollback()
        raise
    finally:
        connection.close()


def _admin(authorization: str | None) -> None:
    expected = os.environ.get("SIGNING_ADMIN_TOKEN", "")
    supplied = authorization.removeprefix("Bearer ").strip() if authorization else ""
    if not expected or not secrets.compare_digest(supplied, expected):
        raise HTTPException(status_code=401, detail="unauthorized")


@router.get("/v1/diagnostics/health")
def diagnostics_health():
    with _db() as connection:
        connection.execute("SELECT 1")
    return {"ok": True, "service": "central-mobile-diagnostics", "writeOnly": True}


@router.post("/v1/diagnostics/logs")
async def ingest_mobile_logs(request: Request, x_diagnostics_app: str | None = Header(default=None)):
    content_length = request.headers.get("content-length")
    if content_length and content_length.isdigit() and int(content_length) > MAX_BODY_BYTES:
        raise HTTPException(status_code=413, detail="payload_too_large")
    raw = await request.body()
    if not raw or len(raw) > MAX_BODY_BYTES:
        raise HTTPException(status_code=413 if raw else 400, detail="payload_size_invalid")
    try:
        payload = json.loads(raw)
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise HTTPException(status_code=400, detail="invalid_json") from exc
    if not isinstance(payload, dict):
        raise HTTPException(status_code=400, detail="json_object_required")

    app_id = str(payload.get("app_id") or x_diagnostics_app or "").strip()
    if app_id not in APP_PACKAGES:
        raise HTTPException(status_code=400, detail="unknown_app_id")
    if x_diagnostics_app and x_diagnostics_app != app_id:
        raise HTTPException(status_code=400, detail="app_header_mismatch")
    expected_package = APP_PACKAGES[app_id]
    package_name = str(payload.get("package_name") or "").strip()
    if package_name != expected_package:
        raise HTTPException(status_code=403, detail="package_not_allowed_for_app")

    events = payload.get("events")
    if not isinstance(events, list):
        log_text = payload.get("log_text")
        if isinstance(log_text, str) and log_text.strip():
            # My App Store sends a complete JSON diagnostic export in log_text.
            # Parse its timeline instead of turning every pretty-printed JSON line
            # into a separate event (which could exceed MAX_EVENTS_PER_BATCH).
            try:
                exported = json.loads(log_text)
            except (UnicodeDecodeError, json.JSONDecodeError):
                exported = None
            if isinstance(exported, dict):
                timeline = exported.get("timeline")
                if isinstance(timeline, list) and timeline:
                    events = timeline[-MAX_EVENTS_PER_BATCH:]
                else:
                    events = [{
                        "event": "diagnostic_export",
                        "level": "INFO",
                        "message": json.dumps(_redact(exported), ensure_ascii=False, separators=(",", ":")),
                    }]
            else:
                lines = [line for line in log_text.splitlines() if line.strip()]
                events = [
                    {"event": "local_log_line", "level": "INFO", "message": line}
                    for line in lines[-MAX_EVENTS_PER_BATCH:]
                ]
        else:
            raise HTTPException(status_code=400, detail="events_or_log_text_required")
    if not events or len(events) > MAX_EVENTS_PER_BATCH:
        raise HTTPException(status_code=400, detail="event_count_invalid")

    client_host = request.client.host if request.client else "unknown"
    ip_hash = hashlib.sha256(client_host.encode("utf-8")).hexdigest()[:24]
    minute_bucket = int(time.time() // 60)
    received_at = datetime.now(timezone.utc).isoformat()
    batch_id = uuid.uuid4().hex
    version_name = str(payload.get("version_name") or "unknown")[:80]
    version_code_raw = payload.get("version_code")
    version_code = version_code_raw if isinstance(version_code_raw, int) else None
    device_value = payload.get("device") or {}
    if not isinstance(device_value, (dict, str)):
        device_value = str(device_value)
    device_json = json.dumps(_redact(device_value), ensure_ascii=False, separators=(",", ":"))[:1000]
    device_label = device_value if isinstance(device_value, str) else " ".join(
        str(device_value.get(k, "")) for k in ("manufacturer", "model") if device_value.get(k)
    )
    device_label = str(_redact(device_label))[:160]
    android_version = str(payload.get("android_version") or "")[:40]

    normalized_events = []
    for event in events:
        if isinstance(event, str):
            event = {"message": event}
        if not isinstance(event, dict):
            continue
        safe = _redact(event)
        if not isinstance(safe, dict):
            continue
        level = str(safe.get("level") or safe.get("status") or "INFO").upper()[:12]
        if level not in {"DEBUG", "INFO", "WARN", "WARNING", "ERROR", "FATAL", "EXCEPTION", "OK", "FAILED"}:
            level = "INFO"
        name = str(safe.get("event") or safe.get("stage") or safe.get("name") or "event")[:120]
        message = str(safe.get("message") or safe.get("description") or "")[:MAX_EVENT_CHARS]
        event_time = str(safe.get("timestamp") or safe.get("t") or safe.get("time") or received_at)[:80]
        normalized_events.append((event_time, level, name, message, json.dumps(safe, ensure_ascii=False, separators=(",", ":"))))
    if not normalized_events:
        raise HTTPException(status_code=400, detail="no_valid_events")

    try:
        with _db() as connection:
            connection.execute("BEGIN IMMEDIATE")
            existing = connection.execute(
                "SELECT request_count FROM diagnostic_rate WHERE app_id=? AND ip_hash=? AND minute_bucket=?",
                (app_id, ip_hash, minute_bucket),
            ).fetchone()
            request_count = int(existing["request_count"]) if existing else 0
            if request_count >= RATE_LIMIT_PER_MINUTE:
                raise HTTPException(status_code=429, detail="rate_limit_exceeded")
            connection.execute(
                "INSERT INTO diagnostic_rate(app_id,ip_hash,minute_bucket,request_count) VALUES(?,?,?,?) "
                "ON CONFLICT(app_id,ip_hash,minute_bucket) DO UPDATE SET request_count=excluded.request_count",
                (app_id, ip_hash, minute_bucket, request_count + 1),
            )
            connection.executemany(
                """INSERT INTO diagnostic_events(
                    batch_id,received_at,app_id,package_name,version_name,version_code,
                    device,android_version,event_time,level,event_name,message,event_json,ip_hash
                ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                [
                    (batch_id, received_at, app_id, package_name, version_name, version_code,
                     device_json, android_version, event_time, level, name, message, event_json, ip_hash)
                    for event_time, level, name, message, event_json in normalized_events
                ],
            )
            connection.execute("DELETE FROM diagnostic_rate WHERE minute_bucket < ?", (minute_bucket - 2,))
            connection.execute(
                "DELETE FROM diagnostic_events WHERE id < (SELECT MAX(id) - ? FROM diagnostic_events)",
                (MAX_EVENTS_STORED,),
            )
    except sqlite3.Error as exc:
        raise HTTPException(status_code=503, detail="diagnostics_storage_unavailable") from exc

    return {
        "ok": True,
        "batch_id": batch_id,
        "app_id": app_id,
        "accepted_events": len(normalized_events),
        "received_at": received_at,
    }


@router.get("/v1/diagnostics/recent")
def recent_mobile_logs(
    app_id: str | None = Query(default=None),
    level: str | None = Query(default=None),
    limit: int = Query(default=100, ge=1, le=500),
    authorization: str | None = Header(default=None),
):
    _admin(authorization)
    if app_id is not None and app_id not in APP_PACKAGES:
        raise HTTPException(status_code=400, detail="unknown_app_id")
    sql = "SELECT id,batch_id,received_at,app_id,package_name,version_name,version_code,device,android_version,event_time,level,event_name,message,event_json FROM diagnostic_events"
    filters = []
    args: list[Any] = []
    if app_id:
        filters.append("app_id=?")
        args.append(app_id)
    if level:
        filters.append("level=?")
        args.append(level.upper())
    if filters:
        sql += " WHERE " + " AND ".join(filters)
    sql += " ORDER BY id DESC LIMIT ?"
    args.append(limit)
    with _db() as connection:
        rows = connection.execute(sql, args).fetchall()
        counts = connection.execute(
            "SELECT app_id,COUNT(*) AS total,SUM(CASE WHEN level IN ('ERROR','FATAL','EXCEPTION','FAILED') THEN 1 ELSE 0 END) AS errors "
            "FROM diagnostic_events GROUP BY app_id ORDER BY app_id"
        ).fetchall()
    return {
        "ok": True,
        "counts": [dict(row) for row in counts],
        "events": [
            {**{key: row[key] for key in row.keys() if key != "event_json"},
             "event": json.loads(row["event_json"])}
            for row in rows
        ],
    }
