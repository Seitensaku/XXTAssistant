"""CLI interface layer (agy / claude / codex) — account-authorized OAuth only.

- No CLI binaries are bundled in neo/.
- Status check enforces a strict 10-second timeout.
- Account authorization automatically opens the detected OAuth URL inside the embedded
  WebView browser and polls in the background until login succeeds, then auto-closes!
"""

from __future__ import annotations

import atexit
import hashlib
import json
import os
import platform
import queue
import re
import shlex
import shutil
import stat
import subprocess
import sys
import tarfile
import threading
import time
import urllib.request
import zipfile
from pathlib import Path
from typing import Any, Callable

from .config import pick_random_agy_gemini_model, save_config, split_agy_model_id
from .downloader import DownloadCancelledError, DownloadProgress, download_file_multithreaded
from .paths import DATA_DIR, IMG_DIR, TOOLS_DIR, event_bus

CLI_AUTH_CACHE_FILE = DATA_DIR / "cli_auth_cache.json"
_CLI_AUTH_CACHE_LOCK = threading.Lock()
_CRED_NAME_HINTS = ("auth", "cred", "token", "oauth", "session", "account", "login", "gemini")


def _load_cli_auth_cache() -> dict[str, dict[str, Any]]:
    try:
        if CLI_AUTH_CACHE_FILE.is_file():
            data = json.loads(CLI_AUTH_CACHE_FILE.read_text(encoding="utf-8"))
            if isinstance(data, dict):
                return {str(k).lower(): v for k, v in data.items() if isinstance(v, dict)}
    except Exception:
        pass
    return {}


def record_cli_auth_state(target: str, logged_in: bool, message: str = "") -> None:
    """Persist lightweight CLI login state so clicking '登录授权' never needs a slow pre-check."""
    target_l = (target or "").strip().lower()
    if not target_l:
        return
    with _CLI_AUTH_CACHE_LOCK:
        cache = _load_cli_auth_cache()
        cache[target_l] = {
            "logged_in": bool(logged_in),
            "message": str(message or "").strip(),
            "ts": int(time.time()),
        }
        try:
            CLI_AUTH_CACHE_FILE.parent.mkdir(parents=True, exist_ok=True)
            tmp = CLI_AUTH_CACHE_FILE.with_name(f".{CLI_AUTH_CACHE_FILE.name}.tmp")
            tmp.write_text(json.dumps(cache, ensure_ascii=False, indent=2), encoding="utf-8")
            os.replace(tmp, CLI_AUTH_CACHE_FILE)
        except Exception:
            pass


def _has_local_credential_files(target: str, home_dir: Path | None = None) -> bool:
    """Instant (<1ms) filesystem-only check for saved OAuth credential files (zero subprocesses)."""
    target_l = (target or "").strip().lower()
    home = home_dir or Path.home()
    try:
        if target_l == "claude":
            f = home / ".claude" / ".credentials.json"
            return f.is_file() and f.stat().st_size > 20
        if target_l == "codex":
            f = home / ".codex" / "auth.json"
            return f.is_file() and f.stat().st_size > 20
        if target_l == "agy":
            candidate_dirs = [
                home / ".gemini" / "antigravity",
                home / ".gemini",
                home / ".agy",
                home / ".antigravity",
                home / ".antigravity-cli",
                home / ".config" / "agy",
                home / ".config" / "antigravity",
                home / ".config" / "antigravity-cli",
                home / ".config" / "gemini",
                home / ".local" / "share" / "agy",
                home / ".local" / "share" / "antigravity",
                home / ".local" / "share" / "antigravity-cli",
                home / ".local" / "state" / "agy",
                home / ".local" / "state" / "antigravity",
            ]
            if os.name == "nt":
                for env_k in ("APPDATA", "LOCALAPPDATA"):
                    base = os.environ.get(env_k)
                    if base:
                        candidate_dirs.extend([Path(base) / "agy", Path(base) / "antigravity", Path(base) / "antigravity-cli"])
            for d in candidate_dirs:
                if not d.is_dir():
                    continue
                for root, _dirs, files in os.walk(d):
                    for fn in files:
                        low = fn.lower()
                        if any(k in low for k in _CRED_NAME_HINTS) or low.endswith((".db", ".sqlite")):
                            fp = Path(root) / fn
                            try:
                                if fp.stat().st_size > 32:
                                    return True
                            except OSError:
                                pass
    except Exception:
        pass
    return False


def get_local_cli_auth_hint(
    target: str,
    config: dict[str, Any] | None = None,
    home_dir: Path | None = None,
) -> dict[str, Any]:
    """Return instant login hint from persisted cache or local credential files without spawning CLI."""
    target_l = (target or "").strip().lower()
    with _CLI_AUTH_CACHE_LOCK:
        cache = _load_cli_auth_cache()
    entry = cache.get(target_l)
    if isinstance(entry, dict) and "logged_in" in entry:
        return {
            "logged_in": bool(entry.get("logged_in")),
            "message": str(entry.get("message") or ""),
        }
    if _has_local_credential_files(target_l, home_dir=home_dir):
        return {
            "logged_in": True,
            "message": "检测到本地已保存账号凭据",
        }
    return {"logged_in": False, "message": ""}

ANSI_ESCAPE_RE = re.compile(r"\x1B(?:[@-Z\\-_]|\[[0-?]*[ -/]*[@-~])")
URL_EXTRACT_RE = re.compile(r"https?://[^\s<>\"'\]\)]+")

CLI_STATUS_TIMEOUT_SEC = 10

CLI_DISPLAY_NAMES = {
    "agy": "Antigravity (Gemini)",
    "claude": "Claude Code (Claude)",
    "codex": "Codex (ChatGPT)",
}


def get_portable_cli_path(target: str) -> Path:
    exe_name = f"{target}.exe" if os.name == "nt" else target
    return TOOLS_DIR / target / exe_name


def is_arm64_windows() -> bool:
    arch = (
        os.environ.get("PROCESSOR_ARCHITEW6432")
        or os.environ.get("PROCESSOR_ARCHITECTURE")
        or platform.machine()
    ).upper()
    return "ARM64" in arch or "AARCH64" in arch


def hidden_subprocess_kwargs() -> dict[str, Any]:
    if os.name != "nt":
        return {}
    startupinfo = subprocess.STARTUPINFO()
    startupinfo.dwFlags |= subprocess.STARTF_USESHOWWINDOW
    return {
        "startupinfo": startupinfo,
        "creationflags": subprocess.CREATE_NO_WINDOW,
    }


def _find_windows_store_codex() -> str | None:
    """Instant registry lookup for OpenAI Codex Desktop app's bundled codex-cli."""
    if os.name != "nt":
        return None
    try:
        import winreg

        reg_path = r"Software\Classes\Local Settings\Software\Microsoft\Windows\CurrentVersion\AppModel\Repository\Packages"
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, reg_path) as k:
            i = 0
            matches: list[Path] = []
            while True:
                try:
                    sub = winreg.EnumKey(k, i)
                    i += 1
                    if sub.lower().startswith("openai.codex_"):
                        with winreg.OpenKey(k, sub) as sk:
                            pkg_root, _ = winreg.QueryValueEx(sk, "PackageRootFolder")
                            cand = Path(pkg_root) / "app" / "resources" / "codex.exe"
                            if cand.exists():
                                matches.append(cand)
                except OSError:
                    break
            if matches:
                matches.sort(key=lambda p: str(p), reverse=True)
                return str(matches[0])
    except Exception:
        pass
    return None


def find_portable_cli_binary(target: str) -> str | None:
    p = get_portable_cli_path(target)
    return str(p) if p.exists() else None


