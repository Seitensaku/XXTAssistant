"""Pure standard-library local HTTP + SSE server serving neo/web/ and /api/*."""

from __future__ import annotations

import base64
import hmac
import json
import mimetypes
import os
import platform
import plistlib
import queue
import re
import sys
import threading
import time
import urllib.request
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, unquote, urlparse

from .ai_engine import (
    OPENAI_API_SPECS,
    _fetch_openai_api_models_with_profiles,
    check_api_provider_status,
    check_deepseek_status,
    clear_all_ai_engine_session_health,
    clear_cli_engine_session_health,
    fetch_available_models,
    get_active_ai_engine_status,
    get_all_cached_api_profiles_by_target,
    mark_api_engine_session_healthy,
    mark_cli_engine_session_healthy,
    pick_preferred_api_model,
    pick_preferred_deepseek_model,
    probe_api_model_thinking_profile,
    recognize_gesture_from_image,
)
from .bridge import CHAOXING_HOME_URL, PipelineController
from .cli_manager import (
    CLI_DISPLAY_NAMES,
    CLI_STATUS_TIMEOUT_SEC,
    agy_daemon,
    check_cli_status,
    cli_auth_manager,
    cli_installer,
    get_installed_cli_versions,
    get_local_cli_auth_hint,
    get_portable_cli_path,
    invoke_cli_prompt,
    uninstall_portable_cli,
)
from .config import (
    append_sign_history,
    delete_saved_account,
    delete_sign_location,
    get_codex_defaults,
    get_presets_payload,
    group_agy_models,
    load_config,
    load_sign_history,
    save_config,
    set_cached_agy_models,
    upsert_saved_account,
    upsert_sign_location,
)
from .downloader import desktop_update_downloader
from .exam_overlay_engine import (
    cancel_exam_overlay_batch,
    get_exam_overlay_batch_status,
    solve_exam_overlay,
    start_exam_overlay_batch,
)
from .paths import (
    DATA_DIR,
    LOG_FILE,
    NEO_ROOT,
    QUESTION_CACHE_FILE,
    WEB_DIR,
    event_bus,
    mask_account,
    mask_secret,
    sanitize_log_text,
)
from .sign_engine import (
    ChaoxingSignClient,
    locate_current_position,
    parse_lat_lon,
    search_chinese_places,
)

from .wallpaper import (
    current_summary as wallpaper_current_summary,
    custom_file as wallpaper_custom_file,
    item_file as wallpaper_item_file,
    preview_file as wallpaper_preview_file,
    public_summary as wallpaper_summary,
    save_custom as wallpaper_save_custom,
    scan as scan_wallpapers,
)


_EXAM_BRIDGE_TOKEN_LOCK = threading.Lock()
_EXAM_BRIDGE_TOKEN: str | None = None

WINDOWS_VERSIONS_JSON_URL = "https://xxt.reistone.top/download/files/versions.json"
WINDOWS_UPDATE_ASSET_KEY = "XXTAssistant-Windows.exe"
WINDOWS_UPDATE_FALLBACK_URL = "https://xxt.reistone.top/download/files/XXTAssistant-Windows.exe"
MACOS_UPDATE_ASSET_KEY = "XXTAssistant-macOS.dmg"
MACOS_UPDATE_FALLBACK_URL = "https://xxt.reistone.top/download/files/XXTAssistant-macOS.dmg"
_WINDOWS_UPDATE_ALLOWED_PREFIX = "https://xxt.reistone.top/download/files/"
_WINDOWS_EXE_NAME_RE = re.compile(
    r"^xxtassistant[_-]v?[\d.]+[_-]x64[_-](?:windows|installer)\.exe$",
    re.IGNORECASE,
)
_MACOS_DMG_NAME_RE = re.compile(
    r"^xxtassistant[_-]v?[\d.]+[_-](?:arm64|universal|x64)[_-]macos\.dmg$",
    re.IGNORECASE,
)


def get_local_app_version() -> str:
    # Packaged macOS .app puts APP_VERSION in Contents/Info.plist (NEO_ROOT is Contents/Resources)
    if sys.platform == "darwin":
        info_plist = NEO_ROOT.parent / "Info.plist"
        if info_plist.is_file():
            try:
                with info_plist.open("rb") as fp:
                    plist_data = plistlib.load(fp)
                raw_ver = str(
                    plist_data.get("CFBundleShortVersionString")
                    or plist_data.get("CFBundleVersion")
                    or ""
                ).strip().lstrip("vV")
                m_plist = re.match(r"([0-9]+(?:\.[0-9]+){1,3})", raw_ver)
                if m_plist:
                    return m_plist.group(1)
            except Exception:
                pass

    pyproject = NEO_ROOT / "pyproject.toml"
    try:
        text = pyproject.read_text(encoding="utf-8")
    except OSError:
        return "0.0.0"
    m = re.search(r'(?m)^\s*version\s*=\s*"([0-9]+(?:\.[0-9]+){1,3})"', text)
    return m.group(1) if m else "0.0.0"


def compare_semver(remote: str, local: str) -> int:
    def _parts(raw: str) -> list[int]:
        clean = str(raw or "").strip().lstrip("vV")
        if not clean:
            return [0]
        out: list[int] = []
        for seg in clean.split("."):
            dm = re.match(r"(\d+)", seg)
            out.append(int(dm.group(1)) if dm else 0)
        return out

    rp = _parts(remote)
    lp = _parts(local)
    max_len = max(len(rp), len(lp))
    for i in range(max_len):
        rv = rp[i] if i < len(rp) else 0
        lv = lp[i] if i < len(lp) else 0
        if rv != lv:
            return 1 if rv > lv else -1
    return 0


def check_desktop_app_update(
    timeout_sec: int = 10,
    platform_name: str | None = None,
) -> dict[str, Any]:
    plat = platform_name or sys.platform
    is_mac = plat == "darwin"
    asset_key = MACOS_UPDATE_ASSET_KEY if is_mac else WINDOWS_UPDATE_ASSET_KEY
    asset_re = _MACOS_DMG_NAME_RE if is_mac else _WINDOWS_EXE_NAME_RE
    fallback_url = MACOS_UPDATE_FALLBACK_URL if is_mac else WINDOWS_UPDATE_FALLBACK_URL
    ua_platform = "macOS" if is_mac else "Windows"
    resp_platform = "macos" if is_mac else "windows"
    app_name = "XXT助手 macOS 主程序" if is_mac else "XXT助手 Windows 主程序"

    local_ver = get_local_app_version()
    req = urllib.request.Request(
        WINDOWS_VERSIONS_JSON_URL,
        headers={
            "Accept": "application/json",
            "User-Agent": f"XxtAssistant-{ua_platform}/{local_ver}",
        },
        method="GET",
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout_sec) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
        data = json.loads(raw)
    except Exception as e:
        return {
            "ok": False,
            "platform": resp_platform,
            "app_name": app_name,
            "current_version": local_ver,
            "update_available": False,
            "error": str(e),
        }

    latest_summary = str((data or {}).get("latest_summary") or "").strip()
    files = data.get("files") if isinstance(data, dict) else None
    if not isinstance(files, dict):
        files = {}
    entry = files.get(asset_key)
    if not isinstance(entry, dict):
        for fname, val in files.items():
            if isinstance(val, dict) and asset_re.match(str(fname)):
                entry = val
                break

    if not isinstance(entry, dict):
        return {
            "ok": True,
            "platform": resp_platform,
            "app_name": app_name,
            "current_version": local_ver,
            "latest_version": str((data or {}).get("latest_version") or "").lstrip("vV"),
            "latest_summary": latest_summary,
            "update_available": False,
            "filename": "",
            "download_url": fallback_url,
        }

    remote_ver = str(entry.get("version") or entry.get("tag") or "").strip().lstrip("vV")
    filename = str(entry.get("filename") or "").strip()
    download_url = str(entry.get("url") or "").strip() or fallback_url
    update_available = bool(remote_ver and compare_semver(remote_ver, local_ver) > 0)
    return {
        "ok": True,
        "platform": resp_platform,
        "app_name": app_name,
        "current_version": local_ver,
        "latest_version": remote_ver,
        "latest_summary": latest_summary,
        "update_available": update_available,
        "filename": filename,
        "download_url": download_url,
    }


def check_windows_app_update(timeout_sec: int = 10) -> dict[str, Any]:
    return check_desktop_app_update(timeout_sec=timeout_sec, platform_name="win32")


def set_exam_bridge_token(token: str | None) -> str:
    """Set or clear the process-level Bearer token required for /api/exam_overlay/*."""
    global _EXAM_BRIDGE_TOKEN
    with _EXAM_BRIDGE_TOKEN_LOCK:
        if token is None:
            _EXAM_BRIDGE_TOKEN = None
            return (os.environ.get("NEO_EXAM_BRIDGE_TOKEN") or "").strip()
        cleaned = str(token).strip()
        _EXAM_BRIDGE_TOKEN = cleaned
        return cleaned


