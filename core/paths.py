"""Portable paths, logging setup, and thread-safe SSE EventBus."""

from __future__ import annotations

import logging
import os
import queue
import re
import sys
import threading
import time
from collections import deque
from pathlib import Path
from typing import Any

NEO_ROOT = Path(__file__).resolve().parent.parent
_USER_ROOT_ENV = (os.environ.get("XXTASSISTANT_USER_ROOT") or os.environ.get("XXTCRACKED_USER_ROOT") or "").strip()
USER_DATA_ROOT = Path(_USER_ROOT_ENV).resolve() if _USER_ROOT_ENV else NEO_ROOT
DATA_DIR = USER_DATA_ROOT / "data"
TOOLS_DIR = (USER_DATA_ROOT / "tools") if _USER_ROOT_ENV else (NEO_ROOT / "tools")
WEB_DIR = NEO_ROOT / "web"
PROFILE_DIR = DATA_DIR / "browser_profile"
IMG_DIR = DATA_DIR / "temp_imgs"
LOG_DIR = DATA_DIR / "logs"
LOG_FILE = LOG_DIR / "app.log"
LOG_MAX_BYTES = 10 * 1024 * 1024  # 10 MB unified ring log
QUESTION_CACHE_FILE = DATA_DIR / "question_cache.json"
SIGN_HISTORY_FILE = DATA_DIR / "sign_history.json"
API_THINKING_PROFILES_CACHE_FILE = DATA_DIR / "api_thinking_profiles_cache.json"
CONFIG_FILE = USER_DATA_ROOT / "config.json"


def ensure_dirs() -> None:
    for d in (DATA_DIR, PROFILE_DIR, IMG_DIR, LOG_DIR):
        d.mkdir(parents=True, exist_ok=True)
    # Clean up legacy split log files so all logs live strictly in data/logs/app.log
    for legacy_name in ("android_runtime_full.log", "startup_diag.log"):
        legacy_file = LOG_DIR / legacy_name
        try:
            if legacy_file.is_file():
                legacy_file.unlink()
        except OSError:
            pass


ensure_dirs()


def _trim_log_bytes(raw: bytes, target_bytes: int) -> bytes:
    """Keep the newest UTF-8-safe complete lines within target_bytes."""
    if len(raw) <= target_bytes:
        return raw
    tail = raw[-target_bytes:]
    nl = tail.find(b"\n")
    if nl != -1 and nl + 1 < len(tail):
        return tail[nl + 1 :]
    # Single line longer than target_bytes: strip broken leading UTF-8 continuation bytes
    i = 0
    while i < len(tail) and (tail[i] & 0xC0) == 0x80:
        i += 1
    return tail[i:]


_RE_LOG_DATA_URI = re.compile(r"data:image/[a-zA-Z0-9.+-]+;base64,[A-Za-z0-9+/=\s]+", re.IGNORECASE)
_RE_LOG_BEARER = re.compile(r"(Bearer\s+)(?!\[REDACTED\])[A-Za-z0-9._\-]{8,}", re.IGNORECASE)
_RE_LOG_API_KEY = re.compile(
    r"\b(?:sk-|pk-|rk-|ghp_|gho_|github_pat_|xoxb-|xoxp-|AIza)[A-Za-z0-9_\-]{10,}\b"
)
_RE_LOG_URL_SENSITIVE_PARAM = re.compile(
    r"([?&])(cpi|enc|standardEnc|examEnc|token|access_token|refresh_token|auth|signature|sign|cookie|uid|_uid|fid|password|passwd|pwd|secret|api_key|apikey)=(?!\[REDACTED\])([^&\s\"'<>#]+)",
    re.IGNORECASE,
)
_RE_LOG_SECRET_KV = re.compile(
    r"((?:cookie|token|access_token|refresh_token|authorization|password|passwd|pwd|secret|api_key|apikey)\s*[=:]\s*)(?!\[REDACTED\])([^\s&;\"'<>]{4,})",
    re.IGNORECASE,
)
_RE_LOG_CN_MOBILE = re.compile(r"(?<!\d)(1[3-9]\d)\d{6}(\d{2})(?!\d)")
_RE_LOG_EMAIL = re.compile(r"\b([A-Za-z0-9._%+-]{1,64})@([A-Za-z0-9.-]+\.[A-Za-z]{2,})\b")
_RE_LOG_LOCATION_SIGN = re.compile(
    r"(\[位置签到\]\s*)(?!\[位置已脱敏\])([^-\r\n]+?\(\s*-?\d+(?:\.\d+)?\s*,\s*-?\d+(?:\.\d+)?\s*\)\s*->)"
)


def mask_secret(value: str, head: int = 3, tail: int = 4, empty_placeholder: str = "(未配置)") -> str:
    """Mask a secret or identifier string while keeping only short prefix/suffix hints."""
    s = (value or "").strip()
    if not s:
        return empty_placeholder
    if "****" in s:
        return s
    if len(s) <= head + tail:
        return "*" * len(s)
    return f"{s[:head]}****{s[-tail:]}" if tail > 0 else f"{s[:head]}****"