def find_system_cli_binary(target: str) -> str | None:
    """Find system-installed CLI binary (PATH + standard OS install directories + Codex Desktop)."""
    target = (target or "").strip().lower()
    if not target:
        return None

    # 1. System PATH
    resolved = shutil.which(target)
    if resolved:
        portable = get_portable_cli_path(target)
        try:
            if not (portable.exists() and Path(resolved).resolve() == portable.resolve()):
                return resolved
        except Exception:
            return resolved

    # 2. Standard system install directories
    home = Path.home()
    candidates: list[Path] = []
    if os.name == "nt":
        if target == "agy":
            candidates = [home / "AppData" / "Local" / "agy" / "bin" / "agy.exe"]
        elif target == "claude":
            candidates = [
                home / ".local" / "bin" / "claude.exe",
                home / ".claude" / "local" / "claude.exe",
                home / "AppData" / "Roaming" / "npm" / "claude.cmd",
            ]
        elif target == "codex":
            candidates = [
                home / "AppData" / "Roaming" / "npm" / "codex.cmd",
                home / "AppData" / "Local" / "Programs" / "codex" / "codex.exe",
            ]
    else:
        candidates = [
            home / ".local" / "bin" / target,
            Path("/opt/homebrew/bin") / target,
            Path("/usr/local/bin") / target,
            home / ".npm-global" / "bin" / target,
        ]
        if target == "claude":
            candidates.append(home / ".claude" / "local" / "claude")
        elif target == "codex":
            candidates.append(Path("/Applications/Codex.app/Contents/Resources/codex"))

    for fb in candidates:
        if fb.exists():
            return str(fb)

    # 3. OpenAI Codex Windows Desktop App bundled codex.exe
    if target == "codex":
        store_codex = _find_windows_store_codex()
        if store_codex:
            return store_codex

    return None


def resolve_cli_binary(
    raw_cmd: str,
    display_name: str,
    source: str = "auto",
    target_hint: str | None = None,
) -> str:
    """Resolve CLI binary honoring user-selected source: auto | system | portable | custom."""
    cmd = (raw_cmd or "").strip()
    lower = cmd.lower()
    src = (source or "auto").strip().lower()

    alias_map = {
        "agy": "agy",
        "agy.exe": "agy",
        "claude": "claude",
        "claude.exe": "claude",
        "claude.cmd": "claude",
        "codex": "codex",
        "codex.exe": "codex",
        "codex.cmd": "codex",
    }
    target_key = (target_hint or "").strip().lower() or alias_map.get(lower) or ""

    if src == "portable":
        p = find_portable_cli_binary(target_key) if target_key else None
        if p:
            return p
        raise FileNotFoundError(
            f"当前设置为【仅调用软件内置】，但 tools/{target_key or 'cli'} 中尚未下载 {display_name}，请点击“按需下载”或切换为“系统已安装”。"
        )

    if src == "system":
        s = find_system_cli_binary(target_key) if target_key else (shutil.which(cmd) if cmd else None)
        if s:
            return s
        raise FileNotFoundError(
            f"当前设置为【仅调用系统已安装】，未在系统中检测到 {display_name}。请先安装系统版，或切换为“软件内置”并按需下载。"
        )

    if src == "custom":
        if cmd and Path(cmd).exists():
            return cmd
        if cmd:
            resolved = shutil.which(cmd)
            if resolved:
                return resolved
        raise FileNotFoundError(
            f"当前设置为【自定义路径】，未找到指定文件：{cmd or '(未填写)'}"
        )

    # Default: auto (prefer system-installed CLI first, then portable neo/tools, then explicit path)
    if target_key:
        s = find_system_cli_binary(target_key)
        if s:
            return s
        p = find_portable_cli_binary(target_key)
        if p:
            return p

    if cmd and Path(cmd).exists():
        return cmd
    if cmd:
        resolved = shutil.which(cmd)
        if resolved:
            return resolved

    raise FileNotFoundError(
        f"未检测到 {display_name}（系统与软件内置均未找到）。可点击“按需下载”或填写自定义路径。"
    )


def run_cli_hidden(
    cmd_list: list[str],
    stdin_text: str | None = None,
    timeout: int = 180,
    should_stop: Callable[[], bool] | None = None,
    cwd: str | None = None,
) -> str:
    proc = subprocess.Popen(
        cmd_list,
        stdin=subprocess.PIPE if stdin_text is not None else subprocess.DEVNULL,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        encoding="utf-8",
        errors="replace",
        cwd=cwd,
        **hidden_subprocess_kwargs(),
    )
    out_holder: list[str] = ["", ""]
    err_holder: list[BaseException | None] = [None]

    def _comm() -> None:
        try:
            so, se = proc.communicate(input=stdin_text)
            out_holder[0] = so or ""
            out_holder[1] = se or ""
        except BaseException as exc:
            err_holder[0] = exc

    t = threading.Thread(target=_comm, daemon=True)
    t.start()
    deadline = time.time() + max(1, int(timeout))

    while t.is_alive():
        if should_stop and should_stop():
            try:
                proc.terminate()
            except Exception:
                pass
            t.join(timeout=1.0)
            if t.is_alive():
                try:
                    proc.kill()
                except Exception:
                    pass
                t.join(timeout=0.5)
            raise RuntimeError("用户已中止推理任务")
        if time.time() >= deadline:
            try:
                proc.terminate()
            except Exception:
                pass
            t.join(timeout=1.0)
            if t.is_alive():
                try:
                    proc.kill()
                except Exception:
                    pass
                t.join(timeout=0.5)
            raise subprocess.TimeoutExpired(cmd_list, timeout)
        t.join(timeout=0.2)

    if err_holder[0] is not None:
        raise err_holder[0]

    stdout = out_holder[0].strip()
    stderr = out_holder[1].strip()
    rc = proc.returncode if proc.returncode is not None else -1
    if rc != 0 and not stdout:
        raise RuntimeError(f"CLI 执行失败 (退出码 {rc}): {stderr or '无错误详情'}")
    if not stdout:
        raise RuntimeError(f"CLI 无输出 (退出码 {rc}): {stderr}")
    return stdout