def get_exam_bridge_token() -> str:
    """Return the active exam bridge token (explicit process value or NEO_EXAM_BRIDGE_TOKEN env)."""
    with _EXAM_BRIDGE_TOKEN_LOCK:
        if _EXAM_BRIDGE_TOKEN is not None:
            return _EXAM_BRIDGE_TOKEN
    return (os.environ.get("NEO_EXAM_BRIDGE_TOKEN") or "").strip()


def _mask_secret(value: str, head: int = 3, tail: int = 4) -> str:
    return mask_secret(value, head=head, tail=tail, empty_placeholder="(未配置)")


def _build_debug_log_bundle(controller: PipelineController) -> tuple[str, str]:
    """Assemble a single sanitized debug log file combining runtime state and the unified 10 MB app.log."""
    now_str = time.strftime("%Y-%m-%d %H:%M:%S")
    filename = f"XxtAssistant_debug_{time.strftime('%Y%m%d_%H%M%S')}.log"
    cfg = load_config()
    page_mode = controller.get_page_mode() or {}
    task_state = controller.get_task_state() or {}
    saved_accounts = cfg.get("saved_accounts") or []
    masked_accounts = [
        _mask_secret(str(acc.get("username") or ""), 3, 2)
        for acc in saved_accounts
        if isinstance(acc, dict) and str(acc.get("username") or "").strip()
    ]
    sign_locations = cfg.get("sign_locations") or []

    sanitized_cfg = {
        "ai_provider": cfg.get("ai_provider", ""),
        "deepseek_api_key": _mask_secret(str(cfg.get("deepseek_api_key") or ""), 4, 4),
        "deepseek_model": cfg.get("deepseek_model", ""),
        "deepseek_reasoning_effort": cfg.get("deepseek_reasoning_effort", ""),
        "qwen_api_key": _mask_secret(str(cfg.get("qwen_api_key") or ""), 4, 4),
        "qwen_model": cfg.get("qwen_model", ""),
        "qwen_reasoning_effort": cfg.get("qwen_reasoning_effort", ""),
        "zhipu_api_key": _mask_secret(str(cfg.get("zhipu_api_key") or ""), 4, 4),
        "zhipu_model": cfg.get("zhipu_model", ""),
        "zhipu_reasoning_effort": cfg.get("zhipu_reasoning_effort", ""),
        "doubao_api_key": _mask_secret(str(cfg.get("doubao_api_key") or ""), 4, 4),
        "doubao_model": cfg.get("doubao_model", ""),
        "doubao_reasoning_effort": cfg.get("doubao_reasoning_effort", ""),
        "kimi_api_key": _mask_secret(str(cfg.get("kimi_api_key") or ""), 4, 4),
        "kimi_model": cfg.get("kimi_model", ""),
        "kimi_reasoning_effort": cfg.get("kimi_reasoning_effort", ""),
        "minimax_region": cfg.get("minimax_region", "cn"),
        "minimax_api_key": _mask_secret(str(cfg.get("minimax_api_key") or ""), 4, 4),
        "minimax_model": cfg.get("minimax_model", ""),
        "minimax_reasoning_effort": cfg.get("minimax_reasoning_effort", ""),
        "custom_base_url": cfg.get("custom_base_url", ""),
        "custom_api_key": _mask_secret(str(cfg.get("custom_api_key") or ""), 4, 4),
        "custom_model": cfg.get("custom_model", ""),
        "custom_vision": bool(cfg.get("custom_vision", True)),
        "agy_source": cfg.get("agy_source", ""),
        "agy_model": cfg.get("agy_model", ""),
        "agy_effort": cfg.get("agy_effort", ""),
        "claude_source": cfg.get("claude_source", ""),
        "claude_model": cfg.get("claude_model", ""),
        "claude_effort": cfg.get("claude_effort", ""),
        "codex_source": cfg.get("codex_source", ""),
        "codex_model": cfg.get("codex_model", ""),
        "codex_effort": cfg.get("codex_effort", ""),
        "browser_muted": bool(controller.bridge.get_muted()),
        "onboarding_completed": bool(cfg.get("onboarding_completed", False)),
        "saved_accounts_count": len(masked_accounts),
        "saved_accounts_masked": masked_accounts,
        "sign_locations_count": len(sign_locations) if isinstance(sign_locations, list) else 0,
    }

    lines: list[str] = [
        "============================================================",
        "XXT助手 调试日志",
        "============================================================",
        f"导出时间: {now_str}",
        f"操作系统: {platform.platform()}",
        f"Python 版本: {sys.version.split()[0]}",
        f"运行壳层: {controller.bridge.platform_name}",
        f"当前登录账号: {_mask_secret(controller.get_active_account() or '', 3, 2)}",
        f"当前页面 URL: {sanitize_log_text(controller.bridge.get_url() or '')}",
        f"页面模式: {page_mode.get('mode', 'other')} / {page_mode.get('label', '')} / {page_mode.get('detail', '')}",
        f"任务状态: running={bool(task_state.get('running'))}, stage={task_state.get('stage', '')}, label={task_state.get('stage_label', '')}",
        f"软件静音: {'开启' if controller.bridge.get_muted() else '关闭'}",
        "",
        "--- 脱敏配置摘要 ---",
        json.dumps(sanitized_cfg, ensure_ascii=False, indent=2),
    ]

    if QUESTION_CACHE_FILE.exists():
        try:
            qcache = json.loads(QUESTION_CACHE_FILE.read_text(encoding="utf-8"))
            if isinstance(qcache, dict):
                raw_meta = qcache.get("meta")
                safe_meta = (
                    {k: sanitize_log_text(v) if isinstance(v, str) else v for k, v in raw_meta.items()}
                    if isinstance(raw_meta, dict)
                    else {}
                )
                q_summary = {
                    "updated_at": qcache.get("updated_at", ""),
                    "meta": safe_meta,
                    "total_questions": qcache.get("total_questions", 0),
                    "total_batches": qcache.get("total_batches", 0),
                    "answered_count": len(qcache.get("answers") or {}),
                }
                lines.extend(
                    [
                        "",
                        "--- 最近一次做题缓存摘要 ---",
                        json.dumps(q_summary, ensure_ascii=False, indent=2),
                    ]
                )
        except Exception as e:
            lines.extend(["", f"--- 最近一次做题缓存摘要（读取失败: {e}）---"])

    lines.append("")
    lines.append("--- 统一日志文件 (data/logs/app.log，上限 10 MB) ---")
    file_log = ""
    if LOG_FILE.exists():
        try:
            file_log = sanitize_log_text(LOG_FILE.read_text(encoding="utf-8", errors="replace").strip())
            lines.append(file_log or "(app.log 为空)")
        except Exception as e:
            lines.append(f"(读取 app.log 失败: {e})")
    else:
        lines.append("(尚未生成 app.log)")

    if not file_log:
        recent = event_bus.get_recent_logs()
        lines.append("")
        lines.append(f"--- 实时运行面板日志缓存（共 {len(recent)} 条）---")
        if recent:
            for item in recent:
                ts = str(item.get("ts") or "--:--:--")
                data = item.get("data") or {}
                lvl = str(data.get("level") or "info").upper()
                msg = sanitize_log_text(str(data.get("message") or ""))
                lines.append(f"[{ts}] [{lvl}] {msg}")
        else:
            lines.append("(当前运行面板无日志)")

    lines.append("")
    return filename, "\n".join(lines)


