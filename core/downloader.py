"""Multi-threaded HTTP range downloader, system Downloads resolver, and Desktop update download manager.

Zero third-party dependencies (pure Python stdlib + optional PyObjC on macOS).
Used by:
  - Desktop (Windows / macOS) in-app main program updater
  - Desktop AI CLI installer (core/cli_manager.py)
"""

from __future__ import annotations

import ctypes
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable

from .paths import DATA_DIR, event_bus, log

# ---------------------------------------------------------------------------
# Threading & Boost Tuning Constants
# ---------------------------------------------------------------------------

MB = 1024 * 1024
SINGLE_THREAD_THRESHOLD_BYTES = 2 * MB
TIER_4_MAX_BYTES = 30 * MB
TIER_6_MAX_BYTES = 80 * MB
MAX_BOOST_THREADS = 16

SLOW_BOOST_TOTAL_SPEED_BPS = 1 * MB       # Total speed < 1 MB/s
SLOW_BOOST_PER_THREAD_BPS = 150 * 1024    # Per-thread avg < 150 KB/s
SLOW_BOOST_SUSTAINED_SEC = 5.0            # Sustained for 5 seconds
SLOW_BOOST_MIN_REMAINING_BYTES = 4 * MB   # Only boost if >= 4 MB left
MIN_SPLIT_CHUNK_BYTES = 1 * MB            # Don't split a chunk smaller than 1 MB

DEFAULT_CONNECT_TIMEOUT = 15.0
DEFAULT_READ_TIMEOUT = 30.0
DEFAULT_MAX_REDIRECTS = 8
DEFAULT_MAX_CHUNK_RETRIES = 4
DEFAULT_READ_BLOCK_SIZE = 64 * 1024
META_SAVE_INTERVAL_SEC = 0.5
PROGRESS_EMIT_INTERVAL_SEC = 0.25
SPEED_WINDOW_SEC = 3.0

REDIRECT_STATUS_CODES = {301, 302, 303, 307, 308}
RETRYABLE_HTTP_CODES = {408, 429, 500, 502, 503, 504}
RATE_LIMIT_HTTP_CODES = {429, 503}

_WINDOWS_DOWNLOADS_GUID = "{374DE290-123F-4565-9164-39C4925E467B}"


def compute_initial_threads(total_bytes: int) -> int:
    """Select initial worker thread count based on total file size.

    - < 2 MB (or unknown): 1 thread
    - 2 MB ~ < 30 MB: 4 threads
    - 30 MB ~ <= 80 MB: 6 threads
    - > 80 MB: 8 threads
    """
    if total_bytes < SINGLE_THREAD_THRESHOLD_BYTES:
        return 1
    if total_bytes < TIER_4_MAX_BYTES:
        return 4
    if total_bytes <= TIER_6_MAX_BYTES:
        return 6
    return 8


def compute_boost_target_threads(initial_threads: int) -> int:
    """Double initial thread count on sustained slow speed, hard-capped at 16."""
    if initial_threads <= 1:
        return 1
    return min(initial_threads * 2, MAX_BOOST_THREADS)


# ---------------------------------------------------------------------------
# System Downloads Directory Resolution (Windows Known Folder / macOS API)
# ---------------------------------------------------------------------------

def _resolve_windows_downloads_dir() -> Path | None:
    """Query Windows Shell Known Folder FOLDERID_Downloads (respects user-relocated Downloads)."""
    try:
        class _GUID(ctypes.Structure):
            _fields_ = [
                ("Data1", ctypes.c_uint32),
                ("Data2", ctypes.c_uint16),
                ("Data3", ctypes.c_uint16),
                ("Data4", ctypes.c_ubyte * 8),
            ]

        # {374DE290-123F-4565-9164-39C4925E467B}
        guid = _GUID(
            0x374DE290,
            0x123F,
            0x4565,
            (ctypes.c_ubyte * 8)(0x91, 0x64, 0x39, 0xC4, 0x92, 0x5E, 0x46, 0x7B),
        )
        path_ptr = ctypes.c_wchar_p()
        sh_get = ctypes.windll.shell32.SHGetKnownFolderPath
        sh_get.argtypes = [
            ctypes.POINTER(_GUID),
            ctypes.c_uint32,
            ctypes.c_void_p,
            ctypes.POINTER(ctypes.c_wchar_p),
        ]
        sh_get.restype = ctypes.c_long
        hr = sh_get(ctypes.byref(guid), 0, None, ctypes.byref(path_ptr))
        try:
            if hr == 0 and path_ptr.value:
                return Path(path_ptr.value)
        finally:
            if path_ptr.value is not None:
                try:
                    ctypes.windll.ole32.CoTaskMemFree(path_ptr)
                except Exception:
                    pass
    except Exception:
        pass

    # Fallback: Registry User Shell Folders
    try:
        import winreg

        with winreg.OpenKey(
            winreg.HKEY_CURRENT_USER,
            r"Software\Microsoft\Windows\CurrentVersion\Explorer\User Shell Folders",
        ) as key:
            raw_val, _ = winreg.QueryValueEx(key, _WINDOWS_DOWNLOADS_GUID)
            if raw_val:
                expanded = os.path.expandvars(str(raw_val).strip())
                if expanded:
                    return Path(expanded)
    except Exception:
        pass

    return None


def _resolve_macos_downloads_dir() -> Path | None:
    """Query macOS Foundation NSDownloadsDirectory (follows symlinks if customized)."""
    try:
        from Foundation import NSFileManager  # type: ignore

        # NSDownloadsDirectory = 15, NSUserDomainMask = 1
        urls = NSFileManager.defaultManager().URLsForDirectory_inDomains_(15, 1)
        if urls and len(urls) > 0:
            p = str(urls[0].path() or "").strip()
            if p:
                return Path(p)
    except Exception:
        pass
    return None


def _resolve_linux_downloads_dir() -> Path | None:
    env_dir = (os.environ.get("XDG_DOWNLOAD_DIR") or "").strip()
    if env_dir:
        return Path(os.path.expandvars(os.path.expanduser(env_dir)))
    cfg_file = Path.home() / ".config" / "user-dirs.dirs"
    try:
        if cfg_file.is_file():
            text = cfg_file.read_text(encoding="utf-8", errors="ignore")
            m = re.search(r'(?m)^\s*XDG_DOWNLOAD_DIR\s*=\s*"?([^"\r\n]+)"?', text)
            if m:
                raw = m.group(1).strip().replace("$HOME", str(Path.home()))
                return Path(os.path.expandvars(os.path.expanduser(raw)))
    except Exception:
        pass
    return None


def resolve_system_downloads_dir() -> Path:
    """Return the user's real OS Downloads directory (honoring Windows custom relocation)."""
    resolved: Path | None = None
    if sys.platform == "win32":
        resolved = _resolve_windows_downloads_dir()
    elif sys.platform == "darwin":
        resolved = _resolve_macos_downloads_dir()
    else:
        resolved = _resolve_linux_downloads_dir()

    if resolved is not None:
        return resolved
    return Path.home() / "Downloads"