def invoke_cli_prompt(
    target: str,
    prompt: str,
    config: dict[str, Any],
    images: list[str] | None = None,
    should_stop: Callable[[], bool] | None = None,
) -> str:
    """Invoke agy / claude / codex with a prompt using current config and return raw response text."""
    target = (target or "").strip().lower()
    if target not in CLI_DISPLAY_NAMES:
        raise ValueError(f"不支持的 CLI 目标: {target}")
    disp = CLI_DISPLAY_NAMES[target]
    bin_path = resolve_cli_binary(
        config.get(f"{target}_path", target),
        disp,
        source=config.get(f"{target}_source", "auto"),
        target_hint=target,
    )

    if target == "agy":
        agy_model = (config.get("agy_model") or "").strip()
        agy_effort = (config.get("agy_effort") or "").strip().lower()
        if not agy_model:
            agy_model, picked_eff = pick_random_agy_gemini_model(preferred_effort=agy_effort)
            config["agy_model"] = agy_model
            if picked_eff:
                agy_effort = picked_eff
                config["agy_effort"] = picked_eff
            try:
                save_config({"agy_model": agy_model, "agy_effort": agy_effort})
            except Exception:
                pass
        eff_for_timeout = agy_effort or embedded_effort
        timeout_sec = 240 if eff_for_timeout in ("high", "xhigh", "max") else 180
        # 优先复用后台常驻的 agy stream-json 会话（消除冷启动耗时）；不支持时自动回退单次调用
        try:
            return agy_daemon.send_prompt(prompt, config, timeout=timeout_sec, should_stop=should_stop)
        except RuntimeError as daemon_err:
            if "用户已中止" in str(daemon_err):
                raise
            event_bus.emit_log(f"[agy] 常驻会话不可用，回退单次调用: {daemon_err}", level="warning")
            agy_daemon.stop()
        except Exception as daemon_err:
            event_bus.emit_log(f"[agy] 常驻会话异常，回退单次调用: {daemon_err}", level="warning")
            agy_daemon.stop()
        cmd = [bin_path, "--disable-slash-commands"]
        if agy_model:
            cmd.extend(["--model", agy_model])
        if agy_effort and agy_effort != embedded_effort:
            cmd.extend(["--effort", agy_effort])
        cmd.extend(["-p", prompt, "--output-format", "json"])
        # 将工作目录隔离到轻量的截图临时目录，避免 agy 扫描整个项目目录引发多余开销
        IMG_DIR.mkdir(parents=True, exist_ok=True)
        raw = run_cli_hidden(cmd, timeout=timeout_sec, should_stop=should_stop, cwd=str(IMG_DIR))
        try:
            env = json.loads(raw)
            return env.get("response", raw) if isinstance(env, dict) else raw
        except json.JSONDecodeError:
            return raw

    if target == "claude":
        claude_model = (config.get("claude_model") or "").strip()
        claude_effort = (config.get("claude_effort") or "").strip().lower()
        cmd = [bin_path]
        if claude_model:
            cmd.extend(["--model", claude_model])
        if claude_effort:
            cmd.extend(["--effort", claude_effort])
        cmd.extend(["-p", "--output-format", "json"])
        timeout_sec = 240 if claude_effort in ("high", "max") else 180
        raw = run_cli_hidden(cmd, stdin_text=prompt, timeout=timeout_sec, should_stop=should_stop)
        try:
            env = json.loads(raw)
            if isinstance(env, dict):
                if env.get("is_error"):
                    raise RuntimeError(f"Claude Code 返回错误: {env.get('result', raw)}")
                return env.get("result", raw)
            return raw
        except json.JSONDecodeError:
            return raw

    if target == "codex":
        codex_model = (config.get("codex_model") or "").strip()
        codex_effort = (config.get("codex_effort") or "").strip().lower()
        cmd = [bin_path, "exec", "--skip-git-repo-check", "--ephemeral", "--color", "never"]
        if codex_model:
            cmd.extend(["--model", codex_model])
        if codex_effort:
            cmd.extend(["-c", f'model_reasoning_effort="{codex_effort}"'])
        for img in images or []:
            if img and Path(img).exists():
                cmd.extend(["-i", str(img)])
        cmd.append("-")
        timeout_sec = 240 if codex_effort in ("high", "xhigh", "max", "ultra") else 180
        return run_cli_hidden(cmd, stdin_text=prompt, timeout=timeout_sec, should_stop=should_stop)

    raise ValueError(f"未知 CLI 目标: {target}")


def check_cli_status(
    target: str,
    config: dict[str, Any],
    timeout_sec: int = CLI_STATUS_TIMEOUT_SEC,
) -> dict[str, Any]:
    """Silently check installation and authentication status of a CLI with a strict timeout."""
    target = (target or "").strip().lower()
    disp = CLI_DISPLAY_NAMES.get(target, target)
    cfg_key = f"{target}_path"
    source_pref = (config.get(f"{target}_source") or "auto").strip().lower()
    portable_path = get_portable_cli_path(target)
    portable_exists = portable_path.exists()
    system_path = find_system_cli_binary(target)

    try:
        bin_path = resolve_cli_binary(
            config.get(cfg_key, target),
            disp,
            source=source_pref,
            target_hint=target,
        )
    except FileNotFoundError as e:
        return {
            "target": target,
            "installed": False,
            "ok": False,
            "timed_out": False,
            "portable": portable_exists,
            "system_available": bool(system_path),
            "source_used": "",
            "path": "",
            "message": str(e),
        }

    try:
        is_portable = portable_exists and Path(bin_path).resolve() == portable_path.resolve()
    except Exception:
        is_portable = False
    if source_pref == "custom":
        src_tag = "[自定义路径]"
        source_used = "custom"
    elif is_portable:
        src_tag = "[软件内置]"
        source_used = "portable"
    else:
        src_tag = "[系统已装]"
        source_used = "system"

    timed_out = False
    try:
        if target == "agy":
            res = subprocess.run(
                [bin_path, "models"],
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=timeout_sec,
                **hidden_subprocess_kwargs(),
            )
            lines = [
                ln.strip()
                for ln in (res.stdout or "").splitlines()
                if ln.strip() and not ln.strip().lower().startswith("fetching")
            ]
            if res.returncode == 0 and lines:
                ok, msg = True, f"{src_tag} 已登录授权（{len(lines)} 个可用档位）"
            else:
                err = ANSI_ESCAPE_RE.sub("", (res.stderr or res.stdout or "")).strip()
                ok, msg = False, f"{src_tag} 未登录：{err[:60] or '请点击登录授权'}"

        elif target == "claude":
            res = subprocess.run(
                [bin_path, "auth", "status"],
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=timeout_sec,
                **hidden_subprocess_kwargs(),
            )
            out = ANSI_ESCAPE_RE.sub("", (res.stdout or "")).strip()
            err = ANSI_ESCAPE_RE.sub("", (res.stderr or "")).strip()
            ok = False
            msg = ""
            try:
                data = json.loads(out)
                if isinstance(data, dict):
                    ok = bool(data.get("loggedIn") or data.get("authenticated"))
                    account = data.get("email") or data.get("authMethod") or ""
                    if ok:
                        msg = f"{src_tag} 已登录授权（{account}）" if account else f"{src_tag} 已登录授权"
                    else:
                        msg = f"{src_tag} 未登录，请点击登录授权"
            except json.JSONDecodeError:
                low = (out + " " + err).lower()
                if res.returncode == 0 and ("logged in" in low or "authenticated" in low) and "not logged" not in low:
                    ok, msg = True, f"{src_tag} 已登录授权"
                else:
                    msg = f"{src_tag} {(out or err or '未登录，请点击登录授权')[:60]}"

        elif target == "codex":
            res = subprocess.run(
                [bin_path, "login", "status"],
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=timeout_sec,
                **hidden_subprocess_kwargs(),
            )
            out = ANSI_ESCAPE_RE.sub("", (res.stdout or "")).strip()
            err = ANSI_ESCAPE_RE.sub("", (res.stderr or "")).strip()
            combined = (out + " " + err).strip()
            low = combined.lower()
            if "codex-exec-server" in low or "unrecognized subcommand 'login'" in low:
                ok = False
                msg = f"{src_tag} 检测到错误程序 (codex-exec-server)，请重新点击“按需下载”或切换为“系统已安装 CLI”"
            elif res.returncode == 0 and ("logged in" in low or "authenticated" in low) and "not logged" not in low:
                ok, msg = True, f"{src_tag} 已登录授权"
            else:
                auth_file = Path.home() / ".codex" / "auth.json"
                if auth_file.exists() and auth_file.stat().st_size > 10:
                    ok, msg = True, f"{src_tag} 已登录授权（检测到本地账号凭据）"
                else:
                    ok, msg = False, f"{src_tag} {combined[:60] or '未登录，请点击登录授权'}"
        else:
            ok, msg = False, f"未知目标: {target}"
    except subprocess.TimeoutExpired:
        timed_out = True
        ok = False
        msg = f"{src_tag} 检测超时，请重新检测"
    except Exception as e:
        ok, msg = False, f"{src_tag} 检测失败: {str(e)[:60]}"

    if not timed_out:
        record_cli_auth_state(target, ok, msg)

    return {
        "target": target,
        "installed": True,
        "ok": ok,
        "timed_out": timed_out,
        "portable": portable_exists,
        "system_available": bool(system_path),
        "source_used": source_used,
        "path": bin_path,
        "message": msg,
    }