def mask_account(value: str) -> str:
    """Mask a user account identifier (phone number, student ID, or email) for safe logging."""
    s = (value or "").strip()
    if not s:
        return ""
    if "****" in s:
        return s
    if "@" in s:
        local, domain = s.split("@", 1)
        masked_local = f"{local[:2]}****" if len(local) >= 3 else "***"
        return f"{masked_local}@{domain}"
    return mask_secret(s, head=3, tail=2, empty_placeholder="")


def sanitize_log_text(text: str) -> str:
    """Idempotently redact PII, credentials, and sensitive URL parameters from log text."""
    s = str(text or "")
    if not s:
        return ""
    s = _RE_LOG_DATA_URI.sub("data:image/...;base64,[OMITTED]", s)
    s = _RE_LOG_BEARER.sub(r"\1[REDACTED]", s)
    s = _RE_LOG_API_KEY.sub(
        lambda m: m.group(0) if "****" in m.group(0) else f"{m.group(0)[:4]}****{m.group(0)[-4:]}",
        s,
    )
    s = _RE_LOG_URL_SENSITIVE_PARAM.sub(r"\1\2=[REDACTED]", s)
    s = _RE_LOG_SECRET_KV.sub(r"\1[REDACTED]", s)
    s = _RE_LOG_CN_MOBILE.sub(r"\1****\2", s)
    s = _RE_LOG_EMAIL.sub(
        lambda m: m.group(0)
        if "****" in m.group(1)
        else (f"{m.group(1)[:2]}****@{m.group(2)}" if len(m.group(1)) >= 3 else f"***@{m.group(2)}"),
        s,
    )
    s = _RE_LOG_LOCATION_SIGN.sub(r"\1[位置已脱敏] ->", s)
    return s


class CappedTailFileHandler(logging.FileHandler):
    """Append-mode log file handler that strictly caps file size at max_bytes (10 MB) by overwriting oldest front lines."""

    def format(self, record: logging.LogRecord) -> str:
        return sanitize_log_text(super().format(record))

    def __init__(self, filename: Path | str, max_bytes: int = LOG_MAX_BYTES, encoding: str = "utf-8") -> None:
        self.max_bytes = max(1024, int(max_bytes))
        self._trim_target = max(512, int(self.max_bytes * 0.90))
        path = Path(filename)
        if path.exists():
            try:
                raw = path.read_bytes()
                if len(raw) > self.max_bytes:
                    path.write_bytes(_trim_log_bytes(raw, self._trim_target))
            except OSError:
                pass
        super().__init__(str(path), mode="a", encoding=encoding)

    def emit(self, record: logging.LogRecord) -> None:
        super().emit(record)
        try:
            if Path(self.baseFilename).stat().st_size > self.max_bytes:
                self._truncate_tail()
        except Exception:
            pass

    def _truncate_tail(self) -> None:
        if self.stream is not None:
            try:
                self.stream.flush()
                self.stream.close()
            finally:
                self.stream = None
        path = Path(self.baseFilename)
        raw = path.read_bytes()
        if len(raw) > self.max_bytes:
            path.write_bytes(_trim_log_bytes(raw, self._trim_target))
        self.stream = self._open()


_log_handlers: list[logging.Handler] = [
    CappedTailFileHandler(LOG_FILE, max_bytes=LOG_MAX_BYTES, encoding="utf-8")
]
if sys.stdout is not None:
    _log_handlers.append(logging.StreamHandler(sys.stdout))

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] [%(name)s] %(message)s",
    datefmt="%H:%M:%S",
    handlers=_log_handlers,
)
log = logging.getLogger("XxtAssistant")


class EventBus:
    """Thread-safe pub/sub event bus for pushing real-time logs & state to HTML clients via SSE."""

    def __init__(self, max_logs: int = 500) -> None:
        self._lock = threading.Lock()
        self._subscribers: set[queue.Queue[dict[str, Any]]] = set()
        self._logs: deque[dict[str, Any]] = deque(maxlen=max_logs)
        self._seq = 0

    def subscribe(self) -> queue.Queue[dict[str, Any]]:
        q: queue.Queue[dict[str, Any]] = queue.Queue(maxsize=256)
        with self._lock:
            self._subscribers.add(q)
        return q

    def unsubscribe(self, q: queue.Queue[dict[str, Any]]) -> None:
        with self._lock:
            self._subscribers.discard(q)

    def publish(self, event_type: str, data: dict[str, Any]) -> None:
        with self._lock:
            self._seq += 1
            payload = {
                "seq": self._seq,
                "type": event_type,
                "ts": time.strftime("%H:%M:%S"),
                "data": data,
            }
            if event_type == "log":
                self._logs.append(payload)
            subs = list(self._subscribers)

        for q in subs:
            try:
                q.put_nowait(payload)
            except queue.Full:
                try:
                    q.get_nowait()
                    q.put_nowait(payload)
                except Exception:
                    pass

    def emit_log(self, message: str, level: str = "info") -> None:
        if level == "error":
            log.error(message)
        elif level == "warning":
            log.warning(message)
        else:
            log.info(message)
        self.publish("log", {"message": message, "level": level})

    def get_recent_logs(self) -> list[dict[str, Any]]:
        with self._lock:
            return list(self._logs)

    def clear_logs(self) -> None:
        with self._lock:
            self._logs.clear()
        self.publish("logs_cleared", {})


event_bus = EventBus()