class NeoAppServer:
    """Local HTTP/SSE server shared by Windows WebView2, Android WebView, iOS WKWebView, and browsers."""

    def __init__(self, controller: PipelineController, host: str = "127.0.0.1", port: int = 0) -> None:
        self.controller = controller
        self.host = host
        self.port = port
        self._httpd: ThreadingHTTPServer | None = None
        self._thread: threading.Thread | None = None

    @property
    def url(self) -> str:
        return f"http://{self.host}:{self.port}"

    def start(self) -> str:
        server_ref = self

        class Handler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, format: str, *args: Any) -> None:
                return

            def _send_json(self, data: Any, status: int = 200) -> None:
                body = json.dumps(data, ensure_ascii=False).encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Length", str(len(body)))
                self.send_header("Cache-Control", "no-store")
                self.send_header("Access-Control-Allow-Origin", "*")
                self.end_headers()
                self.wfile.write(body)

            def _read_json(self) -> dict[str, Any]:
                length = int(self.headers.get("Content-Length") or "0")
                if length <= 0:
                    return {}
                raw = self.rfile.read(length).decode("utf-8", errors="replace")
                if not raw.strip():
                    return {}
                obj = json.loads(raw)
                return obj if isinstance(obj, dict) else {}

            def do_OPTIONS(self) -> None:
                self.send_response(HTTPStatus.NO_CONTENT)
                self.send_header("Access-Control-Allow-Origin", "*")
                self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
                self.send_header("Access-Control-Allow-Headers", "Content-Type, Authorization")
                self.send_header("Content-Length", "0")
                self.end_headers()

            def _is_exam_overlay_authorized(self) -> bool:
                expected = get_exam_bridge_token()
                if not expected:
                    return True
                auth = (self.headers.get("Authorization") or "").strip()
                if not auth.lower().startswith("bearer "):
                    return False
                supplied = auth[7:].strip()
                return bool(supplied) and hmac.compare_digest(supplied, expected)

            def do_GET(self) -> None:
                parsed = urlparse(self.path)
                path = parsed.path

                if path == "/api/bootstrap":
                    cfg = load_config()
                    portable = {
                        k: get_portable_cli_path(k).exists() for k in CLI_DISPLAY_NAMES.keys()
                    }
                    cli_auth_hints = {
                        k: get_local_cli_auth_hint(k, cfg) for k in CLI_DISPLAY_NAMES.keys()
                    }
                    acc_status = server_ref.controller.get_account_status(fast_cookie_check=True)
                    if (
                        not acc_status["logged_in"]
                        and server_ref.controller.bridge.is_available()
                        and not acc_status["switching"]
                    ):
                        threading.Thread(
                            target=server_ref.controller._probe_logged_in_account,
                            daemon=True,
                        ).start()
                    self._send_json(
                        {
                            "ok": True,
                            "config": cfg,
                            "app_version": get_local_app_version(),
                            "desktop_update_supported": sys.platform in ("win32", "darwin"),
                            "desktop_update_downloads": desktop_update_downloader.get_records(),
                            "presets": get_presets_payload(cli_auth_hints=cli_auth_hints),
                            "platform": server_ref.controller.bridge.platform_name,
                            "theme": server_ref.controller.bridge.get_system_theme(),
                            "theme_info": server_ref.controller.bridge.get_system_theme_info(),
                            "bridge_available": server_ref.controller.bridge.is_available(),
                            "current_url": server_ref.controller.bridge.get_url() or CHAOXING_HOME_URL,
                            "page_mode": server_ref.controller.get_page_mode(),
                            "solving": server_ref.controller.is_running,
                            "task_state": server_ref.controller.get_task_state(),
                            "active_account": acc_status["active_username"],
                            "account_logged_in": acc_status["logged_in"],
                            "active_account_uid": acc_status["uid"],
                            "active_account_name": acc_status["display_name"],
                            "browser_muted": server_ref.controller.bridge.get_muted(),
                            "viewport_state": server_ref.controller.bridge.get_viewport_state(),
                            "cli_installs": cli_installer.get_states(),
                            "cli_auth_hints": cli_auth_hints,
                            "api_model_profiles": get_all_cached_api_profiles_by_target(cfg),
                            "agy_daemon": agy_daemon.get_state(),
                            "logs": event_bus.get_recent_logs(),
                            "portable_clis": portable,
                            "sign_history": load_sign_history(),
                            "wallpaper_current": wallpaper_current_summary(),
                        }
                    )
                    return

                if path == "/api/app/about":
                    cfg = load_config()
                    plugins = (
                        get_installed_cli_versions(cfg)
                        if sys.platform in ("win32", "darwin")
                        else []
                    )
                    self._send_json(
                        {
                            "ok": True,
                            "app_version": get_local_app_version(),
                            "plugins": plugins,
                        }
                    )
                    return

                if path == "/api/events":
                    self._handle_sse()
                    return

                if path == "/api/health":
                    self._send_json({"ok": True, "ts": time.time()})
                    return

                if path == "/api/app/update-downloads":
                    self._send_json({"ok": True, "records": desktop_update_downloader.get_records()})
                    return

                if path.startswith("/api/exam_overlay/") and not self._is_exam_overlay_authorized():
                    self._send_json({"ok": False, "error": "考试悬浮窗桥接鉴权失败，请从主应用重新连接"}, status=401)
                    return

                if path == "/api/exam_overlay/ai_status":
                    cfg = load_config()
                    res = get_active_ai_engine_status(cfg)
                    self._send_json(res)
                    return

                if path == "/api/exam_overlay/solve_batch_status":
                    qs = parse_qs(parsed.query or "")
                    job_id = str((qs.get("job_id") or [""])[0] or "").strip()
                    res = get_exam_overlay_batch_status(job_id)
                    self._send_json(res, status=200 if res.get("ok") else 404)
                    return

                if path == "/api/logs/export":
                    filename, content = _build_debug_log_bundle(server_ref.controller)
                    raw_bytes = content.encode("utf-8")
                    self.send_response(200)
                    self.send_header("Content-Type", "text/plain; charset=utf-8")
                    self.send_header("Content-Disposition", f'attachment; filename="{filename}"')
                    self.send_header("Content-Length", str(len(raw_bytes)))
                    self.send_header("Cache-Control", "no-store")
                    self.send_header("Access-Control-Allow-Origin", "*")
                    self.end_headers()
                    self.wfile.write(raw_bytes)
                    return

                # ==================== 壁纸（Wallpaper Engine 库） ====================
                if path == "/api/wallpaper/list":
                    res = scan_wallpapers(force="refresh=1" in (parsed.query or ""))
                    items = [dict(it) for it in (res.get("items") or [])]
                    for it in items:
                        it.pop("dir", None)
                    cfg = load_config()
                    self._send_json(
                        {
                            "ok": True,
                            "items": items,
                            "we": res.get("we") or {},
                            "current_id": str(cfg.get("wallpaper_id") or ""),
                            "error": res.get("error") or "",
                        }
                    )
                    return

                if path.startswith("/api/wallpaper/custom/"):
                    name = unquote(path[len("/api/wallpaper/custom/") :]).strip()
                    target = wallpaper_custom_file(name)
                    if target is None:
                        self.send_error(HTTPStatus.NOT_FOUND, "Not Found")
                        return
                    self._serve_file(target, cache_control="no-store")
                    return

                if path.startswith("/api/wallpaper/preview/"):
                    item_id = unquote(path[len("/api/wallpaper/preview/") :]).strip()
                    target = wallpaper_preview_file(item_id)
                    if target is None:
                        self.send_error(HTTPStatus.NOT_FOUND, "Not Found")
                        return
                    self._serve_file(target, cache_control="public, max-age=3600")
                    return

                if path.startswith("/api/wallpaper/dir/"):
                    rest = unquote(path[len("/api/wallpaper/dir/") :])
                    item_id, _, rel = rest.partition("/")
                    target = wallpaper_item_file(item_id.strip(), rel)
                    if target is None:
                        self.send_error(HTTPStatus.NOT_FOUND, "Not Found")
                        return
                    # 媒体走 no-store：不写浏览器磁盘缓存（大包/大视频不进 data 目录）
                    self._serve_file(target, cache_control="no-store")
                    return

                self._serve_static(path)

            def do_POST(self) -> None:
                parsed = urlparse(self.path)
                path = parsed.path
                if path.startswith("/api/exam_overlay/") and not self._is_exam_overlay_authorized():
                    self.close_connection = True
                    self._send_json({"ok": False, "error": "Unauthorized"}, status=HTTPStatus.UNAUTHORIZED)
                    return
                try:
                    body = self._read_json()
                except Exception as e:
                    self._send_json({"ok": False, "error": f"无效 JSON: {e}"}, status=400)
                    return

                try:
                    if path == "/api/appearance":
                        material = body.get("material")
                        if material not in ("mica", "acrylic"):
                            self._send_json({"ok": False, "error": "请选择 Mica 云母或 Acrylic 磨砂"}, status=400)
                            return
                        saved = save_config({"ui_material": material})
                        refresh = getattr(server_ref.controller.bridge, "refresh_appearance", None)
                        if refresh:
                            refresh()
                        self._send_json({"ok": True, "config": saved})
                        return

                    if path == "/api/app/check-update":
                        self._send_json(check_desktop_app_update(timeout_sec=10))
                        return

                    if path == "/api/app/open-update-download":
                        url = str(body.get("url") or "").strip()
                        fallback_url = (
                            MACOS_UPDATE_FALLBACK_URL
                            if sys.platform == "darwin"
                            else WINDOWS_UPDATE_FALLBACK_URL
                        )
                        if not url.startswith(_WINDOWS_UPDATE_ALLOWED_PREFIX):
                            url = fallback_url
                        server_ref.controller.bridge.open_external_url(url)
                        self._send_json({"ok": True, "url": url})
                        return

                    if path == "/api/app/update-downloads/start":
                        url = str(body.get("url") or "").strip()
                        fallback_url = (
                            MACOS_UPDATE_FALLBACK_URL
                            if sys.platform == "darwin"
                            else WINDOWS_UPDATE_FALLBACK_URL
                        )
                        if not url.startswith(_WINDOWS_UPDATE_ALLOWED_PREFIX):
                            url = fallback_url
                        ok, msg, record = desktop_update_downloader.start_download(
                            url=url,
                            version=str(body.get("version") or "").strip(),
                            filename=str(body.get("filename") or "").strip(),
                            display_name=str(body.get("display_name") or "").strip(),
                            record_id=str(body.get("id") or "main").strip() or "main",
                        )
                        self._send_json({"ok": ok, "message": msg, "record": record})
                        return

                    if path == "/api/app/update-downloads/pause":
                        rid = str(body.get("id") or "main").strip() or "main"
                        ok, msg = desktop_update_downloader.pause(rid)
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/app/update-downloads/resume":
                        rid = str(body.get("id") or "main").strip() or "main"
                        ok, msg = desktop_update_downloader.resume(rid)
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/app/update-downloads/retry":
                        rid = str(body.get("id") or "main").strip() or "main"
                        ok, msg = desktop_update_downloader.retry(rid)
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/app/update-downloads/delete":
                        rid = str(body.get("id") or "main").strip() or "main"
                        ok, msg = desktop_update_downloader.delete(rid)
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/app/update-downloads/reveal":
                        rid = str(body.get("id") or "main").strip() or "main"
                        ok, msg = desktop_update_downloader.reveal_file(rid)
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/app/update-downloads/install":
                        rid = str(body.get("id") or "main").strip() or "main"
                        exit_app = bool(body.get("exit_app", True))
                        ok, msg = desktop_update_downloader.launch_installer(
                            rid,
                            bridge=server_ref.controller.bridge,
                            exit_app=exit_app,
                        )
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/config":
                        prev_cfg = load_config()
                        saved = save_config(body)
                        ai_cfg_changed = any(
                            prev_cfg.get(k) != saved.get(k)
                            for k in set(prev_cfg.keys()) | set(saved.keys())
                            if k in ("ai_provider", "custom_base_url", "custom_model")
                            or k.endswith("_api_key")
                            or k.endswith("_source")
                            or k.endswith("_path")
                        )
                        if ai_cfg_changed:
                            clear_all_ai_engine_session_health()
                        server_ref.controller.reset_auto_login_flag()
                        agy_daemon.sync_with_config(saved)
                        if body.get("_log_save", True):
                            event_bus.emit_log("配置已保存到 config.json。")
                        self._send_json({"ok": True, "config": saved})
                        return

                    if path == "/api/ui/onboarding-mode":
                        active = bool(body.get("active", False))
                        server_ref.controller.bridge.set_onboarding_fullscreen(active)
                        self._send_json({"ok": True, "active": active})
                        return

                    if path == "/api/ui/modal-state":
                        active = bool(body.get("open", False))
                        server_ref.controller.bridge.set_web_modal_open(active)
                        self._send_json({"ok": True, "open": active})
                        return

                    if path == "/api/browser/navigate":
                        url = (body.get("url") or "").strip()
                        if url and "://" not in url:
                            url = "https://" + url
                        if url:
                            server_ref.controller.bridge.navigate(url)
                        self._send_json({"ok": True, "url": url})
                        return

                    if path == "/api/browser/back":
                        server_ref.controller.bridge.go_back()
                        self._send_json({"ok": True})
                        return

                    if path == "/api/browser/forward":
                        server_ref.controller.bridge.go_forward()
                        self._send_json({"ok": True})
                        return

                    if path == "/api/browser/reload":
                        server_ref.controller.bridge.reload()
                        self._send_json({"ok": True})
                        return

                    if path == "/api/browser/home":
                        server_ref.controller.bridge.navigate(CHAOXING_HOME_URL)
                        self._send_json({"ok": True})
                        return

                    if path == "/api/browser/mute":
                        want = bool(body.get("muted", False))
                        actual = server_ref.controller.bridge.set_muted(want)
                        cfg = load_config()
                        cfg["browser_muted"] = actual
                        save_config(cfg)
                        event_bus.emit_log(
                            "已开启软件层静音（仅屏蔽外放，网页端仍识别为正常有声播放）"
                            if actual
                            else "已关闭软件层静音，恢复正常声音播放"
                        )
                        self._send_json({"ok": True, "muted": actual})
                        return

                    if path == "/api/browser/viewport":
                        patch_cfg: dict[str, Any] = {}
                        mode = body.get("mode")
                        if mode in ("auto", "manual"):
                            patch_cfg["browser_zoom_mode"] = mode
                        preset = body.get("preset")
                        if preset in ("standard", "compact", "comfort", "spacious"):
                            patch_cfg["browser_viewport_preset"] = (
                                "compact" if preset in ("compact", "spacious") else "standard"
                            )
                        if "zoom_percent" in body and body.get("zoom_percent") is not None:
                            try:
                                pct = max(50, min(150, int(round(float(body.get("zoom_percent"))))))
                                patch_cfg["browser_zoom_percent"] = pct
                                if mode is None:
                                    patch_cfg["browser_zoom_mode"] = "manual"
                            except (TypeError, ValueError, OverflowError):
                                self._send_json({"ok": False, "error": "缩放比例无效"}, status=400)
                                return
                        step = body.get("step")
                        if step == "reset":
                            patch_cfg["browser_zoom_mode"] = "auto"
                        elif isinstance(step, (int, float)) and step != 0:
                            cur_state = server_ref.controller.bridge.get_viewport_state()
                            cur_pct = int(cur_state.get("zoom_percent") or 100)
                            from desktop.viewport_layout import step_manual_zoom_percent

                            patch_cfg["browser_zoom_mode"] = "manual"
                            patch_cfg["browser_zoom_percent"] = step_manual_zoom_percent(cur_pct, int(step))

                        saved = save_config(patch_cfg) if patch_cfg else load_config()
                        vp_state = server_ref.controller.bridge.apply_viewport_settings(saved)
                        if "sidebar_collapsed" in body and body.get("sidebar_collapsed") is not None:
                            vp_state = server_ref.controller.bridge.set_sidebar_collapsed(
                                bool(body.get("sidebar_collapsed"))
                            )
                        event_bus.publish("viewport", vp_state)
                        self._send_json({"ok": True, "config": saved, "viewport": vp_state})
                        return

                    if path == "/api/accounts/save":
                        u = str(body.get("username") or "").strip()
                        p = str(body.get("password") or "").strip()
                        r = str(body.get("remark") or "").strip()
                        saved = upsert_saved_account(u, p, r)
                        server_ref.controller.reset_auto_login_flag()
                        event_bus.emit_log(f"已保存学习通账号: {mask_account(u)}")
                        self._send_json({"ok": True, "config": saved})
                        return

                    if path == "/api/accounts/delete":
                        u = str(body.get("username") or "").strip()
                        saved = delete_saved_account(u)
                        event_bus.emit_log(f"已删除已保存账号: {mask_account(u)}")
                        self._send_json({"ok": True, "config": saved})
                        return

                    if path == "/api/accounts/probe":
                        acc_status = server_ref.controller.get_account_status(fast_cookie_check=False)
                        if not acc_status["switching"] and server_ref.controller.bridge.is_available():
                            server_ref.controller._probe_logged_in_account()
                        self._send_json({"ok": True, **server_ref.controller.get_account_status(fast_cookie_check=False)})
                        return

                    if path == "/api/accounts/switch":
                        u = str(body.get("username") or "").strip()
                        ok, msg, already = server_ref.controller.switch_account(u)
                        self._send_json(
                            {
                                "ok": bool(ok or already),
                                "switched": bool(ok),
                                "already_logged_in": bool(already),
                                "message": msg,
                                "active_account": server_ref.controller.get_active_account(),
                            }
                        )
                        return

                    if path == "/api/browser/auto-login":
                        res = server_ref.controller.try_auto_login()
                        self._send_json(res)
                        return

                    if path == "/api/browser/open-external":
                        url = (body.get("url") or "").strip()
                        if url:
                            server_ref.controller.bridge.open_external_url(url)
                        self._send_json({"ok": True})
                        return

                    if path == "/api/browser/open-auth-url":
                        url = (body.get("url") or "").strip()
                        if url:
                            server_ref.controller.bridge.open_auth_url(url)
                        self._send_json({"ok": True})
                        return

                    if path == "/api/mode/detect":
                        info = server_ref.controller.detect_page_mode()
                        self._send_json({"ok": True, "page_mode": info})
                        return

                    if path == "/api/chapter/start":
                        auto_submit = bool(body.get("auto_submit_quiz", True))
                        ok, msg = server_ref.controller.start_chapter_auto(auto_submit_quiz=auto_submit)
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/solve/start":
                        auto_submit = bool(body.get("auto_submit", False))
                        delay_raw = body.get("auto_submit_delay_minutes", None)
                        delay_min = float(delay_raw) if delay_raw is not None and str(delay_raw).strip() != "" else None
                        ok, msg = server_ref.controller.start_solve(
                            auto_submit=auto_submit,
                            auto_submit_delay_minutes=delay_min,
                        )
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/exam/timed-submit":
                        delay_raw = body.get("delay_minutes", None)
                        if delay_raw is None or str(delay_raw).strip() == "":
                            self._send_json({"ok": False, "error": "请输入定时交卷分钟数"}, status=400)
                            return
                        ok, msg = server_ref.controller.start_exam_timed_submit(float(delay_raw))
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/solve/stop":
                        server_ref.controller.stop_solve()
                        self._send_json({"ok": True})
                        return

                    if path == "/api/solve/pause":
                        ok, msg = server_ref.controller.pause_solve()
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/solve/resume":
                        ok, msg = server_ref.controller.resume_solve()
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/solve/toggle_pause":
                        ok, msg = server_ref.controller.toggle_pause_solve()
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/logs/clear":
                        event_bus.clear_logs()
                        self._send_json({"ok": True})
                        return

                    if path == "/api/logs/export":
                        filename, content = _build_debug_log_bundle(server_ref.controller)
                        native_res = server_ref.controller.bridge.save_text_file(
                            filename, content, title="导出调试日志"
                        )
                        if native_res is not None:
                            if native_res.get("saved") and native_res.get("path"):
                                event_bus.emit_log(f"已导出调试日志: {native_res['path']}")
                            self._send_json(
                                {
                                    "ok": True,
                                    "mode": "native",
                                    "filename": filename,
                                    **native_res,
                                }
                            )
                            return
                        self._send_json(
                            {
                                "ok": True,
                                "mode": "download",
                                "filename": filename,
                                "content": content,
                            }
                        )
                        return

                    if path == "/api/models/refresh":
                        target = (body.get("target") or "").strip().lower()
                        cfg = load_config()
                        if target == "codex":
                            for k in ("codex_path", "codex_source"):
                                if k in body and body[k] is not None:
                                    cfg[k] = str(body[k]).strip()
                            try:
                                models = fetch_available_models("codex", cfg)
                            except Exception as e:
                                try:
                                    event_bus.emit_log(f"Codex 模型列表联网刷新失败: {e}", level="warning")
                                except Exception:
                                    pass
                                raise
                            if models:
                                mark_cli_engine_session_healthy("codex", cfg)
                            try:
                                event_bus.emit_log(
                                    f"Codex 模型列表已联网刷新（共 {len([m for m in models if isinstance(m, dict) and m.get('id')])} 个可选模型）。"
                                )
                            except Exception:
                                pass
                            self._send_json(
                                {
                                    "ok": True,
                                    "target": target,
                                    "models": models,
                                    "defaults": get_codex_defaults(),
                                }
                            )
                            return
                        if target == "claude":
                            for k in ("claude_path", "claude_source"):
                                if k in body and body[k] is not None:
                                    cfg[k] = str(body[k]).strip()
                            try:
                                models = fetch_available_models("claude", cfg)
                            except Exception as e:
                                try:
                                    event_bus.emit_log(f"Claude Code 模型列表刷新失败: {e}", level="warning")
                                except Exception:
                                    pass
                                raise
                            if models:
                                mark_cli_engine_session_healthy("claude", cfg)
                            try:
                                event_bus.emit_log(
                                    f"Claude Code 模型列表已刷新（共 {len(models)} 个可用模型）。"
                                )
                            except Exception:
                                pass
                            self._send_json({"ok": True, "target": target, "models": models})
                            return
                        for k in (
                            "deepseek_api_key",
                            "qwen_api_key",
                            "zhipu_api_key",
                            "doubao_api_key",
                            "kimi_api_key",
                            "minimax_api_key",
                            "minimax_region",
                            "custom_base_url",
                            "custom_api_key",
                            "custom_model",
                            "agy_path",
                            "agy_source",
                        ):
                            if k in body and body[k] is not None:
                                cfg[k] = str(body[k]).strip()
                        if target in OPENAI_API_SPECS:
                            spec = OPENAI_API_SPECS[target]
                            if "api_key" in body and body["api_key"] is not None:
                                cfg[spec["key_field"]] = str(body["api_key"]).strip()
                            if spec.get("region_field") and "region" in body and body["region"] is not None:
                                cfg[spec["region_field"]] = str(body["region"]).strip().lower()
                            if target == "custom" and "base_url" in body and body["base_url"] is not None:
                                cfg["custom_base_url"] = str(body["base_url"]).strip()
                            items, _used_fb, model_profiles = _fetch_openai_api_models_with_profiles(
                                target, cfg, timeout_sec=15
                            )
                            if not items:
                                raise RuntimeError("接口未返回任何可用语言模型。")
                            rec = pick_preferred_api_model(
                                target,
                                items,
                                cfg.get(spec["model_field"], ""),
                                prefer_flash=bool(body.get("prefer_flash", target == "deepseek")),
                            )
                            active_model = (cfg.get(spec["model_field"]) or "").strip() or rec
                            if active_model and active_model in items:
                                try:
                                    probed = probe_api_model_thinking_profile(
                                        target,
                                        active_model,
                                        cfg,
                                        force_refresh=bool(body.get("force_refresh", True)),
                                        timeout_sec=12,
                                    )
                                    if isinstance(probed, dict):
                                        model_profiles[active_model] = probed
                                except Exception:
                                    pass
                            mark_api_engine_session_healthy(target, cfg, models=items, model_profiles=model_profiles)
                            event_bus.emit_log(f"{spec['display_name']} 语言模型列表已刷新，共 {len(items)} 个模型。")
                            self._send_json(
                                {
                                    "ok": True,
                                    "target": target,
                                    "models": items,
                                    "model_profiles": model_profiles,
                                    "recommended_model": rec,
                                }
                            )
                            return
                        items = fetch_available_models(target, cfg)
                        if target == "agy":
                            if items:
                                mark_cli_engine_session_healthy("agy", cfg)
                            set_cached_agy_models(items)
                            order, groups = group_agy_models(items)
                            agy_daemon.sync_with_config(load_config())
                            event_bus.emit_log(
                                f"Antigravity (Gemini) 模型列表已刷新，共 {len(order)} 个模型（{len(items)} 个档位）。"
                            )
                            self._send_json({"ok": True, "target": target, "order": order, "groups": groups})
                        else:
                            rec = pick_preferred_deepseek_model(
                                items, cfg.get("deepseek_model", ""), prefer_flash=bool(body.get("prefer_flash", False))
                            )
                            event_bus.emit_log(f"DeepSeek 模型列表已刷新，共 {len(items)} 个模型。")
                            self._send_json(
                                {"ok": True, "target": target, "models": items, "recommended_model": rec}
                            )
                        return

                    if path == "/api/models/thinking-profile":
                        target = str(body.get("target") or "").strip().lower()
                        model = str(body.get("model") or "").strip()
                        force_refresh = bool(body.get("force_refresh"))
                        if target not in OPENAI_API_SPECS:
                            self._send_json({"ok": False, "error": f"不支持的 API 引擎: {target}"}, status=400)
                            return
                        if not model:
                            self._send_json({"ok": False, "error": "缺少模型名称 model"}, status=400)
                            return
                        cfg = load_config()
                        spec = OPENAI_API_SPECS[target]
                        kf = spec["key_field"]
                        if "api_key" in body and body["api_key"] is not None:
                            cfg[kf] = str(body["api_key"]).strip()
                        if kf in body and body[kf] is not None:
                            cfg[kf] = str(body[kf]).strip()
                        rf = spec.get("region_field")
                        if rf:
                            if "region" in body and body["region"] is not None:
                                cfg[rf] = str(body["region"]).strip().lower()
                            if rf in body and body[rf] is not None:
                                cfg[rf] = str(body[rf]).strip().lower()
                        if target == "custom":
                            if "base_url" in body and body["base_url"] is not None:
                                cfg["custom_base_url"] = str(body["base_url"]).strip()
                            if "custom_base_url" in body and body["custom_base_url"] is not None:
                                cfg["custom_base_url"] = str(body["custom_base_url"]).strip()
                        profile = probe_api_model_thinking_profile(
                            target,
                            model,
                            cfg,
                            force_refresh=force_refresh,
                            timeout_sec=12,
                        )
                        self._send_json({"ok": True, "target": target, "model": model, "profile": profile})
                        return

                    if path in ("/api/deepseek/status", "/api/provider/status"):
                        target = "deepseek" if path == "/api/deepseek/status" else (body.get("target") or "deepseek").strip().lower()
                        cfg = load_config()
                        if target in OPENAI_API_SPECS:
                            spec = OPENAI_API_SPECS[target]
                            kf, mf = spec["key_field"], spec["model_field"]
                            if "api_key" in body and body["api_key"] is not None:
                                cfg[kf] = str(body["api_key"]).strip()
                            if kf in body and body[kf] is not None:
                                cfg[kf] = str(body[kf]).strip()
                            if "model" in body and body["model"] is not None:
                                cfg[mf] = str(body["model"]).strip()
                            if mf in body and body[mf] is not None:
                                cfg[mf] = str(body[mf]).strip()
                            rf = spec.get("region_field")
                            if rf:
                                if "region" in body and body["region"] is not None:
                                    cfg[rf] = str(body["region"]).strip().lower()
                                if rf in body and body[rf] is not None:
                                    cfg[rf] = str(body[rf]).strip().lower()
                            if target == "custom":
                                if "base_url" in body and body["base_url"] is not None:
                                    cfg["custom_base_url"] = str(body["base_url"]).strip()
                                if "custom_base_url" in body and body["custom_base_url"] is not None:
                                    cfg["custom_base_url"] = str(body["custom_base_url"]).strip()
                            res = check_api_provider_status(
                                target,
                                cfg,
                                timeout_sec=10,
                                force_refresh=bool(body.get("force_refresh", False)),
                            )
                        else:
                            res = check_deepseek_status(cfg, timeout_sec=10)
                        self._send_json({"ok": True, "target": target, "status": res})
                        return

                    if path == "/api/cli/status":
                        target = (body.get("target") or "").strip().lower()
                        cfg = load_config()
                        for k in (f"{target}_path", f"{target}_source"):
                            if k in body and body[k] is not None:
                                cfg[k] = str(body[k]).strip()
                        res = check_cli_status(target, cfg, timeout_sec=CLI_STATUS_TIMEOUT_SEC)
                        if res.get("ok"):
                            mark_cli_engine_session_healthy(target, cfg)
                        else:
                            clear_cli_engine_session_health(target, cfg)
                        self._send_json({"ok": True, "status": res})
                        return

                    if path == "/api/cli/install":
                        target = (body.get("target") or "").strip().lower()
                        ok, msg = cli_installer.start_install(target)
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/cli/install/cancel":
                        target = (body.get("target") or "").strip().lower()
                        cli_installer.cancel(target)
                        self._send_json({"ok": True})
                        return

                    if path == "/api/cli/uninstall":
                        target = (body.get("target") or "").strip().lower()
                        ok, msg = uninstall_portable_cli(target)
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/cli/auth/start":
                        target = (body.get("target") or "").strip().lower()
                        cfg = load_config()
                        for k in (f"{target}_path", f"{target}_source"):
                            if k in body and body[k] is not None:
                                cfg[k] = str(body[k]).strip()
                        force_reauth = bool(body.get("force_reauth"))
                        if not force_reauth:
                            hint = get_local_cli_auth_hint(target, cfg)
                            if hint.get("logged_in"):
                                self._send_json(
                                    {
                                        "ok": True,
                                        "already_logged_in": True,
                                        "message": hint.get("message") or "当前已登录账号",
                                    }
                                )
                                return
                        else:
                            cfg["_force_reauth"] = True
                        ok, msg = cli_auth_manager.start_oauth(
                            target,
                            cfg,
                            open_url_cb=server_ref.controller.bridge.open_auth_url,
                            close_window_cb=server_ref.controller.bridge.close_auth_window,
                        )
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/cli/auth/stdin":
                        text = str(body.get("text") or "")
                        ok, msg = cli_auth_manager.send_stdin(text)
                        self._send_json({"ok": ok, "message": msg})
                        return

                    if path == "/api/cli/auth/stop":
                        cli_auth_manager.stop()
                        self._send_json({"ok": True})
                        return

                    if path == "/api/cli/invoke":
                        target = (body.get("target") or "").strip().lower()
                        prompt = (body.get("prompt") or "").strip()
                        if not prompt:
                            self._send_json({"ok": False, "error": "请输入要发送给 CLI 的指令/提示词"}, status=400)
                            return
                        cfg = load_config()
                        for k in (
                            "agy_source", "agy_path", "agy_model", "agy_effort",
                            "claude_source", "claude_path", "claude_model", "claude_effort",
                            "codex_source", "codex_path", "codex_model", "codex_effort",
                        ):
                            if k in body and body[k] is not None:
                                cfg[k] = str(body[k]).strip()
                        event_bus.emit_log(f"手动调用 CLI [{target}] 中...")
                        t0 = time.time()
                        output = invoke_cli_prompt(target, prompt, cfg)
                        elapsed = time.time() - t0
                        event_bus.emit_log(f"手动调用 CLI [{target}] 完成，耗时 {elapsed:.1f}s")
                        self._send_json({"ok": True, "output": output, "elapsed": round(elapsed, 2)})
                        return

                    # ==================== 签到模式（6 种学习通签到接口 + 多位置配置） ====================
                    if path == "/api/sign/detect":
                        cookies = server_ref.controller.bridge.get_chaoxing_cookies()
                        client = ChaoxingSignClient(cookies)
                        res = client.detect_all_active_signs()
                        cnt = res.get("courses_count", 0)
                        acts = res.get("activities") or []
                        event_bus.emit_log(f"[签到检测] 已扫描 {cnt} 门课程，发现 {len(acts)} 个进行中签到。")
                        self._send_json({"ok": True, **res})
                        return

                    if path == "/api/sign/map-picker":
                        server_ref.controller.bridge.open_map_picker()
                        self._send_json({"ok": True})
                        return

                    if path == "/api/sign/map-search":
                        query = str(body.get("query") or "").strip()
                        places = search_chinese_places(query)
                        self._send_json({"ok": True, "places": places})
                        return

                    if path == "/api/sign/map-locate":
                        res = locate_current_position()
                        self._send_json(res, status=200 if res.get("ok") else 502)
                        return

                    if path == "/api/sign/map-confirm":
                        lat = str(body.get("lat") or "").strip()
                        lon = str(body.get("lon") or "").strip()
                        name = str(body.get("name") or "").strip()
                        if not (lat and lon):
                            self._send_json({"ok": False, "error": "请先在地图上点击选定一个位置"}, status=400)
                            return
                        coords_str = f"{lat},{lon}"
                        event_bus.publish(
                            "map_point_picked",
                            {"lat": lat, "lon": lon, "coords": coords_str, "name": name},
                        )
                        self._send_json({"ok": True, "coords": coords_str})
                        return

                    if path == "/api/sign/locations/save":
                        saved = upsert_sign_location(
                            str(body.get("id") or ""),
                            str(body.get("remark") or ""),
                            str(body.get("name") or ""),
                            str(body.get("coords") or ""),
                        )
                        self._send_json({"ok": True, "config": saved})
                        return

                    if path == "/api/sign/locations/delete":
                        saved = delete_sign_location(str(body.get("id") or ""))
                        self._send_json({"ok": True, "config": saved})
                        return

                    if path == "/api/sign/gesture-ai":
                        raw_b64 = str(body.get("image_b64") or "").strip()
                        provider = str(body.get("provider") or "").strip()
                        if not raw_b64:
                            self._send_json({"ok": False, "error": "请先上传包含手势图案的图片"}, status=400)
                            return
                        mime = "image/png"
                        if raw_b64.startswith("data:") and "," in raw_b64:
                            head, raw_b64 = raw_b64.split(",", 1)
                            if ";" in head:
                                mime = head[5:].split(";", 1)[0] or "image/png"
                        img_bytes = base64.b64decode(raw_b64)
                        ext = ".jpg" if "jpeg" in mime or "jpg" in mime else ".png"
                        tmp_path = DATA_DIR / f"tmp_gesture_{int(time.time() * 1000)}{ext}"
                        tmp_path.write_bytes(img_bytes)
                        try:
                            cfg = load_config()
                            seq = recognize_gesture_from_image(
                                str(tmp_path),
                                raw_b64,
                                mime,
                                cfg,
                                provider_override=provider,
                                on_log=event_bus.emit_log,
                            )
                        finally:
                            try:
                                tmp_path.unlink(missing_ok=True)
                            except Exception:
                                pass
                        self._send_json({"ok": True, "gesture": seq})
                        return

                    if path == "/api/sign/submit":
                        mode = str(body.get("mode") or "").strip().lower()
                        active_id = str(body.get("activeId") or "").strip()
                        course_id = str(body.get("courseId") or "").strip()
                        class_id = str(body.get("classId") or "").strip()
                        if not (active_id and course_id and class_id):
                            self._send_json({"ok": False, "error": "缺少活动参数 activeId / courseId / classId"}, status=400)
                            return
                        cookies = server_ref.controller.bridge.get_chaoxing_cookies()
                        client = ChaoxingSignClient(cookies)
                        if not client.is_logged_in():
                            self._send_json({"ok": False, "error": "学习通未登录，请在账号和 AI 设置中登录账号。"}, status=400)
                            return

                        course_name = str(body.get("courseName") or "").strip()
                        class_name = str(body.get("className") or "").strip()
                        loc_remark = str(body.get("locationRemark") or "").strip()

                        def _record_sign_success(
                            sign_mode: str,
                            sign_label: str,
                            sign_msg: str,
                            used_loc: bool = False,
                            remark_val: str = "",
                            addr_val: str = "",
                        ) -> list[dict[str, Any]]:
                            event_bus.publish(
                                "sign_result",
                                {"ok": True, "mode": sign_mode, "label": sign_label, "message": sign_msg},
                            )
                            hist = append_sign_history(
                                course_name=course_name or "未知科目",
                                sign_type=sign_mode,
                                sign_type_label=sign_label,
                                class_name=class_name,
                                course_id=course_id,
                                active_id=active_id,
                                username=server_ref.controller.get_active_account() or "",
                                has_location=used_loc,
                                location_remark=remark_val or addr_val,
                                location_name=addr_val,
                                message=sign_msg,
                            )
                            event_bus.publish("sign_history_updated", hist)
                            return hist

                        if mode == "general":
                            ok, msg = client.sign_general(active_id, course_id, class_id)
                            event_bus.emit_log(f"[普通签到] {msg}", "info" if ok else "warning")
                            hist = _record_sign_success("general", "普通签到", msg) if ok else None
                            self._send_json({"ok": ok, "message": msg, **({"sign_history": hist} if hist is not None else {})})
                            return

                        if mode == "location":
                            coords = str(body.get("coords") or "").strip()
                            address = str(body.get("address") or "").strip()
                            lat, lon = parse_lat_lon(coords)
                            ok, msg = client.sign_location(active_id, course_id, class_id, lat, lon, address)
                            event_bus.emit_log(f"[位置签到] [位置已脱敏] -> {msg}", "info" if ok else "warning")
                            hist = (
                                _record_sign_success(
                                    "location",
                                    "位置签到",
                                    msg,
                                    used_loc=True,
                                    remark_val=loc_remark,
                                    addr_val=address,
                                )
                                if ok
                                else None
                            )
                            self._send_json({"ok": ok, "message": msg, **({"sign_history": hist} if hist is not None else {})})
                            return

                        if mode in ("gesture", "code"):
                            sign_code = str(body.get("signCode") or "").strip()
                            coords = str(body.get("coords") or "").strip()
                            address = str(body.get("address") or "").strip()
                            lat = str(body.get("lat") or "").strip()
                            lon = str(body.get("lon") or "").strip()
                            if coords and not (lat and lon):
                                lat, lon = parse_lat_lon(coords)
                            res = client.sign_with_code(
                                active_id, course_id, class_id, sign_code, lat=lat, lon=lon, address=address
                            )
                            tag = "手势签到" if mode == "gesture" else "签到码签到"
                            event_bus.emit_log(f"[{tag}] {res.get('message')}", "info" if res.get("ok") else "warning")
                            if res.get("ok"):
                                used_loc = bool(coords or (lat and lon) or loc_remark or address)
                                hist = _record_sign_success(
                                    mode,
                                    f"{tag}（含位置）" if used_loc else tag,
                                    str(res.get("message") or "签到成功"),
                                    used_loc=used_loc,
                                    remark_val=loc_remark,
                                    addr_val=address,
                                )
                                res = {**res, "sign_history": hist}
                            self._send_json(res)
                            return

                        if mode == "qrcode":
                            enc = str(body.get("enc") or "").strip()
                            coords = str(body.get("coords") or "").strip()
                            lat = str(body.get("lat") or "").strip()
                            lon = str(body.get("lon") or "").strip()
                            address = str(body.get("address") or "").strip()
                            used_explicit_loc = bool(coords or (lat and lon) or loc_remark or address)
                            if coords and not (lat and lon):
                                lat, lon = parse_lat_lon(coords)
                            if not (lat and lon):
                                locs = load_config().get("sign_locations") or []
                                if locs and isinstance(locs[0], dict) and locs[0].get("coords"):
                                    try:
                                        lat, lon = parse_lat_lon(str(locs[0]["coords"]))
                                        address = str(locs[0].get("name") or address or "教室")
                                        if not loc_remark:
                                            loc_remark = str(locs[0].get("remark") or locs[0].get("name") or "")
                                    except Exception:
                                        pass
                            ok, msg = client.sign_qrcode(
                                active_id,
                                course_id,
                                class_id,
                                enc,
                                lat,
                                lon,
                                address,
                                skip_pre_sign=bool(body.get("skip_pre_sign")),
                            )
                            event_bus.emit_log(f"[二维码签到] {msg}", "info" if ok else "warning")
                            hist = (
                                _record_sign_success(
                                    "qrcode",
                                    "二维码签到（含位置）" if used_explicit_loc else "二维码签到",
                                    msg,
                                    used_loc=used_explicit_loc,
                                    remark_val=loc_remark if used_explicit_loc else "",
                                    addr_val=address if used_explicit_loc else "",
                                )
                                if ok
                                else None
                            )
                            self._send_json({"ok": ok, "message": msg, **({"sign_history": hist} if hist is not None else {})})
                            return

                        self._send_json({"ok": False, "error": f"不支持的签到模式: {mode}"}, status=400)
                        return

                    # ==================== 壁纸选择 ====================
                    if path == "/api/wallpaper/upload":
                        name = str(body.get("name") or "").strip()
                        raw = str(body.get("data") or "")
                        if "," in raw and raw.lower().startswith("data:"):
                            raw = raw.split(",", 1)[1]
                        try:
                            payload = base64.b64decode(raw, validate=False)
                        except Exception:
                            payload = b""
                        if not payload:
                            self._send_json({"ok": False, "error": "图片内容为空"}, status=400)
                            return
                        if len(payload) > 30 * 1024 * 1024:
                            self._send_json({"ok": False, "error": "图片太大（上限 30MB）"}, status=400)
                            return
                        saved_path = wallpaper_save_custom(payload, name or "custom.png")
                        if saved_path is None:
                            self._send_json({"ok": False, "error": "不支持的图片格式（JPG/PNG/WebP/GIF/BMP）"}, status=400)
                            return
                        saved = save_config({
                            "wallpaper_source": "custom", "wallpaper_custom": saved_path.name,
                            "wallpaper_enabled": True, "wallpaper_fit": "contain",
                        })
                        event_bus.emit_log("[壁纸] 已换成自定义图片背景")
                        self._send_json(
                            {
                                "ok": True,
                                "config": saved,
                                "item": wallpaper_current_summary(),
                                "file": saved_path.name,
                            }
                        )
                        return

                    if path == "/api/wallpaper/config":
                        cfg = {}
                        if "enabled" in body:
                            cfg["wallpaper_enabled"] = bool(body.get("enabled"))
                        if "id" in body:
                            cfg["wallpaper_id"] = str(body.get("id") or "").strip()
                        if body.get("fit") in ("cover", "contain", "stretch"):
                            cfg["wallpaper_fit"] = str(body.get("fit"))
                        for key, dest, lo, hi in (
                            ("scrim", "wallpaper_scrim", 0, 90),
                            ("blur", "wallpaper_blur", 0, 30),
                            ("fps", "wallpaper_fps", 10, 60),
                            ("pos_x", "wallpaper_pos_x", 0, 100),
                            ("pos_y", "wallpaper_pos_y", 0, 100),
                        ):
                            if key in body:
                                try:
                                    cfg[dest] = max(lo, min(hi, int(float(body.get(key)))))
                                except (TypeError, ValueError, OverflowError):
                                    pass
                        if "pause_on_task" in body:
                            cfg["wallpaper_pause_on_task"] = bool(body.get("pause_on_task"))
                        if body.get("source") in ("we", "custom"):
                            cfg["wallpaper_source"] = str(body.get("source"))
                            cfg["wallpaper_enabled"] = True
                        if "custom" in body:
                            cfg["wallpaper_custom"] = str(body.get("custom") or "").strip()
                        saved = save_config(cfg)
                        self._send_json({"ok": True, "config": saved})
                        return

                    if path == "/api/wallpaper/select":
                        item_id = str(body.get("id") or "").strip()
                        if not item_id:
                            self._send_json({"ok": False, "error": "请先选择一张壁纸"}, status=400)
                            return
                        summary = wallpaper_summary(item_id)
                        if not summary:
                            self._send_json(
                                {"ok": False, "error": "未找到该壁纸（可能已被删除或重命名），请刷新列表"},
                                status=404,
                            )
                            return
                        saved = save_config({
                            "wallpaper_id": item_id, "wallpaper_source": "we",
                            "wallpaper_enabled": bool(body.get("enabled", True)),
                        })
                        event_bus.emit_log(
                            f"[壁纸] 已切换为「{summary.get('title') or item_id}」（{summary.get('kindLabel') or '壁纸'}）"
                        )
                        self._send_json({"ok": True, "config": saved, "item": summary})
                        return

                    # ==================== 独立考试悬浮窗插件桥接 ====================
                    if path == "/api/exam_overlay/solve":
                        image_b64 = str(body.get("image_b64") or "")
                        raw_nodes = body.get("nodes")
                        if raw_nodes is None:
                            nodes: list[dict[str, Any]] = []
                        elif isinstance(raw_nodes, list):
                            nodes = [n for n in raw_nodes if isinstance(n, dict)]
                        else:
                            self._send_json({"ok": False, "error": "nodes 必须为数组"}, status=400)
                            return
                        mode = str(body.get("mode") or "single").strip() or "single"
                        cfg = load_config()
                        try:
                            res = solve_exam_overlay(image_b64, nodes, mode, cfg)
                        except Exception as solve_err:
                            event_bus.emit_log(f"[考试悬浮窗] 识图推理失败: {solve_err}", level="error")
                            self._send_json({"ok": False, "error": str(solve_err)})
                            return
                        qtype = str(res.get("question_type") or "题目")
                        summary = str(res.get("summary") or "").strip()
                        act_cnt = len(res.get("actions") or [])
                        event_bus.emit_log(
                            f"[考试悬浮窗] {qtype} | {summary or '已生成操作'}（actions={act_cnt}, last={bool(res.get('is_last_question'))}）"
                        )
                        self._send_json(res)
                        return

                    if path == "/api/exam_overlay/solve_batch_start":
                        raw_questions = body.get("questions")
                        if not isinstance(raw_questions, list) or not raw_questions:
                            self._send_json({"ok": False, "error": "questions 必须为非空数组"}, status=400)
                            return
                        cfg = load_config()
                        res = start_exam_overlay_batch(
                            raw_questions,
                            cfg,
                            on_log=lambda m: event_bus.emit_log(m),
                        )
                        if res.get("ok"):
                            event_bus.emit_log(
                                f"[考试助手批量] 已启动任务 {res.get('job_id')}：共 {res.get('total_questions')} 题，分为 {res.get('total_batches')} 批"
                            )
                        self._send_json(res, status=200 if res.get("ok") else 400)
                        return

                    if path == "/api/exam_overlay/solve_batch_cancel":
                        job_id = str(body.get("job_id") or body.get("jobId") or "").strip()
                        res = cancel_exam_overlay_batch(job_id)
                        self._send_json(res)
                        return

                    if path == "/api/exam_overlay/telemetry":
                        error_text = str(
                            body.get("errorText") or body.get("error_text") or body.get("error") or ""
                        ).strip()
                        status_text = str(
                            body.get("statusText") or body.get("status_text") or body.get("message") or ""
                        ).strip()
                        last_summary = str(
                            body.get("lastSummary") or body.get("last_summary") or body.get("summary") or ""
                        ).strip()
                        solved_count = body.get("solvedCount", body.get("solved_count"))
                        auto_mode = body.get("autoMode", body.get("auto_mode"))
                        parts: list[str] = []
                        if auto_mode is not None:
                            parts.append("自动模式" if auto_mode else "单题模式")
                        if status_text:
                            parts.append(status_text)
                        if solved_count is not None:
                            parts.append(f"已完成={solved_count}")
                        if last_summary:
                            parts.append(last_summary)
                        if error_text:
                            parts.append(f"错误: {error_text}")
                        level = str(body.get("level") or ("error" if error_text else "info")).strip().lower()
                        if level not in ("info", "warning", "error"):
                            level = "info"
                        msg = " | ".join(parts) if parts else "插件状态同步"
                        event_bus.emit_log(f"[考试插件] {msg}", level=level)
                        self._send_json({"ok": True})
                        return

                    self._send_json({"ok": False, "error": f"未知接口: {path}"}, status=404)
                except Exception as e:
                    self._send_json({"ok": False, "error": str(e)}, status=500)

            def _handle_sse(self) -> None:
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream; charset=utf-8")
                self.send_header("Cache-Control", "no-cache")
                self.send_header("Connection", "keep-alive")
                self.send_header("Access-Control-Allow-Origin", "*")
                self.end_headers()

                sub = event_bus.subscribe()
                try:
                    self.wfile.write(b": connected\n\n")
                    self.wfile.flush()
                    while True:
                        try:
                            evt = sub.get(timeout=15.0)
                            chunk = f"data: {json.dumps(evt, ensure_ascii=False)}\n\n".encode("utf-8")
                            self.wfile.write(chunk)
                            self.wfile.flush()
                        except queue.Empty:
                            self.wfile.write(b": ping\n\n")
                            self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError, OSError):
                    pass
                finally:
                    event_bus.unsubscribe(sub)

            def _serve_file(self, target: Any, cache_control: str = "no-cache") -> None:
                """Stream a local file with HTTP Range support (videos / multi-hundred-MB scene.pkg)."""
                try:
                    size = int(target.stat().st_size)
                except OSError:
                    self.send_error(HTTPStatus.NOT_FOUND, "Not Found")
                    return

                suffix = target.suffix.lower()
                ctype, _ = mimetypes.guess_type(str(target))
                if suffix == ".pkg":
                    ctype = "application/octet-stream"
                elif suffix == ".json":
                    ctype = "application/json; charset=utf-8"
                elif suffix in (".mp4",):
                    ctype = "video/mp4"
                elif suffix in (".webm",):
                    ctype = "video/webm"
                ctype = ctype or "application/octet-stream"

                start, end, partial = 0, size - 1, False
                rng = (self.headers.get("Range") or "").strip()
                if rng.lower().startswith("bytes=") and size > 0:
                    spec = rng[6:].split(",")[0].strip()
                    match = re.fullmatch(r"(\d*)-(\d*)", spec)
                    if match and any(match.groups()):
                        head, tail = match.groups()
                        if head:
                            start = int(head)
                            end = int(tail) if tail else size - 1
                        elif tail:
                            suffix = int(tail)
                            start = max(0, size - suffix) if suffix else size
                            end = size - 1
                        if start >= size or end < start:
                            self.send_response(HTTPStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                            self.send_header("Content-Range", f"bytes */{size}")
                            self.send_header("Content-Length", "0")
                            self.end_headers()
                            return
                        end = min(end, size - 1)
                        partial = True

                length = max(0, end - start + 1) if size > 0 else 0
                try:
                    self.send_response(HTTPStatus.PARTIAL_CONTENT if partial else HTTPStatus.OK)
                    self.send_header("Content-Type", ctype)
                    self.send_header("Content-Length", str(length))
                    self.send_header("Accept-Ranges", "bytes")
                    self.send_header("Cache-Control", cache_control)
                    if partial:
                        self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
                    self.end_headers()
                    if length <= 0:
                        return
                    with open(target, "rb") as fh:
                        fh.seek(start)
                        remaining = length
                        while remaining > 0:
                            chunk = fh.read(min(262144, remaining))
                            if not chunk:
                                break
                            self.wfile.write(chunk)
                            remaining -= len(chunk)
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError, OSError):
                    return

            def _serve_static(self, req_path: str) -> None:
                rel = req_path.lstrip("/") or "index.html"
                target = (WEB_DIR / rel).resolve()
                if not str(target).startswith(str(WEB_DIR.resolve())) or not target.is_file():
                    self.send_error(HTTPStatus.NOT_FOUND, "Not Found")
                    return
                ctype, _ = mimetypes.guess_type(str(target))
                if target.suffix == ".js":
                    ctype = "application/javascript; charset=utf-8"
                elif target.suffix == ".css":
                    ctype = "text/css; charset=utf-8"
                elif target.suffix == ".html":
                    ctype = "text/html; charset=utf-8"
                data = target.read_bytes()
                self.send_response(200)
                self.send_header("Content-Type", ctype or "application/octet-stream")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "no-cache")
                self.end_headers()
                self.wfile.write(data)

        self._httpd = ThreadingHTTPServer((self.host, self.port), Handler)
        self.port = self._httpd.server_address[1]
        self._thread = threading.Thread(target=self._httpd.serve_forever, daemon=True)
        self._thread.start()
        try:
            agy_daemon.sync_with_config(load_config())
        except Exception:
            pass
        return self.url

    def stop(self) -> None:
        desktop_update_downloader.shutdown()
        agy_daemon.stop()
        cli_auth_manager.stop()
        if self._httpd:
            try:
                self._httpd.shutdown()
                self._httpd.server_close()
            except Exception:
                pass
            self._httpd = None