def _terminate_processes_under_dir(target_dir: Path) -> None:
    """Terminate processes whose executable resides inside target_dir (never touches system CLIs)."""
    if sys.platform == "darwin":
        try:
            prefix = str(target_dir.resolve())
            subprocess.run(
                ["pkill", "-f", prefix],
                stdin=subprocess.DEVNULL,
                capture_output=True,
                timeout=4,
            )
        except Exception:
            pass
        return
    if os.name != "nt":
        return
    norm_prefix = str(target_dir.resolve()).lower().rstrip("\\") + "\\"
    ps_script = (
        "$prefix = " + json.dumps(norm_prefix) + "; "
        "Get-CimInstance Win32_Process | Where-Object { "
        "$_.ExecutablePath -and $_.ExecutablePath.ToLower().StartsWith($prefix) "
        "} | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }"
    )
    try:
        subprocess.run(
            ["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", ps_script],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            timeout=6,
            **hidden_subprocess_kwargs(),
        )
    except Exception:
        pass


def uninstall_portable_cli(target: str) -> tuple[bool, str]:
    target = (target or "").strip().lower()
    portable_dir = get_portable_cli_path(target).parent
    if not portable_dir.exists():
        return True, "未找到内置 CLI 文件，无需卸载。"

    # 1. 先停止可能正在运行的相关下载/授权会话
    try:
        cli_installer.cancel(target)
    except Exception:
        pass
    try:
        if cli_auth_manager._target == target:
            cli_auth_manager.stop()
    except Exception:
        pass

    def _on_rm_error(func: Any, path: str, _exc_info: Any) -> None:
        try:
            os.chmod(path, 0o700)
            func(path)
        except Exception:
            pass

    last_err: Exception | None = None
    for attempt in range(4):
        try:
            shutil.rmtree(portable_dir, onerror=_on_rm_error)
            if not portable_dir.exists():
                msg = f"已卸载软件目录内的 {target} 组件: {portable_dir}"
                event_bus.emit_log(msg)
                return True, msg
        except Exception as e:
            last_err = e
        if attempt == 0:
            _terminate_processes_under_dir(portable_dir)
        time.sleep(0.4)

    return False, f"卸载失败（可能程序仍在占用）: {last_err or '目录未能删除'}"