def _probe_dir_writable(target_dir: Path) -> tuple[bool, str]:
    """Verify target_dir exists (or can be created safely) and allows creating & deleting a file."""
    try:
        if not target_dir.exists():
            # Avoid creating paths on a missing/unmounted drive root
            anchor = Path(target_dir.anchor) if target_dir.anchor else None
            if anchor is not None and not anchor.exists():
                return False, f"磁盘路径不可访问：{target_dir}"
            target_dir.mkdir(parents=True, exist_ok=True)
        if not target_dir.is_dir():
            return False, f"目标路径不是文件夹：{target_dir}"
        probe = target_dir / f".xxt_write_probe_{os.getpid()}_{int(time.time() * 1000)}.tmp"
        try:
            with open(probe, "wb") as fh:
                fh.write(b"1")
        finally:
            try:
                if probe.exists():
                    probe.unlink()
            except OSError:
                pass
        return True, ""
    except PermissionError as exc:
        if sys.platform == "darwin":
            return False, "未获得 macOS「下载」文件夹写入权限，已自动改存到应用数据目录"
        return False, f"无权写入系统「下载」文件夹（{exc}），已自动改存到应用数据目录"
    except OSError as exc:
        return False, f"无法访问系统「下载」文件夹（{exc}），已自动改存到应用数据目录"


def resolve_writable_update_download_dir() -> tuple[Path, bool, str]:
    """Resolve system Downloads dir; fall back to DATA_DIR/updates if unwritable.

    Returns: (directory, used_fallback, fallback_reason)
    """
    sys_dir = resolve_system_downloads_dir()
    ok, reason = _probe_dir_writable(sys_dir)
    if ok:
        return sys_dir, False, ""

    fallback_dir = DATA_DIR / "updates"
    fallback_dir.mkdir(parents=True, exist_ok=True)
    log.warning(f"系统下载目录不可写 ({sys_dir}): {reason}，降级使用 {fallback_dir}")
    return fallback_dir, True, reason


# ---------------------------------------------------------------------------
# HTTP Helpers (No-auto-redirect handler so we control redirects & sockets)
# ---------------------------------------------------------------------------

class _NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


_NO_REDIRECT_OPENER = urllib.request.build_opener(_NoRedirectHandler())


def _parse_content_range_total(header_val: str | None) -> int:
    raw = (header_val or "").strip()
    if not raw or "/" not in raw:
        return -1
    tail = raw.rsplit("/", 1)[-1].strip()
    if tail == "*" or not tail.isdigit():
        return -1
    return int(tail)


def _open_url_following_redirects(
    initial_url: str,
    *,
    headers: dict[str, str],
    timeout: float,
    max_redirects: int = DEFAULT_MAX_REDIRECTS,
    cancel_event: threading.Event | None = None,
    register_response: Callable[[Any], None] | None = None,
) -> tuple[Any, int, str, Any]:
    """Open URL following redirects manually, returning (resp, status_code, final_url, resp_headers)."""
    current_url = initial_url
    for _ in range(max_redirects + 1):
        if cancel_event is not None and cancel_event.is_set():
            raise InterruptedError("下载已取消")
        req = urllib.request.Request(current_url, headers=dict(headers), method="GET")
        try:
            resp = _NO_REDIRECT_OPENER.open(req, timeout=timeout)
            code = int(getattr(resp, "status", None) or resp.getcode() or 200)
            resp_headers = resp.headers
        except urllib.error.HTTPError as err:
            code = int(err.code)
            resp_headers = err.headers
            if code in REDIRECT_STATUS_CODES:
                loc = (resp_headers.get("Location") or "").strip() if resp_headers else ""
                try:
                    err.close()
                except Exception:
                    pass
                if not loc:
                    raise OSError("重定向地址为空")
                current_url = urllib.parse.urljoin(current_url, loc)
                continue
            try:
                err.close()
            except Exception:
                pass
            raise

        if code in REDIRECT_STATUS_CODES:
            loc = (resp_headers.get("Location") or "").strip() if resp_headers else ""
            try:
                resp.close()
            except Exception:
                pass
            if not loc:
                raise OSError("重定向地址为空")
            current_url = urllib.parse.urljoin(current_url, loc)
            continue

        if register_response is not None:
            register_response(resp)
        return resp, code, current_url, resp_headers

    raise OSError("重定向次数过多")


def _close_response_quietly(resp: Any) -> None:
    if resp is None:
        return
    try:
        # Close underlying socket first so blocked read() unblocks immediately
        fp = getattr(resp, "fp", None)
        raw = getattr(fp, "raw", None) if fp is not None else None
        sock = getattr(raw, "_sock", None) if raw is not None else None
        if sock is not None:
            try:
                sock.close()
            except Exception:
                pass
    except Exception:
        pass
    try:
        resp.close()
    except Exception:
        pass


# ---------------------------------------------------------------------------
# Multi-Threaded Chunked Downloader Engine
# ---------------------------------------------------------------------------

@dataclass
class _ChunkState:
    chunk_id: int
    start: int
    end: int              # inclusive; may be reduced when split for slow-speed boost
    downloaded: int = 0   # committed bytes written starting at `start`
    reserved_end: int = -1  # highest byte index currently being written outside lock
    done: bool = False
    active: bool = False


@dataclass
class DownloadProgress:
    downloaded_bytes: int
    total_bytes: int
    speed_bytes_per_sec: int
    active_threads: int
    boosted: bool


@dataclass
class DownloadResult:
    total_bytes: int
    downloaded_bytes: int
    etag: str
    last_modified: str
    used_multithread: bool
    initial_threads: int
    peak_threads: int
    boosted: bool
    digest: str = ""


class DownloadCancelledError(InterruptedError):
    """Raised when a download is paused or cancelled."""


def _meta_path_for(part_path: Path) -> Path:
    return Path(f"{part_path}.meta.json")


def _validate_resume_chunks(chunks_raw: Any, total_bytes: int) -> list[_ChunkState] | None:
    if not isinstance(chunks_raw, list) or not chunks_raw or total_bytes <= 0:
        return None
    parsed: list[_ChunkState] = []
    for item in chunks_raw:
        if not isinstance(item, dict):
            return None
        try:
            cid = int(item["id"])
            start = int(item["start"])
            end = int(item["end"])
            downloaded = int(item.get("downloaded", 0))
        except (KeyError, TypeError, ValueError):
            return None
        if start < 0 or end < start or end >= total_bytes:
            return None
        length = end - start + 1
        if downloaded < 0 or downloaded > length:
            return None
        parsed.append(
            _ChunkState(
                chunk_id=cid,
                start=start,
                end=end,
                downloaded=downloaded,
                reserved_end=start + downloaded - 1,
                done=(downloaded >= length),
            )
        )
    # Verify disjoint complete coverage of [0, total_bytes - 1]
    parsed.sort(key=lambda c: c.start)
    cursor = 0
    for c in parsed:
        if c.start != cursor:
            return None
        cursor = c.end + 1
    if cursor != total_bytes:
        return None
    return parsed