class CLIInstallManager:
    """On-demand multi-threaded downloader for desktop CLIs into tools/<target>/ with SSE progress."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._cancel_flags: dict[str, bool] = {}
        self._cancel_events: dict[str, threading.Event] = {}
        self._running: dict[str, bool] = {}
        self._states: dict[str, dict[str, Any]] = {}

    def is_running(self, target: str) -> bool:
        with self._lock:
            return self._running.get(target, False)

    def get_states(self) -> dict[str, dict[str, Any]]:
        with self._lock:
            return {k: dict(v) for k, v in self._states.items()}

    def cancel(self, target: str) -> None:
        with self._lock:
            self._cancel_flags[target] = True
            evt = self._cancel_events.get(target)
            if evt is not None:
                evt.set()

    def start_install(self, target: str) -> tuple[bool, str]:
        target = (target or "").strip().lower()
        if target not in CLI_DISPLAY_NAMES:
            return False, f"不支持的下载目标: {target}"
        if os.name != "nt" and sys.platform != "darwin":
            return False, "当前一键按需下载仅提供 Windows / macOS 预编译版本；其他平台请手动安装后在路径栏填写。"
        with self._lock:
            if self._running.get(target):
                return False, f"{target} 正在下载中，请稍候。"
            self._running[target] = True
            self._cancel_flags[target] = False
            self._cancel_events[target] = threading.Event()
            self._states[target] = {
                "target": target,
                "stage": "starting",
                "percent": 0,
                "message": "正在连接官方源...",
                "done": False,
                "ok": False,
                "running": True,
            }

        t = threading.Thread(target=self._run_install, args=(target,), daemon=True)
        t.start()
        return True, f"开始下载 {CLI_DISPLAY_NAMES[target]}"

    def _emit(self, target: str, stage: str, percent: int, message: str, done: bool = False, ok: bool = False) -> None:
        payload = {
            "target": target,
            "stage": stage,
            "percent": percent,
            "message": message,
            "done": done,
            "ok": ok,
            "running": not done,
        }
        with self._lock:
            self._states[target] = dict(payload)
        event_bus.publish("cli_install", payload)

    def _fetch_text(self, url: str, timeout: int = 25) -> str:
        req = urllib.request.Request(url, headers={"User-Agent": "XxtAssistant/2.0"})
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.read().decode("utf-8", errors="replace")

    @staticmethod
    def _format_speed(bps: int) -> str:
        if bps >= 1024 * 1024:
            return f"{bps / (1024 * 1024):.1f} MB/s"
        if bps >= 1024:
            return f"{bps // 1024} KB/s"
        if bps > 0:
            return f"{bps} B/s"
        return ""

    def _download(self, target: str, url: str, dest_part: Path, hash_algo: str | None = None, expected_total: int = 0) -> str:
        with self._lock:
            cancel_evt = self._cancel_events.get(target)
            if cancel_evt is None:
                cancel_evt = threading.Event()
                self._cancel_events[target] = cancel_evt
            if self._cancel_flags.get(target):
                cancel_evt.set()

        def _on_progress(prog: DownloadProgress) -> None:
            dl_mb = prog.downloaded_bytes / (1024 * 1024)
            spd = self._format_speed(prog.speed_bytes_per_sec)
            spd_suffix = f" · {spd}" if spd else ""
            if prog.total_bytes > 0:
                tot_mb = prog.total_bytes / (1024 * 1024)
                pct = min(99, int(prog.downloaded_bytes * 100 / prog.total_bytes))
                self._emit(
                    target,
                    "downloading",
                    pct,
                    f"已下载 {dl_mb:.1f} MB / {tot_mb:.1f} MB ({pct}%){spd_suffix}",
                )
            else:
                self._emit(target, "downloading", -1, f"已下载 {dl_mb:.1f} MB ...{spd_suffix}")

        try:
            res = download_file_multithreaded(
                url,
                dest_part,
                user_agent="XxtAssistant/2.0",
                expected_total=expected_total,
                hash_algo=hash_algo,
                resume=False,
                cancel_event=cancel_evt,
                on_progress=_on_progress,
            )
            return res.digest
        except DownloadCancelledError as exc:
            raise InterruptedError("用户取消了下载") from exc

    def _extract_tar_binary(
        self,
        archive_path: Path,
        dest_exe: Path,
        expected_names: set[str],
    ) -> None:
        """Extract the primary CLI executable from a macOS .tar.gz archive safely."""
        aux_words = ("exec-server", "app-server", "sandbox", "proxy", "runner", "code-mode")
        with tarfile.open(archive_path, "r:*") as tf:
            file_members = [m for m in tf.getmembers() if m.isfile() and m.size > 0]
            if not file_members:
                raise RuntimeError("压缩包中未找到可执行文件")
            picked = next(
                (m for m in file_members if Path(m.name).name.lower() in expected_names),
                None,
            )
            if picked is None:
                primary = [
                    m for m in file_members
                    if not any(w in Path(m.name).name.lower() for w in aux_words)
                    and not Path(m.name).name.lower().endswith((".txt", ".md", ".json", ".plist"))
                ]
                picked = max(primary or file_members, key=lambda m: m.size)
            src_f = tf.extractfile(picked)
            if src_f is None:
                raise RuntimeError(f"无法读取压缩包内的文件: {picked.name}")
            tmp_exe = dest_exe.parent / f"{dest_exe.name}.extract.tmp"
            with src_f, open(tmp_exe, "wb") as out_f:
                shutil.copyfileobj(src_f, out_f)
            os.replace(tmp_exe, dest_exe)

    @staticmethod
    def _finalize_macos_binary(dest_exe: Path) -> None:
        """Mark executable (+x) and clear macOS quarantine attribute so Gatekeeper does not block it."""
        try:
            st = dest_exe.stat()
            dest_exe.chmod(st.st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
        except Exception:
            pass
        if sys.platform == "darwin":
            try:
                subprocess.run(
                    ["xattr", "-d", "com.apple.quarantine", str(dest_exe)],
                    stdin=subprocess.DEVNULL,
                    capture_output=True,
                    timeout=5,
                )
            except Exception:
                pass

    def _run_install(self, target: str) -> None:
        dest_exe = get_portable_cli_path(target)
        dest_dir = dest_exe.parent
        dest_dir.mkdir(parents=True, exist_ok=True)
        temp_part = dest_dir / f"{target}.download.part"
        is_mac = sys.platform == "darwin"
        arm64 = True if is_mac else is_arm64_windows()

        try:
            if target == "agy":
                plat = "darwin_arm64" if is_mac else ("windows_arm64" if arm64 else "windows_amd64")
                manifest_url = f"https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/{plat}.json"
                self._emit(target, "manifest", 0, f"正在获取 agy 官方版本清单 ({plat})...")
                manifest = json.loads(self._fetch_text(manifest_url))
                version = manifest.get("version", "latest")
                dl_url = manifest["url"]
                expected_sha512 = (manifest.get("sha512") or "").strip().lower()
                actual_sha512 = self._download(target, dl_url, temp_part, hash_algo="sha512")
                if expected_sha512 and actual_sha512 != expected_sha512:
                    raise RuntimeError("SHA512 校验失败，请重试。")
                if is_mac and dl_url.lower().endswith((".tar.gz", ".tgz")):
                    self._emit(target, "extracting", 99, "下载完成，正在解压 agy...")
                    self._extract_tar_binary(temp_part, dest_exe, {"agy", "antigravity"})
                    self._finalize_macos_binary(dest_exe)
                else:
                    os.replace(temp_part, dest_exe)
                    if is_mac:
                        self._finalize_macos_binary(dest_exe)
                msg = f"Antigravity (Gemini) v{version} 已安装到 {dest_exe}"
                event_bus.emit_log(msg)
                self._emit(target, "done", 100, msg, done=True, ok=True)

            elif target == "claude":
                plat = "darwin-arm64" if is_mac else ("win32-arm64" if arm64 else "win32-x64")
                base_url = "https://downloads.claude.ai/claude-code-releases"
                self._emit(target, "manifest", 0, f"正在获取 Claude Code 最新版本清单 ({plat})...")
                version = self._fetch_text(f"{base_url}/latest").strip()
                manifest = json.loads(self._fetch_text(f"{base_url}/{version}/manifest.json"))
                plat_info = (manifest.get("platforms") or {}).get(plat)
                if not plat_info:
                    raise RuntimeError(f"官方清单中未找到平台 {plat}")
                expected_sha256 = (plat_info.get("checksum") or "").strip().lower()
                expected_size = int(plat_info.get("size") or 0)
                binary_name = plat_info.get("binary") or ("claude" if is_mac else "claude.exe")
                dl_url = f"{base_url}/{version}/{plat}/{binary_name}"
                actual_sha256 = self._download(target, dl_url, temp_part, hash_algo="sha256", expected_total=expected_size)
                if expected_sha256 and actual_sha256 != expected_sha256:
                    raise RuntimeError("SHA256 校验失败，请重试。")
                os.replace(temp_part, dest_exe)
                if is_mac:
                    self._finalize_macos_binary(dest_exe)
                msg = f"Claude Code v{version} 已安装到 {dest_exe}"
                event_bus.emit_log(msg)
                self._emit(target, "done", 100, msg, done=True, ok=True)

            elif target == "codex":
                if is_mac:
                    triple = "aarch64-apple-darwin"
                    asset_name = f"codex-{triple}.tar.gz"
                else:
                    triple = "aarch64-pc-windows-msvc" if arm64 else "x86_64-pc-windows-msvc"
                    asset_name = f"codex-{triple}.exe.zip"
                self._emit(target, "manifest", 0, f"正在查询 OpenAI Codex CLI 官方发布 ({triple})...")
                rel = json.loads(self._fetch_text("https://api.github.com/repos/openai/codex/releases/latest"))
                tag = rel.get("tag_name", "latest")
                asset = next((a for a in rel.get("assets", []) if a.get("name") == asset_name), None)
                if not asset or not asset.get("browser_download_url"):
                    raise RuntimeError(f"未找到安装包 {asset_name}")
                dl_url = asset["browser_download_url"]
                expected_size = int(asset.get("size") or 0)
                self._download(target, dl_url, temp_part, expected_total=expected_size)
                if is_mac:
                    self._emit(target, "extracting", 99, "下载完成，正在解压 codex...")
                    self._extract_tar_binary(temp_part, dest_exe, {f"codex-{triple}", "codex"})
                    self._finalize_macos_binary(dest_exe)
                else:
                    self._emit(target, "extracting", 99, "下载完成，正在解压 codex.exe...")
                    with zipfile.ZipFile(temp_part, "r") as zf:
                        exe_infos = [info for info in zf.infolist() if info.filename.lower().endswith(".exe")]
                        if not exe_infos:
                            raise RuntimeError("压缩包中未找到 .exe 文件")
                        expected_exact = {f"codex-{triple}.exe", "codex.exe"}
                        picked = next(
                            (i for i in exe_infos if Path(i.filename).name.lower() in expected_exact),
                            None,
                        )
                        if picked is None:
                            aux_words = ("exec-server", "app-server", "sandbox", "proxy", "runner", "code-mode")
                            primary = [
                                i for i in exe_infos
                                if not any(w in Path(i.filename).name.lower() for w in aux_words)
                            ]
                            picked = max(primary or exe_infos, key=lambda i: i.file_size)
                        tmp_exe = dest_dir / "codex.extract.tmp"
                        with zf.open(picked, "r") as src_f, open(tmp_exe, "wb") as out_f:
                            shutil.copyfileobj(src_f, out_f)
                        os.replace(tmp_exe, dest_exe)
                msg = f"Codex CLI ({tag}) 已安装到 {dest_exe}"
                event_bus.emit_log(msg)
                self._emit(target, "done", 100, msg, done=True, ok=True)
        except Exception as e:
            err = f"下载失败：{e}（官方源可能需要国际网络或代理）"
            event_bus.emit_log(err, level="warning")
            self._emit(target, "error", 0, err, done=True, ok=False)
        finally:
            for cleanup_p in (temp_part, Path(f"{temp_part}.meta.json")):
                if cleanup_p.exists():
                    try:
                        cleanup_p.unlink()
                    except Exception:
                        pass
            with self._lock:
                self._running[target] = False
                self._cancel_events.pop(target, None)


class CLIAuthSessionManager:
    """One-click account OAuth manager: auto-opens embedded WebView & auto-detects completion."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._proc: subprocess.Popen[str] | None = None
        self._target: str = ""
        self._stop_flag = False
        self._session_id = 0
        self._close_window_cb: Callable[[], None] | None = None

    def stop(self) -> None:
        with self._lock:
            self._stop_flag = True
            self._session_id += 1
            proc = self._proc
            close_cb = self._close_window_cb
            self._close_window_cb = None
        if proc and proc.poll() is None:
            try:
                proc.terminate()
                proc.wait(timeout=2)
            except Exception:
                try:
                    proc.kill()
                except Exception:
                    pass
        if close_cb:
            try:
                close_cb()
            except Exception:
                pass

    def send_stdin(self, text: str) -> tuple[bool, str]:
        with self._lock:
            proc = self._proc
        if proc and proc.poll() is None and proc.stdin:
            try:
                proc.stdin.write(text + "\n")
                proc.stdin.flush()
                return True, "已发送"
            except Exception as e:
                return False, str(e)
        return False, "当前没有正在运行的授权进程"

    def _emit(self, target: str, kind: str, text: str, **extra: Any) -> None:
        event_bus.publish(
            "cli_auth",
            {"target": target, "kind": kind, "text": text, **extra},
        )

    def start_oauth(
        self,
        target: str,
        config: dict[str, Any],
        open_url_cb: Callable[[str], None] | None = None,
        close_window_cb: Callable[[], None] | None = None,
    ) -> tuple[bool, str]:
        self.stop()
        target = (target or "").strip().lower()
        disp = CLI_DISPLAY_NAMES.get(target, target)
        try:
            bin_path = resolve_cli_binary(
                config.get(f"{target}_path", target),
                disp,
                source=config.get(f"{target}_source", "auto"),
                target_hint=target,
            )
        except FileNotFoundError as e:
            return False, str(e)

        with self._lock:
            self._target = target
            self._stop_flag = False
            self._session_id += 1
            sid = self._session_id
            self._close_window_cb = close_window_cb

        cfg_copy = config.copy()
        threading.Thread(
            target=self._run_oauth_flow,
            args=(sid, target, bin_path, cfg_copy, open_url_cb),
            daemon=True,
        ).start()
        return True, f"正在启动 {disp} 登录授权..."

    def _clear_desktop_cli_credentials(self, target: str, bin_path: str) -> None:
        logout_cmds: list[list[str]] = []
        files_to_clear: list[Path] = []
        dirs_to_clear: list[Path] = []
        home = Path.home()
        if target == "agy":
            logout_cmds = [[bin_path, "auth", "logout"], [bin_path, "logout"]]
            dirs_to_clear = [
                home / ".agy",
                home / ".antigravity",
                home / ".antigravity-cli",
                home / ".config" / "agy",
                home / ".config" / "antigravity",
                home / ".config" / "antigravity-cli",
            ]
            for gdir in (home / ".gemini", home / ".gemini" / "antigravity"):
                if gdir.is_dir():
                    for fn in ("oauth_creds.json", "google_accounts.json", "credentials.json", "auth.json", "token.json"):
                        files_to_clear.append(gdir / fn)
        elif target == "claude":
            logout_cmds = [[bin_path, "auth", "logout"]]
            files_to_clear = [home / ".claude" / ".credentials.json"]
        elif target == "codex":
            logout_cmds = [[bin_path, "logout"]]
            files_to_clear = [home / ".codex" / "auth.json"]
        for lcmd in logout_cmds:
            try:
                subprocess.run(
                    lcmd,
                    stdin=subprocess.DEVNULL,
                    capture_output=True,
                    timeout=6,
                    **hidden_subprocess_kwargs(),
                )
            except Exception:
                pass
        for d in dirs_to_clear:
            try:
                if d.is_dir():
                    shutil.rmtree(d, ignore_errors=True)
                elif d.is_file():
                    d.unlink(missing_ok=True)
            except Exception:
                pass
        for f in files_to_clear:
            try:
                if f.is_file():
                    f.unlink(missing_ok=True)
            except Exception:
                pass
        record_cli_auth_state(target, False, "")

    def _run_oauth_flow(
        self,
        sid: int,
        target: str,
        bin_path: str,
        config: dict[str, Any],
        open_url_cb: Callable[[str], None] | None,
    ) -> None:
        """Launch login flow directly (no slow pre-check) -> poll only after login starts."""
        if config.get("_force_reauth"):
            self._emit(target, "stage", "正在退出旧账号并跳转浏览器重新授权...")
            self._clear_desktop_cli_credentials(target, bin_path)

        # Start background watcher to detect once the new account completes login
        threading.Thread(
            target=self._poll_authorization,
            args=(sid, target, config),
            daemon=True,
        ).start()

        # agy has no non-TUI `login` subcommand; running it in a hidden pipe with BROWSER=none hangs forever.
        if target == "agy":
            self._launch_agy_interactive_login(sid, bin_path, config)
            return

        if target == "claude":
            cmd = [bin_path, "auth", "login"]
        elif target == "codex":
            cmd = [bin_path, "login"]
        else:
            cmd = [bin_path]

        self._worker(sid, target, cmd, config, open_url_cb)

    def _launch_agy_interactive_login(self, sid: int, bin_path: str, config: dict[str, Any]) -> None:
        """Launch agy in an interactive console (with browser enabled) since agy has no piped login subcommand."""
        try:
            self._emit(
                "agy",
                "stage",
                "已启动 agy 登录引导，请在打开的终端/浏览器中完成登录，软件将自动检测授权状态...",
            )
            self._emit("agy", "output", f"启动 agy 交互登录: {bin_path}")
            if sys.platform == "darwin":
                # macOS: open native Terminal.app to run interactive agy TUI login
                cmd_str = shlex.quote(bin_path)
                osa = f'tell application "Terminal"\nactivate\ndo script {json.dumps(cmd_str)}\nend tell'
                subprocess.run(["osascript", "-e", osa], stdin=subprocess.DEVNULL, capture_output=True, timeout=10)
                # Background _poll_authorization will detect login completion automatically
                return

            popen_kwargs: dict[str, Any] = {}
            if os.name == "nt":
                popen_kwargs["creationflags"] = subprocess.CREATE_NEW_CONSOLE
            proc = subprocess.Popen([bin_path], **popen_kwargs)
            with self._lock:
                if sid != self._session_id or self._stop_flag:
                    proc.terminate()
                    return
                self._proc = proc
            rc = proc.wait()
            with self._lock:
                if sid != self._session_id or self._stop_flag:
                    return
            st = check_cli_status("agy", config, timeout_sec=12)
            if st.get("ok"):
                self._finish_authorized(sid, "agy", st)
            else:
                self._emit(
                    "agy",
                    "finished",
                    f"agy 登录窗口已关闭（退出码 {rc}），当前状态：{st.get('message', '未授权')}",
                    returncode=rc,
                    status=st,
                )
        except Exception as e:
            self._emit("agy", "finished", f"启动 agy 登录失败：{e}", returncode=-1)

    def _finish_authorized(self, sid: int, target: str, status: dict[str, Any]) -> None:
        with self._lock:
            if sid != self._session_id or self._stop_flag:
                return
            self._stop_flag = True
            proc = self._proc
            close_cb = self._close_window_cb
            self._close_window_cb = None

        if proc and proc.poll() is None:
            try:
                proc.terminate()
            except Exception:
                pass
        if close_cb:
            try:
                close_cb()
            except Exception:
                pass

        record_cli_auth_state(target, True, status.get("message", "已登录授权"))
        event_bus.emit_log(f"[{CLI_DISPLAY_NAMES.get(target, target)}] 账号授权成功：{status.get('message', '')}")
        self._emit(target, "authorized", status.get("message", "授权成功"), status=status)

    def _poll_authorization(self, sid: int, target: str, config: dict[str, Any], initial_delay: float = 5.0) -> None:
        """Background watcher: automatically detects when account login succeeds."""
        start_t = time.time()
        steps = max(1, int(initial_delay / 0.1))
        for _ in range(steps):
            with self._lock:
                if sid != self._session_id or self._stop_flag:
                    return
            time.sleep(0.1)
        while time.time() - start_t < 240:
            with self._lock:
                if sid != self._session_id or self._stop_flag:
                    return
            st = check_cli_status(target, config, timeout_sec=10)
            if st.get("ok"):
                self._finish_authorized(sid, target, st)
                return
            for _ in range(25):
                with self._lock:
                    if sid != self._session_id or self._stop_flag:
                        return
                time.sleep(0.1)

    def _worker(
        self,
        sid: int,
        target: str,
        cmd: list[str],
        config: dict[str, Any],
        open_url_cb: Callable[[str], None] | None,
    ) -> None:
        try:
            env = os.environ.copy()
            env.setdefault("NO_COLOR", "1")
            env.setdefault("TERM", "dumb")
            env.setdefault("BROWSER", "none")

            self._emit(target, "stage", "正在获取登录授权地址...")
            proc = subprocess.Popen(
                cmd,
                stdin=subprocess.PIPE,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                encoding="utf-8",
                errors="replace",
                bufsize=1,
                env=env,
                **hidden_subprocess_kwargs(),
            )
            with self._lock:
                if sid != self._session_id or self._stop_flag:
                    proc.terminate()
                    return
                self._proc = proc

            seen_urls: set[str] = set()
            opened_embedded = False

            def _url_timeout_guard() -> None:
                time.sleep(15.0)
                with self._lock:
                    if sid != self._session_id or self._stop_flag:
                        return
                if not seen_urls:
                    self._emit(
                        target,
                        "stage",
                        "超过 15 秒未收到授权链接（请检查网络/代理，或点击取消后重试）",
                    )

            threading.Thread(target=_url_timeout_guard, daemon=True).start()

            if proc.stdout:
                for raw_line in iter(proc.stdout.readline, ""):
                    with self._lock:
                        if sid != self._session_id or self._stop_flag:
                            break
                    clean = ANSI_ESCAPE_RE.sub("", raw_line).rstrip("\r\n")
                    if clean:
                        self._emit(target, "output", clean)
                        for m in URL_EXTRACT_RE.findall(clean):
                            u = m.rstrip(".,;:)")
                            if u not in seen_urls:
                                seen_urls.add(u)
                                self._emit(target, "url", "已在内置浏览器打开登录页，请在页面中输入账号登录...", url=u)
                                if not opened_embedded and open_url_cb:
                                    opened_embedded = True
                                    try:
                                        open_url_cb(u)
                                    except Exception:
                                        pass
            rc = proc.wait()
            with self._lock:
                if sid != self._session_id or self._stop_flag:
                    return
            st = check_cli_status(target, config, timeout_sec=CLI_STATUS_TIMEOUT_SEC)
            if st.get("ok"):
                self._finish_authorized(sid, target, st)
            else:
                self._emit(
                    target,
                    "finished",
                    f"授权流程已结束（退出码 {rc}），当前状态：{st.get('message', '未授权')}",
                    returncode=rc,
                    status=st,
                )
        except Exception as e:
            self._emit(target, "finished", f"启动登录流程失败：{e}", returncode=-1)


class AgyBackgroundDaemon:
    """Keep a single warmed-up `agy --input-format stream-json --output-format stream-json` process alive.

    - Starts asynchronously when the user selects Antigravity (Gemini) and is logged in.
    - Reuses the warmed process across turns with zero cold-start overhead.
    - Automatically stops when switching to another provider or exiting the app.
    """

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._turn_lock = threading.Lock()
        self._proc: subprocess.Popen[str] | None = None
        self._stdout_queue: queue.Queue[str | None] = queue.Queue()
        self._reader_thread: threading.Thread | None = None
        self._starter_gen = 0
        self._signature: tuple[str, str, str] | None = None
        self._status = "idle"  # idle | starting | ready | error
        self._message = ""
        self._cmd_wrapper: Callable[[str, list[str]], list[str]] | None = None
        self._env_builder: Callable[[], dict[str, str]] | None = None
        self._skip_predicate: Callable[[dict[str, Any]], bool] | None = None

    def configure_platform(
        self,
        *,
        cmd_wrapper: Callable[[str, list[str]], list[str]] | None = None,
        env_builder: Callable[[], dict[str, str]] | None = None,
        skip_predicate: Callable[[dict[str, Any]], bool] | None = None,
    ) -> None:
        self._cmd_wrapper = cmd_wrapper
        self._env_builder = env_builder
        self._skip_predicate = skip_predicate

    def get_state(self) -> dict[str, Any]:
        with self._lock:
            sig = self._signature
            return {
                "status": self._status,
                "model": sig[1] if sig else "",
                "effort": sig[2] if sig else "",
                "message": self._message,
            }

    def _emit_state(self) -> None:
        try:
            event_bus.publish("agy_daemon", self.get_state())
        except Exception:
            pass

    def _set_state(self, status: str, message: str = "", signature: tuple[str, str, str] | None = None) -> None:
        with self._lock:
            self._status = status
            self._message = message
            if signature is not None:
                self._signature = signature
            elif status == "idle":
                self._signature = None
        self._emit_state()

    def _build_cmd(self, bin_path: str, agy_model: str, agy_effort: str) -> list[str]:
        args = [
            "--disable-slash-commands",
            "--input-format",
            "stream-json",
            "--output-format",
            "stream-json",
        ]
        if agy_model:
            args.extend(["--model", agy_model])
        _, _, embedded_effort = split_agy_model_id(agy_model)
        if agy_effort and agy_effort != embedded_effort:
            args.extend(["--effort", agy_effort])
        args.extend(["-p", ""])
        if self._cmd_wrapper is not None:
            return self._cmd_wrapper(bin_path, args)
        return [bin_path, *args]

    def _resolve_target(self, config: dict[str, Any]) -> tuple[str, str, str] | None:
        provider = (config.get("ai_provider") or "").strip()
        if provider not in ("Antigravity (Gemini)", "Antigravity (agy)"):
            return None
        if self._skip_predicate is not None and self._skip_predicate(config):
            return None
        if not get_local_cli_auth_hint("agy", config).get("logged_in"):
            return None
        try:
            bin_path = resolve_cli_binary(
                config.get("agy_path", "agy"),
                CLI_DISPLAY_NAMES["agy"],
                source=config.get("agy_source", "auto"),
                target_hint="agy",
            )
        except Exception:
            return None
        agy_model = (config.get("agy_model") or "").strip()
        agy_effort = (config.get("agy_effort") or "").strip().lower()
        return (bin_path, agy_model, agy_effort)

    def _terminate_proc_locked(self) -> subprocess.Popen[str] | None:
        proc = self._proc
        self._proc = None
        return proc

    @staticmethod
    def _shutdown_proc(proc: subprocess.Popen[str] | None) -> None:
        if proc is None:
            return
        try:
            if proc.stdin:
                proc.stdin.close()
        except Exception:
            pass
        try:
            proc.terminate()
        except Exception:
            pass
        try:
            proc.wait(timeout=1.5)
        except Exception:
            try:
                proc.kill()
            except Exception:
                pass

    def stop(self) -> None:
        with self._lock:
            self._starter_gen += 1
            proc = self._terminate_proc_locked()
            was_active = proc is not None or self._status in ("starting", "ready", "error")
            self._status = "idle"
            self._message = ""
            self._signature = None
            self._stdout_queue = queue.Queue()
        self._shutdown_proc(proc)
        if was_active:
            self._emit_state()

    def _start_async(self, sig: tuple[str, str, str]) -> None:
        bin_path, agy_model, agy_effort = sig
        with self._lock:
            self._starter_gen += 1
            gen = self._starter_gen
            old_proc = self._terminate_proc_locked()
            self._status = "starting"
            self._message = "正在后台启动 Antigravity 引擎..."
            self._signature = sig
            q: queue.Queue[str | None] = queue.Queue()
            self._stdout_queue = q
        self._shutdown_proc(old_proc)
        self._emit_state()

        def _worker() -> None:
            try:
                IMG_DIR.mkdir(parents=True, exist_ok=True)
                cmd = self._build_cmd(bin_path, agy_model, agy_effort)
                env = self._env_builder() if self._env_builder is not None else None
                proc = subprocess.Popen(
                    cmd,
                    stdin=subprocess.PIPE,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.PIPE,
                    text=True,
                    encoding="utf-8",
                    errors="replace",
                    cwd=str(IMG_DIR),
                    env=env,
                    **hidden_subprocess_kwargs(),
                )
            except Exception as exc:
                with self._lock:
                    if gen != self._starter_gen:
                        return
                    self._status = "error"
                    self._message = f"后台启动失败: {exc}"
                self._emit_state()
                return

            with self._lock:
                if gen != self._starter_gen:
                    self._shutdown_proc(proc)
                    return
                self._proc = proc

            def _reader() -> None:
                try:
                    if proc.stdout is not None:
                        for line in iter(proc.stdout.readline, ""):
                            q.put(line)
                            try:
                                obj = json.loads(line)
                            except Exception:
                                obj = None
                            if isinstance(obj, dict) and obj.get("event") == "init":
                                with self._lock:
                                    if gen == self._starter_gen and self._status == "starting":
                                        self._status = "ready"
                                        self._message = "Antigravity 后台已就绪"
                                        emit_ready = True
                                    else:
                                        emit_ready = False
                                if emit_ready:
                                    self._emit_state()
                finally:
                    q.put(None)
                    with self._lock:
                        if gen == self._starter_gen and self._proc is proc:
                            self._proc = None
                            if self._status in ("starting", "ready"):
                                self._status = "idle"
                                self._message = ""
                                emit_exit = True
                            else:
                                emit_exit = False
                        else:
                            emit_exit = False
                    if emit_exit:
                        self._emit_state()

            rt = threading.Thread(target=_reader, name="AgyDaemonReader", daemon=True)
            with self._lock:
                self._reader_thread = rt
            rt.start()

        threading.Thread(target=_worker, name="AgyDaemonStarter", daemon=True).start()

    def sync_with_config(self, config: dict[str, Any]) -> None:
        sig = self._resolve_target(config)
        if sig is None:
            self.stop()
            return
        with self._lock:
            if (
                self._signature == sig
                and self._status in ("starting", "ready")
                and (self._proc is None or self._proc.poll() is None)
            ):
                return
        self._start_async(sig)

    def send_prompt(
        self,
        prompt: str,
        config: dict[str, Any],
        timeout: int = 180,
        should_stop: Callable[[], bool] | None = None,
    ) -> str:
        sig = self._resolve_target(config)
        if sig is None:
            raise RuntimeError("Antigravity (Gemini) 未选择或未登录")

        with self._turn_lock:
            self.sync_with_config(config)

            # Wait for daemon init (up to 25s)
            ready_deadline = time.time() + 25.0
            while True:
                if should_stop and should_stop():
                    self.stop()
                    raise RuntimeError("用户已中止推理任务")
                with self._lock:
                    st = self._status
                    proc = self._proc
                    q = self._stdout_queue
                    msg = self._message
                if st == "ready" and proc is not None and proc.poll() is None:
                    break
                if st == "error":
                    raise RuntimeError(msg or "agy 后台启动失败")
                if time.time() >= ready_deadline:
                    self.stop()
                    raise TimeoutError("agy 后台启动超时")
                time.sleep(0.1)

            # Drain any leftover init/stale lines before sending this turn
            while True:
                try:
                    q.get_nowait()
                except queue.Empty:
                    break

            payload = json.dumps({"event": "user", "message": {"content": prompt}}, ensure_ascii=False) + "\n"
            try:
                assert proc.stdin is not None
                proc.stdin.write(payload)
                proc.stdin.flush()
            except Exception as exc:
                self.stop()
                raise RuntimeError(f"向 agy 后台发送请求失败: {exc}") from exc

            deadline = time.time() + max(1, int(timeout))
            while True:
                if should_stop and should_stop():
                    self.stop()
                    raise RuntimeError("用户已中止推理任务")
                remaining = deadline - time.time()
                if remaining <= 0:
                    self.stop()
                    raise TimeoutError(f"agy 后台推理超时 ({timeout}s)")
                try:
                    line = q.get(timeout=min(0.2, remaining))
                except queue.Empty:
                    continue
                if line is None:
                    raise RuntimeError("agy 后台进程已意外退出")
                try:
                    obj = json.loads(line)
                except Exception:
                    continue
                if isinstance(obj, dict) and obj.get("event") == "result":
                    res = obj.get("result") or {}
                    err_text = str(res.get("error") or "").strip()
                    status_text = str(res.get("status") or "").strip().upper()
                    if err_text or status_text == "ERROR":
                        raise RuntimeError(err_text or "agy 返回错误")
                    return str(res.get("response") or "")