def _compute_file_hash(file_path: Path, hash_algo: str, cancel_event: threading.Event | None = None) -> str:
    hasher = hashlib.new(hash_algo)
    with open(file_path, "rb") as fh:
        while True:
            if cancel_event is not None and cancel_event.is_set():
                raise DownloadCancelledError("下载已取消")
            buf = fh.read(1024 * 1024)
            if not buf:
                break
            hasher.update(buf)
    return hasher.hexdigest().lower()


def download_file_multithreaded(
    url: str,
    part_path: Path,
    *,
    user_agent: str = "XxtAssistant/2.0",
    expected_total: int = 0,
    hash_algo: str | None = None,
    resume: bool = False,
    cancel_event: threading.Event | None = None,
    on_progress: Callable[[DownloadProgress], None] | None = None,
    connect_timeout: float = DEFAULT_CONNECT_TIMEOUT,
    read_timeout: float = DEFAULT_READ_TIMEOUT,
    slow_boost_enabled: bool = True,
    slow_boost_sustained_sec: float = SLOW_BOOST_SUSTAINED_SEC,
    slow_boost_total_bps: int = SLOW_BOOST_TOTAL_SPEED_BPS,
    slow_boost_per_thread_bps: int = SLOW_BOOST_PER_THREAD_BPS,
    slow_boost_min_remaining: int = SLOW_BOOST_MIN_REMAINING_BYTES,
    min_split_bytes: int = MIN_SPLIT_CHUNK_BYTES,
) -> DownloadResult:
    """Download ``url`` into ``part_path`` using adaptive multi-threaded HTTP Range requests.

    Features:
      - Automatic Range probe (`Range: bytes=0-0`) with seamless single-thread fallback
      - Adaptive thread tiers: <2MB=1, <30MB=4, <=80MB=6, >80MB=8
      - Dynamic slow-speed boost (doubles threads up to hard cap 16 via safe chunk splitting)
      - Rate-limit protection: 429/503 disables boost and backs off cleanly
      - Resumable chunk metadata (`.meta.json`) with ETag/size verification
      - Exact range-coverage & file-size verification before returning
    """
    stop_evt = cancel_event or threading.Event()
    part_path.parent.mkdir(parents=True, exist_ok=True)
    meta_path = _meta_path_for(part_path)

    active_responses_lock = threading.Lock()
    active_responses: set[Any] = set()

    def _register_resp(resp: Any) -> None:
        with active_responses_lock:
            if stop_evt.is_set():
                _close_response_quietly(resp)
                raise DownloadCancelledError("下载已取消")
            active_responses.add(resp)

    def _unregister_resp(resp: Any) -> None:
        with active_responses_lock:
            active_responses.discard(resp)
        _close_response_quietly(resp)

    def _close_all_responses() -> None:
        with active_responses_lock:
            snapshot = list(active_responses)
            active_responses.clear()
        for r in snapshot:
            _close_response_quietly(r)

    base_headers = {
        "User-Agent": user_agent,
        "Accept-Encoding": "identity",
    }

    # 1. Probe Range support, final URL, total size, ETag & Last-Modified
    probe_headers = dict(base_headers)
    probe_headers["Range"] = "bytes=0-0"
    probe_resp = None
    supports_range = False
    total_bytes = expected_total if expected_total > 0 else -1
    final_url = url
    etag = ""
    last_modified = ""

    try:
        try:
            probe_resp, status, final_url, resp_headers = _open_url_following_redirects(
                url,
                headers=probe_headers,
                timeout=connect_timeout,
                cancel_event=stop_evt,
                register_response=_register_resp,
            )
        except urllib.error.HTTPError as err:
            if err.code == 416:
                # 0-byte file or strict Range rejection -> probe cleanly via single-thread GET
                status = 416
                resp_headers = err.headers
                probe_resp = None
            else:
                raise

        if resp_headers is not None:
            etag = (resp_headers.get("ETag") or "").strip()
            last_modified = (resp_headers.get("Last-Modified") or "").strip()

        if status == 206:
            cr_total = _parse_content_range_total(resp_headers.get("Content-Range") if resp_headers else None)
            if cr_total > 0:
                total_bytes = cr_total
                supports_range = True
            _unregister_resp(probe_resp)
            probe_resp = None
        elif status == 200:
            cl = (resp_headers.get("Content-Length") or "").strip() if resp_headers else ""
            if cl.isdigit() and int(cl) > 0:
                total_bytes = int(cl)
            supports_range = False
            # Keep probe_resp open for immediate single-thread download!
        else:
            _unregister_resp(probe_resp)
            probe_resp = None
            if status != 416:
                raise OSError(f"HTTP {status}")
    except DownloadCancelledError:
        _close_all_responses()
        raise
    except InterruptedError:
        _close_all_responses()
        raise DownloadCancelledError("下载已取消")

    initial_threads = compute_initial_threads(total_bytes) if supports_range else 1

    # 2. Single-thread fallback path (server doesn't support Range or file < 2 MB)
    if not supports_range or initial_threads <= 1 or total_bytes <= 0:
        try:
            return _download_single_thread(
                url=final_url,
                part_path=part_path,
                meta_path=meta_path,
                base_headers=base_headers,
                initial_resp=probe_resp,
                known_total=total_bytes,
                supports_range=supports_range,
                etag=etag,
                last_modified=last_modified,
                resume=resume,
                hash_algo=hash_algo,
                stop_evt=stop_evt,
                read_timeout=read_timeout,
                on_progress=on_progress,
                register_resp=_register_resp,
                unregister_resp=_unregister_resp,
                close_all=_close_all_responses,
            )
        finally:
            _close_all_responses()

    # 3. Multi-threaded chunked download path
    if probe_resp is not None:
        _unregister_resp(probe_resp)
        probe_resp = None

    chunks: list[_ChunkState] | None = None
    if resume and part_path.is_file() and meta_path.is_file():
        try:
            meta = json.loads(meta_path.read_text(encoding="utf-8"))
            meta_total = int(meta.get("total_bytes") or -1)
            meta_etag = str(meta.get("etag") or "").strip()
            meta_lm = str(meta.get("last_modified") or "").strip()
            same_size = meta_total == total_bytes and part_path.stat().st_size == total_bytes
            same_validator = True
            if etag and meta_etag:
                same_validator = meta_etag == etag
            elif last_modified and meta_lm:
                same_validator = meta_lm == last_modified
            if same_size and same_validator:
                chunks = _validate_resume_chunks(meta.get("chunks"), total_bytes)
        except Exception:
            chunks = None

    if chunks is None:
        # Fresh download: pre-allocate file to exact total_bytes
        with open(part_path, "wb") as fh:
            fh.truncate(total_bytes)
        chunks = []
        base_len = total_bytes // initial_threads
        rem = total_bytes % initial_threads
        offset = 0
        for idx in range(initial_threads):
            c_len = base_len + (1 if idx < rem else 0)
            if c_len <= 0:
                continue
            chunks.append(
                _ChunkState(
                    chunk_id=idx,
                    start=offset,
                    end=offset + c_len - 1,
                    downloaded=0,
                    reserved_end=offset - 1,
                )
            )
            offset += c_len

    state_lock = threading.Lock()
    next_chunk_id = max((c.chunk_id for c in chunks), default=-1) + 1
    boosted = False
    boost_target = compute_boost_target_threads(initial_threads)
    peak_threads = initial_threads
    rate_limited = False
    fatal_error: list[BaseException] = []
    threads_list: list[threading.Thread] = []

    def _total_downloaded_locked() -> int:
        return sum(c.downloaded for c in chunks)

    def _active_count_locked() -> int:
        return sum(1 for c in chunks if c.active and not c.done)

    def _save_meta_locked() -> None:
        payload = {
            "url": url,
            "total_bytes": total_bytes,
            "etag": etag,
            "last_modified": last_modified,
            "chunks": [
                {
                    "id": c.chunk_id,
                    "start": c.start,
                    "end": c.end,
                    "downloaded": c.downloaded,
                }
                for c in sorted(chunks, key=lambda item: item.start)
            ],
        }
        tmp_meta = Path(f"{meta_path}.tmp")
        try:
            tmp_meta.write_text(json.dumps(payload, ensure_ascii=False), encoding="utf-8")
            os.replace(tmp_meta, meta_path)
        except OSError:
            try:
                if tmp_meta.exists():
                    tmp_meta.unlink()
            except OSError:
                pass

    with state_lock:
        _save_meta_locked()

    def _worker_run(chunk: _ChunkState) -> None:
        nonlocal rate_limited
        attempt = 0
        try:
            with open(part_path, "r+b") as fh:
                while not stop_evt.is_set():
                    with state_lock:
                        if fatal_error:
                            return
                        cursor = chunk.start + chunk.downloaded
                        end = chunk.end
                        if cursor > end:
                            chunk.done = True
                            return
                        chunk.active = True

                    req_headers = dict(base_headers)
                    req_headers["Range"] = f"bytes={cursor}-{end}"
                    resp = None
                    try:
                        resp, code, _, resp_hdrs = _open_url_following_redirects(
                            final_url,
                            headers=req_headers,
                            timeout=connect_timeout,
                            cancel_event=stop_evt,
                            register_response=_register_resp,
                        )
                        if code != 206:
                            if code in RATE_LIMIT_HTTP_CODES:
                                with state_lock:
                                    rate_limited = True
                            raise urllib.error.HTTPError(final_url, code, f"Expected 206, got {code}", resp_hdrs, None)

                        # Validate socket timeout for streaming reads
                        try:
                            fp = getattr(resp, "fp", None)
                            raw = getattr(fp, "raw", None) if fp is not None else None
                            sock = getattr(raw, "_sock", None) if raw is not None else None
                            if sock is not None:
                                sock.settimeout(read_timeout)
                        except Exception:
                            pass

                        attempt = 0
                        while not stop_evt.is_set():
                            with state_lock:
                                if fatal_error:
                                    return
                                cur_pos = chunk.start + chunk.downloaded
                                cur_end = chunk.end
                                rem_bytes = cur_end - cur_pos + 1
                                if rem_bytes <= 0:
                                    chunk.done = True
                                    return

                            data = resp.read(min(DEFAULT_READ_BLOCK_SIZE, rem_bytes))
                            if not data:
                                break

                            with state_lock:
                                if fatal_error or stop_evt.is_set():
                                    return
                                cur_pos = chunk.start + chunk.downloaded
                                cur_end = chunk.end
                                rem_bytes = cur_end - cur_pos + 1
                                if rem_bytes <= 0:
                                    chunk.done = True
                                    return
                                write_len = min(len(data), rem_bytes)
                                chunk.reserved_end = cur_pos + write_len - 1

                            fh.seek(cur_pos)
                            fh.write(data[:write_len] if write_len < len(data) else data)

                            with state_lock:
                                chunk.downloaded += write_len
                                if chunk.start + chunk.downloaded > chunk.end:
                                    chunk.done = True
                                    return

                        # Check if stream ended prematurely before chunk.end
                        with state_lock:
                            if chunk.start + chunk.downloaded > chunk.end:
                                chunk.done = True
                                return
                        raise OSError("分片连接提前断开")

                    except (DownloadCancelledError, InterruptedError):
                        return
                    except urllib.error.HTTPError as err:
                        if err.code in RATE_LIMIT_HTTP_CODES:
                            with state_lock:
                                rate_limited = True
                        retryable = err.code in RETRYABLE_HTTP_CODES
                        attempt += 1
                        if not retryable or attempt > DEFAULT_MAX_CHUNK_RETRIES or stop_evt.is_set():
                            with state_lock:
                                if not fatal_error:
                                    fatal_error.append(OSError(f"HTTP {err.code}"))
                            _close_all_responses()
                            return
                        delay = min(8.0, 1.0 * (2 ** (attempt - 1)))
                        if stop_evt.wait(delay):
                            return
                    except Exception as err:
                        if stop_evt.is_set():
                            return
                        attempt += 1
                        if attempt > DEFAULT_MAX_CHUNK_RETRIES:
                            with state_lock:
                                if not fatal_error:
                                    fatal_error.append(err)
                            _close_all_responses()
                            return
                        delay = min(6.0, 0.8 * (2 ** (attempt - 1)))
                        if stop_evt.wait(delay):
                            return
                    finally:
                        if resp is not None:
                            _unregister_resp(resp)
        finally:
            with state_lock:
                chunk.active = False

    def _spawn_worker_locked(chunk: _ChunkState) -> None:
        nonlocal peak_threads
        chunk.active = True
        t = threading.Thread(target=_worker_run, args=(chunk,), daemon=True)
        threads_list.append(t)
        active_now = _active_count_locked()
        if active_now > peak_threads:
            peak_threads = active_now
        t.start()

    def _try_slow_boost_locked() -> int:
        nonlocal next_chunk_id, boosted
        active_now = _active_count_locked()
        slots = boost_target - active_now
        if slots <= 0:
            boosted = True
            return 0
        spawned = 0
        for _ in range(slots):
            # Pick the active chunk with the largest remaining safe bytes
            best: _ChunkState | None = None
            best_rem = 0
            best_safe_cursor = 0
            for c in chunks:
                if c.done:
                    continue
                safe_cursor = max(c.start + c.downloaded, c.reserved_end + 1)
                rem = c.end - safe_cursor + 1
                if rem >= min_split_bytes * 2 and rem > best_rem:
                    best = c
                    best_rem = rem
                    best_safe_cursor = safe_cursor
            if best is None:
                break
            new_start = best_safe_cursor + (best_rem // 2)
            old_end = best.end
            best.end = new_start - 1
            new_chunk = _ChunkState(
                chunk_id=next_chunk_id,
                start=new_start,
                end=old_end,
                downloaded=0,
                reserved_end=new_start - 1,
            )
            next_chunk_id += 1
            chunks.append(new_chunk)
            _spawn_worker_locked(new_chunk)
            spawned += 1
        if spawned > 0:
            boosted = True
            _save_meta_locked()
        return spawned

    # Launch initial workers for incomplete chunks
    with state_lock:
        for c in list(chunks):
            if not c.done:
                _spawn_worker_locked(c)

    # Monitor loop: progress emission, metadata checkpointing, and slow-speed boost
    speed_samples: list[tuple[float, int]] = []
    last_meta_save = time.monotonic()
    last_emit = 0.0
    slow_since = 0.0

    try:
        while True:
            if stop_evt.is_set():
                _close_all_responses()
                break

            now = time.monotonic()
            with state_lock:
                downloaded = _total_downloaded_locked()
                active_cnt = _active_count_locked()
                all_done = all(c.done for c in chunks)
                has_err = bool(fatal_error)
                is_boosted = boosted
                is_rl = rate_limited

            speed_samples.append((now, downloaded))
            cutoff = now - SPEED_WINDOW_SEC
            while len(speed_samples) > 2 and speed_samples[0][0] < cutoff:
                speed_samples.pop(0)
            if len(speed_samples) >= 2:
                dt = speed_samples[-1][0] - speed_samples[0][0]
                db = speed_samples[-1][1] - speed_samples[0][1]
                speed_bps = int(max(0, db / dt)) if dt > 0.05 else 0
            else:
                speed_bps = 0

            # Periodic metadata persistence for pause/resume safety
            if now - last_meta_save >= META_SAVE_INTERVAL_SEC:
                last_meta_save = now
                with state_lock:
                    _save_meta_locked()

            # Check slow-speed boost eligibility (at most once, never when rate-limited)
            if (
                slow_boost_enabled
                and not is_boosted
                and not is_rl
                and not all_done
                and not has_err
                and active_cnt > 0
                and boost_target > active_cnt
            ):
                remaining_total = max(0, total_bytes - downloaded)
                per_thread_bps = speed_bps / max(1, active_cnt)
                is_slow = (
                    speed_bps > 0
                    and speed_bps < slow_boost_total_bps
                    and per_thread_bps < slow_boost_per_thread_bps
                    and remaining_total >= slow_boost_min_remaining
                )
                if is_slow:
                    if slow_since <= 0.0:
                        slow_since = now
                    elif now - slow_since >= slow_boost_sustained_sec:
                        with state_lock:
                            if not boosted and not rate_limited and not fatal_error:
                                added = _try_slow_boost_locked()
                                if added > 0:
                                    log.info(
                                        f"下载速度较慢 ({speed_bps / 1024:.0f} KB/s)，"
                                        f"已动态扩容 +{added} 线程（当前 {_active_count_locked()} 线程）"
                                    )
                        slow_since = 0.0
                else:
                    slow_since = 0.0

            if on_progress is not None and (now - last_emit >= PROGRESS_EMIT_INTERVAL_SEC or all_done):
                last_emit = now
                with state_lock:
                    cur_active = _active_count_locked()
                    cur_boosted = boosted
                on_progress(
                    DownloadProgress(
                        downloaded_bytes=downloaded,
                        total_bytes=total_bytes,
                        speed_bytes_per_sec=speed_bps,
                        active_threads=max(1, cur_active),
                        boosted=cur_boosted,
                    )
                )

            if all_done or has_err or active_cnt == 0:
                break

            stop_evt.wait(0.15)

        # Wait for all worker threads to finish cleanly
        for t in list(threads_list):
            t.join(timeout=5.0)
    finally:
        _close_all_responses()

    if stop_evt.is_set():
        with state_lock:
            _save_meta_locked()
        raise DownloadCancelledError("下载已暂停或取消")

    with state_lock:
        if fatal_error:
            _save_meta_locked()
            raise fatal_error[0]

        # Strict integrity check: complete disjoint range coverage + exact file size
        sorted_chunks = sorted(chunks, key=lambda c: c.start)
        cursor = 0
        for c in sorted_chunks:
            if c.start != cursor or (c.start + c.downloaded) != (c.end + 1):
                _save_meta_locked()
                raise OSError("分片完整性校验失败，请重试下载")
            cursor = c.end + 1
        if cursor != total_bytes:
            _save_meta_locked()
            raise OSError(f"下载字节数不完整 ({cursor}/{total_bytes})")

    actual_size = part_path.stat().st_size
    if actual_size != total_bytes:
        raise OSError(f"临时文件大小不匹配 ({actual_size}/{total_bytes})")

    # Cleanup metadata file on full completion
    try:
        if meta_path.exists():
            meta_path.unlink()
    except OSError:
        pass

    digest = _compute_file_hash(part_path, hash_algo, cancel_event=stop_evt) if hash_algo else ""

    if on_progress is not None:
        on_progress(
            DownloadProgress(
                downloaded_bytes=total_bytes,
                total_bytes=total_bytes,
                speed_bytes_per_sec=0,
                active_threads=peak_threads,
                boosted=boosted,
            )
        )

    return DownloadResult(
        total_bytes=total_bytes,
        downloaded_bytes=total_bytes,
        etag=etag,
        last_modified=last_modified,
        used_multithread=True,
        initial_threads=initial_threads,
        peak_threads=peak_threads,
        boosted=boosted,
        digest=digest,
    )


def _download_single_thread(
    *,
    url: str,
    part_path: Path,
    meta_path: Path,
    base_headers: dict[str, str],
    initial_resp: Any,
    known_total: int,
    supports_range: bool,
    etag: str,
    last_modified: str,
    resume: bool,
    hash_algo: str | None,
    stop_evt: threading.Event,
    read_timeout: float,
    on_progress: Callable[[DownloadProgress], None] | None,
    register_resp: Callable[[Any], None],
    unregister_resp: Callable[[Any], None],
    close_all: Callable[[], None],
) -> DownloadResult:
    """Single-thread streaming download fallback (supports Range resume when available)."""
    try:
        if meta_path.exists():
            meta_path.unlink()
    except OSError:
        pass

    existing = part_path.stat().st_size if (resume and supports_range and part_path.is_file()) else 0
    resp = initial_resp
    append_mode = False
    total_bytes = known_total

    if existing > 0 and supports_range:
        if resp is not None:
            unregister_resp(resp)
            resp = None
        req_headers = dict(base_headers)
        req_headers["Range"] = f"bytes={existing}-"
        resp, code, _, hdrs = _open_url_following_redirects(
            url,
            headers=req_headers,
            timeout=read_timeout,
            cancel_event=stop_evt,
            register_response=register_resp,
        )
        if code == 206:
            append_mode = True
            cr_total = _parse_content_range_total(hdrs.get("Content-Range") if hdrs else None)
            if cr_total > 0:
                total_bytes = cr_total
        elif code == 200:
            existing = 0
            append_mode = False
            cl = (hdrs.get("Content-Length") or "").strip() if hdrs else ""
            if cl.isdigit() and int(cl) > 0:
                total_bytes = int(cl)
        else:
            unregister_resp(resp)
            raise OSError(f"HTTP {code}")
    elif resp is None:
        resp, code, _, hdrs = _open_url_following_redirects(
            url,
            headers=dict(base_headers),
            timeout=read_timeout,
            cancel_event=stop_evt,
            register_response=register_resp,
        )
        if code not in (200, 206):
            unregister_resp(resp)
            raise OSError(f"HTTP {code}")
        cl = (hdrs.get("Content-Length") or "").strip() if hdrs else ""
        if cl.isdigit() and int(cl) > 0:
            total_bytes = int(cl)

    downloaded = existing if append_mode else 0
    speed_samples: list[tuple[float, int]] = [(time.monotonic(), downloaded)]
    last_emit = 0.0

    try:
        mode = "ab" if append_mode else "wb"
        with open(part_path, mode) as fh:
            while True:
                if stop_evt.is_set():
                    raise DownloadCancelledError("下载已暂停或取消")
                buf = resp.read(DEFAULT_READ_BLOCK_SIZE)
                if not buf:
                    break
                fh.write(buf)
                downloaded += len(buf)
                now = time.monotonic()
                speed_samples.append((now, downloaded))
                cutoff = now - SPEED_WINDOW_SEC
                while len(speed_samples) > 2 and speed_samples[0][0] < cutoff:
                    speed_samples.pop(0)
                if on_progress is not None and now - last_emit >= PROGRESS_EMIT_INTERVAL_SEC:
                    last_emit = now
                    dt = speed_samples[-1][0] - speed_samples[0][0]
                    db = speed_samples[-1][1] - speed_samples[0][1]
                    spd = int(max(0, db / dt)) if dt > 0.05 else 0
                    on_progress(
                        DownloadProgress(
                            downloaded_bytes=downloaded,
                            total_bytes=total_bytes,
                            speed_bytes_per_sec=spd,
                            active_threads=1,
                            boosted=False,
                        )
                    )
    except DownloadCancelledError:
        close_all()
        raise
    finally:
        unregister_resp(resp)

    if total_bytes > 0 and downloaded != total_bytes:
        raise OSError(f"下载不完整 ({downloaded}/{total_bytes})")

    final_total = total_bytes if total_bytes > 0 else downloaded
    digest = _compute_file_hash(part_path, hash_algo, cancel_event=stop_evt) if hash_algo else ""

    if on_progress is not None:
        on_progress(
            DownloadProgress(
                downloaded_bytes=downloaded,
                total_bytes=final_total,
                speed_bytes_per_sec=0,
                active_threads=1,
                boosted=False,
            )
        )

    return DownloadResult(
        total_bytes=final_total,
        downloaded_bytes=downloaded,
        etag=etag,
        last_modified=last_modified,
        used_multithread=False,
        initial_threads=1,
        peak_threads=1,
        boosted=False,
        digest=digest,
    )


# ---------------------------------------------------------------------------
# Desktop In-App Update Download Manager (Windows / macOS)
# ---------------------------------------------------------------------------

_SAFE_FILENAME_RE = re.compile(r"[^A-Za-z0-9._\-\u4e00-\u9fff]+")


def _sanitize_filename(name: str, fallback: str) -> str:
    clean = Path(str(name or "").strip()).name
    clean = _SAFE_FILENAME_RE.sub("_", clean).strip("._ ")
    if not clean or clean in (".", ".."):
        return fallback
    return clean


def _resolve_non_conflicting_dest(directory: Path, filename: str) -> Path:
    """Return destination path inside directory; if existing target is locked/in-use, pick numbered name."""
    candidate = directory / filename
    if not candidate.exists():
        return candidate
    # Try overwriting if writable/unlocked; if locked on Windows, pick "name (N).ext"
    try:
        with open(candidate, "ab"):
            pass
        return candidate
    except OSError:
        stem = candidate.stem
        suffix = candidate.suffix
        for idx in range(1, 50):
            alt = directory / f"{stem} ({idx}){suffix}"
            if not alt.exists():
                return alt
        return candidate


class DesktopUpdateDownloadManager:
    """Manages in-app multi-threaded downloads of Windows (.exe) and macOS (.dmg) installers."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._records: list[dict[str, Any]] = []
        self._cancel_events: dict[str, threading.Event] = {}
        self._threads: dict[str, threading.Thread] = {}
        self._part_paths: dict[str, Path] = {}

    def get_records(self) -> list[dict[str, Any]]:
        with self._lock:
            return [dict(r) for r in self._records]

    def _find_idx_locked(self, rec_id: str) -> int:
        for i, r in enumerate(self._records):
            if r.get("id") == rec_id:
                return i
        return -1

    def _replace_or_append_locked(self, record: dict[str, Any]) -> None:
        idx = self._find_idx_locked(record["id"])
        if idx >= 0:
            self._records[idx] = record
        else:
            self._records.append(record)

    def _emit_state(self, just_completed: dict[str, Any] | None = None) -> None:
        payload: dict[str, Any] = {"records": self.get_records()}
        if just_completed is not None:
            payload["just_completed"] = dict(just_completed)
        event_bus.publish("app_update_download", payload)

    def start_download(
        self,
        *,
        url: str,
        version: str = "",
        filename: str = "",
        display_name: str = "",
        record_id: str = "main",
        expected_size: int = 0,
    ) -> tuple[bool, str, dict[str, Any]]:
        is_mac = sys.platform == "darwin"
        default_name = (
            f"XXTAssistant_v{version}_arm64_macOS.dmg"
            if (is_mac and version)
            else ("XXTAssistant-macOS.dmg" if is_mac else (
                f"XXTAssistant_v{version}_x64_Windows.exe" if version else "XXTAssistant-Windows.exe"
            ))
        )
        safe_filename = _sanitize_filename(filename or urllib.parse.unquote(urllib.parse.urlparse(url).path.rsplit("/", 1)[-1]), default_name)
        label = display_name.strip() or ("XXT助手 macOS 主程序" if is_mac else "XXT助手 Windows 主程序")

        save_dir, used_fallback, fallback_reason = resolve_writable_update_download_dir()
        part_path = save_dir / f"{safe_filename}.xxtdownload"

        with self._lock:
            existing_idx = self._find_idx_locked(record_id)
            if existing_idx >= 0 and self._records[existing_idx].get("status") == "DOWNLOADING":
                return True, "正在下载中", dict(self._records[existing_idx])
            old_evt = self._cancel_events.get(record_id)
            if old_evt is not None:
                old_evt.set()
            prev_thread = self._threads.get(record_id)

            cancel_evt = threading.Event()
            self._cancel_events[record_id] = cancel_evt
            self._part_paths[record_id] = part_path

            rec = {
                "id": record_id,
                "displayName": label,
                "version": str(version or "").strip().lstrip("vV"),
                "url": url,
                "filename": safe_filename,
                "status": "DOWNLOADING",
                "progress": 0,
                "downloadedBytes": 0,
                "totalBytes": int(expected_size or 0) if expected_size > 0 else -1,
                "speedBytesPerSec": 0,
                "threads": 0,
                "boosted": False,
                "filePath": "",
                "saveDir": str(save_dir),
                "usedFallbackDir": used_fallback,
                "fallbackReason": fallback_reason,
                "error": "",
            }
            self._replace_or_append_locked(rec)
            t = threading.Thread(
                target=self._run_download,
                args=(record_id, url, save_dir, safe_filename, part_path, cancel_evt, False, prev_thread),
                daemon=True,
            )
            self._threads[record_id] = t

        self._emit_state()
        t.start()
        msg = fallback_reason if used_fallback else f"开始下载 {label}"
        return True, msg, rec

    def pause(self, record_id: str) -> tuple[bool, str]:
        with self._lock:
            idx = self._find_idx_locked(record_id)
            if idx < 0:
                return False, "未找到下载记录"
            rec = self._records[idx]
            if rec.get("status") != "DOWNLOADING":
                return True, "当前未在下载"
            rec["status"] = "PAUSED"
            rec["speedBytesPerSec"] = 0
            rec["error"] = ""
            evt = self._cancel_events.get(record_id)
            if evt is not None:
                evt.set()
        self._emit_state()
        return True, "已暂停下载"

    def resume(self, record_id: str) -> tuple[bool, str]:
        with self._lock:
            idx = self._find_idx_locked(record_id)
            if idx < 0:
                return False, "未找到下载记录"
            rec = self._records[idx]
            if rec.get("status") not in ("PAUSED", "FAILED"):
                return True, "无需继续"
            old_evt = self._cancel_events.get(record_id)
            if old_evt is not None:
                old_evt.set()
            prev_thread = self._threads.get(record_id)
            save_dir = Path(rec.get("saveDir") or "")
            if not save_dir or not _probe_dir_writable(save_dir)[0]:
                save_dir, used_fallback, fallback_reason = resolve_writable_update_download_dir()
                rec["saveDir"] = str(save_dir)
                rec["usedFallbackDir"] = used_fallback
                rec["fallbackReason"] = fallback_reason
            filename = str(rec.get("filename") or "XXTAssistant_update.bin")
            part_path = save_dir / f"{filename}.xxtdownload"
            cancel_evt = threading.Event()
            self._cancel_events[record_id] = cancel_evt
            self._part_paths[record_id] = part_path
            rec["status"] = "DOWNLOADING"
            rec["error"] = ""
            rec["speedBytesPerSec"] = 0
            t = threading.Thread(
                target=self._run_download,
                args=(record_id, str(rec.get("url") or ""), save_dir, filename, part_path, cancel_evt, True, prev_thread),
                daemon=True,
            )
            self._threads[record_id] = t
        self._emit_state()
        t.start()
        return True, "已继续下载"

    def retry(self, record_id: str) -> tuple[bool, str]:
        with self._lock:
            idx = self._find_idx_locked(record_id)
            if idx < 0:
                return False, "未找到下载记录"
            rec = dict(self._records[idx])
        status = rec.get("status")
        if status == "DOWNLOADING":
            return True, "正在下载中"
        if status == "PAUSED":
            return self.resume(record_id)
        ok, msg, _ = self.start_download(
            url=str(rec.get("url") or ""),
            version=str(rec.get("version") or ""),
            filename=str(rec.get("filename") or ""),
            display_name=str(rec.get("displayName") or ""),
            record_id=record_id,
        )
        return ok, msg

    def delete(self, record_id: str) -> tuple[bool, str]:
        part_path: Path | None = None
        file_path_str = ""
        worker_thread: threading.Thread | None = None
        with self._lock:
            idx = self._find_idx_locked(record_id)
            if idx < 0:
                return False, "未找到下载记录"
            rec = self._records.pop(idx)
            file_path_str = str(rec.get("filePath") or "")
            part_path = self._part_paths.pop(record_id, None)
            evt = self._cancel_events.pop(record_id, None)
            if evt is not None:
                evt.set()
            worker_thread = self._threads.pop(record_id, None)

        if worker_thread is not None and worker_thread.is_alive():
            worker_thread.join(timeout=2.0)

        # Delete ONLY our own temp files and exact downloaded target file — never touch user files
        if part_path is not None:
            for p in (part_path, _meta_path_for(part_path)):
                try:
                    if p.is_file():
                        p.unlink()
                except OSError:
                    pass
        if file_path_str:
            try:
                fp = Path(file_path_str)
                if fp.is_file():
                    fp.unlink()
            except OSError:
                pass

        self._emit_state()
        return True, "已删除下载记录"

    def reveal_file(self, record_id: str) -> tuple[bool, str]:
        with self._lock:
            idx = self._find_idx_locked(record_id)
            if idx < 0:
                return False, "未找到下载记录"
            rec = dict(self._records[idx])
        target_str = str(rec.get("filePath") or "").strip()
        save_dir_str = str(rec.get("saveDir") or "").strip()
        target = Path(target_str) if target_str else None
        save_dir = Path(save_dir_str) if save_dir_str else None

        try:
            if sys.platform == "win32":
                if target and target.is_file():
                    subprocess.Popen(["explorer", "/select,", str(target)])
                    return True, "已在资源管理器中定位文件"
                if save_dir and save_dir.is_dir():
                    os.startfile(str(save_dir))
                    return True, "已打开下载文件夹"
            elif sys.platform == "darwin":
                if target and target.is_file():
                    subprocess.Popen(["open", "-R", str(target)])
                    return True, "已在访达中定位文件"
                if save_dir and save_dir.is_dir():
                    subprocess.Popen(["open", str(save_dir)])
                    return True, "已打开下载文件夹"
            else:
                open_dir = target.parent if (target and target.is_file()) else save_dir
                if open_dir and open_dir.is_dir():
                    subprocess.Popen(["xdg-open", str(open_dir)])
                    return True, "已打开下载文件夹"
        except Exception as exc:
            return False, f"打开文件夹失败：{exc}"
        return False, "文件或文件夹不存在"

    def launch_installer(self, record_id: str, bridge: Any | None = None, exit_app: bool = True) -> tuple[bool, str]:
        with self._lock:
            idx = self._find_idx_locked(record_id)
            if idx < 0:
                return False, "未找到下载记录"
            rec = dict(self._records[idx])

        if rec.get("status") != "COMPLETED":
            return False, "安装包尚未下载完成"

        file_path = Path(str(rec.get("filePath") or ""))
        if not file_path.is_file():
            with self._lock:
                idx2 = self._find_idx_locked(record_id)
                if idx2 >= 0:
                    self._records[idx2]["status"] = "FAILED"
                    self._records[idx2]["progress"] = 0
                    self._records[idx2]["error"] = "安装包已不存在"
            self._emit_state()
            return False, "安装包已不存在，请点击重试重新下载"

        try:
            if sys.platform == "win32":
                # os.startfile uses ShellExecuteW so UAC elevation prompt works seamlessly
                os.startfile(str(file_path))
            elif sys.platform == "darwin":
                subprocess.Popen(
                    ["open", str(file_path)],
                    stdin=subprocess.DEVNULL,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                    start_new_session=True,
                )
            else:
                subprocess.Popen(
                    ["xdg-open", str(file_path)],
                    stdin=subprocess.DEVNULL,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                    start_new_session=True,
                )
        except Exception as exc:
            return False, f"启动安装程序失败：{exc}"

        if exit_app and bridge is not None:
            exit_fn = getattr(bridge, "request_app_exit", None)
            if callable(exit_fn):
                def _delayed_exit() -> None:
                    time.sleep(0.45)
                    try:
                        exit_fn()
                    except Exception:
                        pass

                threading.Thread(target=_delayed_exit, daemon=True).start()

        return True, "已启动安装程序"

    def shutdown(self) -> None:
        """Cancel all active downloads cleanly on application exit."""
        with self._lock:
            evts = list(self._cancel_events.values())
            threads = list(self._threads.values())
            parts = list(self._part_paths.items())
            status_by_id = {r.get("id"): r.get("status") for r in self._records}
        for evt in evts:
            evt.set()
        for t in threads:
            if t.is_alive():
                t.join(timeout=1.5)
        # Clean up non-paused incomplete temp files so Downloads folder stays clean
        for rid, part_path in parts:
            if status_by_id.get(rid) == "DOWNLOADING":
                for p in (part_path, _meta_path_for(part_path)):
                    try:
                        if p.is_file():
                            p.unlink()
                    except OSError:
                        pass

    def _run_download(
        self,
        record_id: str,
        url: str,
        save_dir: Path,
        filename: str,
        part_path: Path,
        cancel_evt: threading.Event,
        resume: bool,
        prev_thread: threading.Thread | None = None,
    ) -> None:
        if prev_thread is not None and prev_thread is not threading.current_thread() and prev_thread.is_alive():
            prev_thread.join(timeout=5.0)
        if cancel_evt.is_set():
            return
        def _on_progress(prog: DownloadProgress) -> None:
            pct = (
                max(0, min(100, int(prog.downloaded_bytes * 100 / prog.total_bytes)))
                if prog.total_bytes > 0
                else 0
            )
            with self._lock:
                if self._cancel_events.get(record_id) is not cancel_evt:
                    return
                idx = self._find_idx_locked(record_id)
                if idx < 0 or self._records[idx].get("status") != "DOWNLOADING":
                    return
                r = self._records[idx]
                r["downloadedBytes"] = prog.downloaded_bytes
                r["totalBytes"] = prog.total_bytes
                r["progress"] = pct
                r["speedBytesPerSec"] = prog.speed_bytes_per_sec
                r["threads"] = prog.active_threads
                r["boosted"] = prog.boosted
            self._emit_state()

        try:
            if not resume:
                for p in (part_path, _meta_path_for(part_path)):
                    try:
                        if p.is_file():
                            p.unlink()
                    except OSError:
                        pass

            ua_plat = "macOS" if sys.platform == "darwin" else "Windows"
            res = download_file_multithreaded(
                url,
                part_path,
                user_agent=f"XxtAssistant-{ua_plat}/2.0",
                resume=resume,
                cancel_event=cancel_evt,
                on_progress=_on_progress,
            )

            if cancel_evt.is_set():
                return

            dest_path = _resolve_non_conflicting_dest(save_dir, filename)
            try:
                os.replace(part_path, dest_path)
            except OSError:
                shutil.copy2(part_path, dest_path)
                try:
                    part_path.unlink()
                except OSError:
                    pass

            completed_snapshot: dict[str, Any] | None = None
            with self._lock:
                if self._cancel_events.get(record_id) is not cancel_evt:
                    return
                idx = self._find_idx_locked(record_id)
                if idx >= 0:
                    r = self._records[idx]
                    r["status"] = "COMPLETED"
                    r["progress"] = 100
                    r["downloadedBytes"] = res.downloaded_bytes
                    r["totalBytes"] = res.total_bytes
                    r["speedBytesPerSec"] = 0
                    r["threads"] = res.peak_threads
                    r["boosted"] = res.boosted
                    r["filePath"] = str(dest_path)
                    r["filename"] = dest_path.name
                    r["error"] = ""
                    completed_snapshot = dict(r)
            event_bus.emit_log(
                f"更新安装包已下载完成：{dest_path}（{res.peak_threads} 线程"
                f"{'，已触发慢速扩容' if res.boosted else ''}）"
            )
            self._emit_state(just_completed=completed_snapshot)

        except DownloadCancelledError:
            with self._lock:
                idx = self._find_idx_locked(record_id)
                is_paused = idx >= 0 and self._records[idx].get("status") == "PAUSED"
            if not is_paused:
                for p in (part_path, _meta_path_for(part_path)):
                    try:
                        if p.is_file():
                            p.unlink()
                    except OSError:
                        pass
        except Exception as exc:
            if cancel_evt.is_set():
                return
            for p in (part_path, _meta_path_for(part_path)):
                try:
                    if p.is_file():
                        p.unlink()
                except OSError:
                    pass
            short_err = str(exc).strip().splitlines()[0][:140] if str(exc).strip() else "下载失败"
            with self._lock:
                if self._cancel_events.get(record_id) is not cancel_evt:
                    return
                idx = self._find_idx_locked(record_id)
                if idx >= 0:
                    r = self._records[idx]
                    r["status"] = "FAILED"
                    r["speedBytesPerSec"] = 0
                    r["error"] = short_err
            log.warning(f"桌面端更新下载失败: {short_err}")
            self._emit_state()


desktop_update_downloader = DesktopUpdateDownloadManager()