def get_installed_cli_versions(config: dict[str, Any], timeout_sec: float = 2.5) -> list[dict[str, str]]:
    """Return installed desktop CLI tools and their detected version strings (omitting uninstalled tools)."""
    results: list[dict[str, str]] = []
    ver_re = re.compile(r"(?:^|[^0-9])(v?\d+\.\d+(?:\.\d+)*(?:[-+._][0-9A-Za-z.-]+)?)")
    for target in ("agy", "claude", "codex"):
        disp = CLI_DISPLAY_NAMES.get(target, target)
        cfg_key = f"{target}_path"
        source_pref = (config.get(f"{target}_source") or "auto").strip().lower()
        try:
            bin_path = resolve_cli_binary(
                config.get(cfg_key, target),
                disp,
                source=source_pref,
                target_hint=target,
            )
        except FileNotFoundError:
            continue
        except Exception:
            continue

        version_text = ""
        try:
            res = subprocess.run(
                [bin_path, "--version"],
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=timeout_sec,
                **hidden_subprocess_kwargs(),
            )
            raw = f"{res.stdout or ''}\n{res.stderr or ''}".strip()
            for line in raw.splitlines():
                line_s = line.strip()
                if not line_s:
                    continue
                m = ver_re.search(line_s)
                if m:
                    v = m.group(1).strip()
                    version_text = v if v.lower().startswith("v") else f"v{v}"
                    break
        except Exception:
            pass

        results.append(
            {
                "id": target,
                "name": disp,
                "version": version_text or "已安装",
            }
        )
    return results


cli_installer = CLIInstallManager()
cli_auth_manager = CLIAuthSessionManager()
agy_daemon = AgyBackgroundDaemon()
atexit.register(agy_daemon.stop)
