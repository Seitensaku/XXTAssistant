"""Windows Edge WebView2 dual-pane desktop shell (reuses system Chromium, ~0 MB browser footprint).

Features:
- Full Windows 11 Fluent Design integration: live sync with Windows Dark/Light mode,
  7-shade system AccentPalette, Transparency Effects toggle, and Animation Effects toggle
- Selectable Windows 11 22H2+ Mica / Acrylic material, with synchronized toolbar painting
  composited transparently behind the right-side HTML WebView2 panel, with automatic
  opaque Fluent fallback when Windows transparency effects are disabled
- Left pane : Chaoxing browser (persistent cookies, cross-origin iframe tracking, CDP screenshots)
- Right pane: Responsive HTML/CSS/JS control frontend served by neo.core.server
- Auto-opening & auto-closing embedded OAuth browser dialog for CLI account login
"""

from __future__ import annotations

import base64
import ctypes
import json
import math
import os
import threading
import time
import webbrowser
import winreg
from pathlib import Path
from typing import Any

from core.bridge import BrowserBridge, CHAOXING_HOME_URL, FrameInfo, PipelineController
from core.config import load_config, save_config
from core.paths import NEO_ROOT, PROFILE_DIR, event_bus, log
from core.scripts import build_always_foreground_init_js
from desktop.viewport_layout import (
    compute_browser_zoom,
    compute_pane_widths,
    normalize_viewport_config,
    step_manual_zoom_percent,
)
from desktop.windows_material import apply_acrylic_backdrop, set_client_alpha
from desktop.windows_controls import _coalesce_mousemove_x


def _rgb_to_hex(r: int, g: int, b: int) -> str:
    return f"#{max(0, min(255, int(r))):02x}{max(0, min(255, int(g))):02x}{max(0, min(255, int(b))):02x}"


def _hex_to_rgb(hex_color: str) -> tuple[int, int, int]:
    h = (hex_color or "").strip().lstrip("#")
    if len(h) == 6:
        try:
            return int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16)
        except ValueError:
            pass
    return 0, 120, 212


def _mix_rgb(c1: tuple[int, int, int], c2: tuple[int, int, int], ratio: float) -> tuple[int, int, int]:
    t = max(0.0, min(1.0, float(ratio)))
    return (
        int(round(c1[0] + (c2[0] - c1[0]) * t)),
        int(round(c1[1] + (c2[1] - c1[1]) * t)),
        int(round(c1[2] + (c2[2] - c1[2]) * t)),
    )


def _contrast_text_for_rgb(r: int, g: int, b: int) -> str:
    """Microsoft Fluent / WCAG 2.1 relative luminance check for TextOnAccentFillColorPrimary."""
    def _lin(ch: int) -> float:
        s = ch / 255.0
        return s / 12.92 if s <= 0.03928 else ((s + 0.055) / 1.055) ** 2.4

    lum = 0.2126 * _lin(r) + 0.7152 * _lin(g) + 0.0722 * _lin(b)
    return "#000000" if lum > 0.179 else "#ffffff"


def is_windows_dark_mode() -> bool:
    """Read Windows AppsUseLightTheme registry key (0 = Dark, 1 = Light)."""
    try:
        with winreg.OpenKey(
            winreg.HKEY_CURRENT_USER,
            r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize",
        ) as key:
            val, _ = winreg.QueryValueEx(key, "AppsUseLightTheme")
            return int(val) == 0
    except Exception:
        return False


def is_windows_transparency_enabled() -> bool:
    """Read Windows EnableTransparency setting (1 = Enabled, 0 = Solid fallback)."""
    try:
        with winreg.OpenKey(
            winreg.HKEY_CURRENT_USER,
            r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize",
        ) as key:
            val, _ = winreg.QueryValueEx(key, "EnableTransparency")
            return int(val) != 0
    except Exception:
        return True


def is_windows_animations_enabled() -> bool:
    """Read Windows Settings -> Accessibility -> Visual effects -> Animation effects (SPI_GETCLIENTAREAANIMATION)."""
    try:
        enabled = ctypes.c_int(1)
        ok = ctypes.windll.user32.SystemParametersInfoW(0x1042, 0, ctypes.byref(enabled), 0)
        if ok:
            return bool(enabled.value)
    except Exception:
        pass
    return True


def is_win11_22h2_or_later() -> bool:
    """DWMWA_SYSTEMBACKDROP_TYPE (Mica) requires Windows 11 Build 22621+."""
    try:
        import sys
        ver = sys.getwindowsversion()
        return ver.major > 10 or (ver.major == 10 and ver.build >= 22621)
    except Exception:
        return False


def read_windows_accent_palette() -> dict[str, str]:
    """Read Windows 11 official 7-shade Fluent AccentPalette from Explorer\\Accent registry."""
    # Default Windows 11 Fluent Blue fallback
    base_rgb = (0, 120, 212)
    palette_hex: list[str] = []
    try:
        with winreg.OpenKey(
            winreg.HKEY_CURRENT_USER,
            r"Software\Microsoft\Windows\CurrentVersion\Explorer\Accent",
        ) as key:
            try:
                raw, _ = winreg.QueryValueEx(key, "AccentPalette")
                if isinstance(raw, (bytes, bytearray)) and len(raw) >= 28:
                    palette_hex = [
                        _rgb_to_hex(raw[i], raw[i + 1], raw[i + 2]) for i in range(0, 28, 4)
                    ]
            except OSError:
                pass
            if not palette_hex:
                try:
                    abgr, _ = winreg.QueryValueEx(key, "AccentColorMenu")
                    abgr = int(abgr)
                    base_rgb = (abgr & 0xFF, (abgr >> 8) & 0xFF, (abgr >> 16) & 0xFF)
                except OSError:
                    pass
    except Exception:
        pass

    if not palette_hex:
        try:
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\DWM") as key:
                abgr, _ = winreg.QueryValueEx(key, "AccentColor")
                abgr = int(abgr)
                base_rgb = (abgr & 0xFF, (abgr >> 8) & 0xFF, (abgr >> 16) & 0xFF)
        except Exception:
            pass

    if len(palette_hex) >= 7:
        return {
            "light3": palette_hex[0],
            "light2": palette_hex[1],
            "light1": palette_hex[2],
            "base": palette_hex[3],
            "dark1": palette_hex[4],
            "dark2": palette_hex[5],
            "dark3": palette_hex[6],
        }

    return {
        "light3": _rgb_to_hex(*_mix_rgb(base_rgb, (255, 255, 255), 0.72)),
        "light2": _rgb_to_hex(*_mix_rgb(base_rgb, (255, 255, 255), 0.45)),
        "light1": _rgb_to_hex(*_mix_rgb(base_rgb, (255, 255, 255), 0.22)),
        "base": _rgb_to_hex(*base_rgb),
        "dark1": _rgb_to_hex(*_mix_rgb(base_rgb, (0, 0, 0), 0.16)),
        "dark2": _rgb_to_hex(*_mix_rgb(base_rgb, (0, 0, 0), 0.34)),
        "dark3": _rgb_to_hex(*_mix_rgb(base_rgb, (0, 0, 0), 0.54)),
    }


def read_windows_theme_info() -> dict[str, Any]:
    """Assemble full Windows 11 Fluent theme payload (Dark/Light + Accent ramp + Mica + Animations)."""
    is_dark = is_windows_dark_mode()
    can_mica = is_win11_22h2_or_later() and is_windows_transparency_enabled()
    pal = read_windows_accent_palette()

    # Microsoft WinUI 3 Fluent Design accent token rules:
    # - Dark mode: AccentFillColorDefault = SystemAccentColorLight2, hover = slightly softer/darker toward Light1
    # - Light mode: AccentFillColorDefault = SystemAccentColorDark1, hover = SystemAccentColorDark2
    if is_dark:
        primary_hex = pal["light2"]
        hover_rgb = _mix_rgb(_hex_to_rgb(pal["light2"]), _hex_to_rgb(pal["light1"]), 0.45)
        hover_hex = _rgb_to_hex(*hover_rgb)
        text_accent_hex = pal["light3"]
    else:
        primary_hex = pal["dark1"]
        hover_hex = pal["dark2"]
        text_accent_hex = pal["dark2"]

    pr, pg, pb = _hex_to_rgb(primary_hex)
    on_primary = _contrast_text_for_rgb(pr, pg, pb)
    return {
        "theme": "dark" if is_dark else "light",
        "material": load_config().get("ui_material", "mica"),
        "transparent": can_mica,
        "animations": is_windows_animations_enabled(),
        "accent": pal["base"],
        "primary": primary_hex,
        "primary_hover": hover_hex,
        "text_accent": text_accent_hex,
        "on_primary": on_primary,
        "primary_rgb": f"{pr}, {pg}, {pb}",
        "palette": pal,
    }


class _DwmMargins(ctypes.Structure):
    _fields_ = [
        ("cxLeftWidth", ctypes.c_int),
        ("cxRightWidth", ctypes.c_int),
        ("cyTopHeight", ctypes.c_int),
        ("cyBottomHeight", ctypes.c_int),
    ]


def apply_dwm_window_backdrop(
    hwnd: int, is_dark: bool, enable_mica: bool = True, material: str = "mica"
) -> bool:
    """Apply the selected material, clearing the other policy on every switch."""
    if not hwnd:
        return False
    mica_ok = False
    try:
        # Mica and AccentPolicy must never own the same client surface.
        apply_acrylic_backdrop(hwnd, is_dark, enabled=False)
        set_client_alpha(hwnd, enabled=False)
        dwmapi = ctypes.windll.dwmapi
        dark_val = ctypes.c_int(1 if is_dark else 0)
        # Attribute 20 (Win10 2004+ / Win11), fallback to 19
        hr = dwmapi.DwmSetWindowAttribute(
            ctypes.c_void_p(hwnd), 20, ctypes.byref(dark_val), ctypes.sizeof(dark_val)
        )
        if hr != 0:
            dwmapi.DwmSetWindowAttribute(
                ctypes.c_void_p(hwnd), 19, ctypes.byref(dark_val), ctypes.sizeof(dark_val)
            )
        # Windows 11 原生连续圆角窗口边框 (DWMWA_WINDOW_CORNER_PREFERENCE = 33, DWMWCP_ROUND = 2)
        corner_pref = ctypes.c_int(2)
        dwmapi.DwmSetWindowAttribute(
            ctypes.c_void_p(hwnd), 33, ctypes.byref(corner_pref), ctypes.sizeof(corner_pref)
        )
        # Windows 11 22H2+ 系统云母背景材质 (DWMWA_SYSTEMBACKDROP_TYPE = 38):
        # 2 = DWMSBT_MAINWINDOW (Mica 云母 — Win11「设置」同款), 1 = DWMSBT_NONE (实体背景)
        if is_win11_22h2_or_later():
            if enable_mica:
                margins = _DwmMargins(-1, -1, -1, -1)
                dwmapi.DwmExtendFrameIntoClientArea(ctypes.c_void_p(hwnd), ctypes.byref(margins))
                backdrop = ctypes.c_int(1 if material == "acrylic" else 2)
                hr_bd = dwmapi.DwmSetWindowAttribute(
                    ctypes.c_void_p(hwnd), 38, ctypes.byref(backdrop), ctypes.sizeof(backdrop)
                )
                if material == "acrylic":
                    set_client_alpha(hwnd, enabled=True)
                    mica_ok = apply_acrylic_backdrop(hwnd, is_dark)
                    if not mica_ok:
                        set_client_alpha(hwnd, enabled=False)
                else:
                    mica_ok = hr_bd == 0
            else:
                margins = _DwmMargins(0, 0, 0, 0)
                dwmapi.DwmExtendFrameIntoClientArea(ctypes.c_void_p(hwnd), ctypes.byref(margins))
                backdrop = ctypes.c_int(1)
                dwmapi.DwmSetWindowAttribute(
                    ctypes.c_void_p(hwnd), 38, ctypes.byref(backdrop), ctypes.sizeof(backdrop)
                )
    except Exception:
        pass
    return mica_ok


def _make_child_opaque_layered(hwnd: int) -> bool:
    """Give a Win32 child control (e.g. TextBox) WS_EX_LAYERED + alpha=255 so DWM extended glass never corrupts its GDI alpha."""
    if not hwnd:
        return False
    try:
        user32 = ctypes.windll.user32
        gwl_exstyle = -20
        ws_ex_layered = 0x00080000
        lwa_alpha = 0x00000002
        if ctypes.sizeof(ctypes.c_void_p) == 8:
            get_wl = user32.GetWindowLongPtrW
            set_wl = user32.SetWindowLongPtrW
            get_wl.restype = ctypes.c_ssize_t
            get_wl.argtypes = [ctypes.c_void_p, ctypes.c_int]
            set_wl.restype = ctypes.c_ssize_t
            set_wl.argtypes = [ctypes.c_void_p, ctypes.c_int, ctypes.c_ssize_t]
        else:
            get_wl = user32.GetWindowLongW
            set_wl = user32.SetWindowLongW
            get_wl.restype = ctypes.c_long
            get_wl.argtypes = [ctypes.c_void_p, ctypes.c_int]
            set_wl.restype = ctypes.c_long
            set_wl.argtypes = [ctypes.c_void_p, ctypes.c_int, ctypes.c_long]
        ex = get_wl(ctypes.c_void_p(hwnd), gwl_exstyle)
        if not (ex & ws_ex_layered):
            set_wl(ctypes.c_void_p(hwnd), gwl_exstyle, ex | ws_ex_layered)
        user32.SetLayeredWindowAttributes.argtypes = [
            ctypes.c_void_p,
            ctypes.c_uint,
            ctypes.c_ubyte,
            ctypes.c_uint,
        ]
        return bool(user32.SetLayeredWindowAttributes(ctypes.c_void_p(hwnd), 0, 255, lwa_alpha))
    except Exception:
        return False


def _add_webview2_dll_path() -> Path:
    """Locate Microsoft.Web.WebView2 DLLs bundled inside pywebview's site-packages."""
    import webview  # type: ignore

    lib_dir = Path(webview.__file__).resolve().parent / "lib"
    if not (lib_dir / "Microsoft.Web.WebView2.Core.dll").exists():
        raise FileNotFoundError(f"未找到 WebView2 桥接组件: {lib_dir}")

    for arch_folder in ("win-x64", "win-arm64", "win-x86"):
        native_dir = lib_dir / "runtimes" / arch_folder / "native"
        if native_dir.exists():
            os.environ["PATH"] = str(native_dir) + os.pathsep + os.environ.get("PATH", "")
            if hasattr(os, "add_dll_directory"):
                try:
                    os.add_dll_directory(str(native_dir))
                except OSError:
                    pass
    return lib_dir


class WebView2Bridge(BrowserBridge):
    """Implements BrowserBridge against the left-pane Windows Edge WebView2 control."""

    platform_name = "windows_webview2"

    def __init__(self) -> None:
        self._form: Any = None
        self._chaoxing_wv: Any = None
        self._ready = threading.Event()
        self._frames_lock = threading.Lock()
        self._frames: dict[str, Any] = {}
        self._current_url: str = CHAOXING_HOME_URL
        self._action_type: Any = None
        self._task_str_action_type: Any = None
        self._sync_scheduler: Any = None
        self._auth_opener: Any = None
        self._auth_closer: Any = None
        self._map_picker_opener: Any = None
        self._onboarding_toggler: Any = None
        self._file_saver: Any = None
        self._theme_refresher: Any = None
        self._viewport_applier: Any = None
        self._sidebar_toggler: Any = None
        self._muted: bool = bool(load_config().get("browser_muted", True))
        cfg = normalize_viewport_config(load_config())
        self._viewport_state: dict[str, Any] = compute_browser_zoom(
            0.0,
            mode=cfg["browser_zoom_mode"],
            manual_percent=cfg["browser_zoom_percent"],
            preset=cfg["browser_viewport_preset"],
            sidebar_collapsed=False,
            supported=True,
        )

    def attach_shell_handlers(
        self,
        form: Any,
        action_type: Any,
        auth_opener: Any,
        auth_closer: Any,
        map_picker_opener: Any,
        onboarding_toggler: Any,
        file_saver: Any = None,
        viewport_applier: Any = None,
        sidebar_toggler: Any = None,
    ) -> None:
        """Bind form-level shell callbacks immediately on Shown (works even while Panel1 is collapsed during onboarding)."""
        self._form = form
        self._action_type = action_type
        self._auth_opener = auth_opener
        self._auth_closer = auth_closer
        self._map_picker_opener = map_picker_opener
        self._onboarding_toggler = onboarding_toggler
        self._file_saver = file_saver
        self._viewport_applier = viewport_applier
        self._sidebar_toggler = sidebar_toggler

    def attach(
        self,
        form: Any,
        chaoxing_wv: Any,
        action_type: Any,
        task_str_action_type: Any,
        sync_scheduler: Any,
        auth_opener: Any,
        auth_closer: Any,
        map_picker_opener: Any = None,
        onboarding_toggler: Any = None,
    ) -> None:
        self._form = form
        self._chaoxing_wv = chaoxing_wv
        self._action_type = action_type
        self._task_str_action_type = task_str_action_type
        self._sync_scheduler = sync_scheduler
        self._auth_opener = auth_opener
        self._auth_closer = auth_closer
        self._map_picker_opener = map_picker_opener
        if onboarding_toggler is not None:
            self._onboarding_toggler = onboarding_toggler
        self._ready.set()

    def register_frame(self, frame: Any) -> None:
        try:
            fid = str(getattr(frame, "FrameId", id(frame)))
        except Exception:
            fid = str(id(frame))
        with self._frames_lock:
            if fid in self._frames:
                return
            self._frames[fid] = frame

        def on_destroyed(_sender: Any, _args: Any) -> None:
            with self._frames_lock:
                self._frames.pop(fid, None)

        def on_child_frame_created(_sender: Any, args: Any) -> None:
            try:
                self.register_frame(args.Frame)
            except Exception:
                pass

        try:
            frame.Destroyed += on_destroyed
        except Exception:
            pass
        try:
            # 递归监听子 Frame 创建（学习通章节测试为 3 层嵌套 iframe）
            frame.FrameCreated += on_child_frame_created
        except Exception:
            pass

    def set_current_url(self, url: str) -> None:
        if url:
            self._current_url = url

    def get_system_theme(self) -> str:
        return "dark" if is_windows_dark_mode() else "light"

    def is_available(self) -> bool:
        return self._ready.is_set() and self._chaoxing_wv is not None

    def _run_on_ui(self, fn: Any) -> None:
        if self._form is None or self._form.IsDisposed:
            return
        if self._form.InvokeRequired:
            self._form.BeginInvoke(self._action_type(fn))
        else:
            fn()

    def _run_string_task_on_ui(self, task_factory: Any, timeout: float = 15.0) -> Any:
        if not self._ready.wait(timeout=10.0):
            raise RuntimeError("Edge WebView2 尚未初始化完成")
        if self._form is None or self._form.IsDisposed:
            raise RuntimeError("主窗口已关闭")

        done = threading.Event()
        result_box: dict[str, Any] = {"value": None, "error": None}

        def start_task() -> None:
            try:
                task = task_factory()

                def on_continued(completed_task: Any) -> None:
                    try:
                        if completed_task.IsFaulted and completed_task.Exception is not None:
                            result_box["error"] = RuntimeError(str(completed_task.Exception))
                        elif completed_task.IsCanceled:
                            result_box["error"] = RuntimeError("WebView2 任务被取消")
                        else:
                            result_box["value"] = completed_task.Result
                    except Exception as ex:
                        result_box["error"] = ex
                    finally:
                        done.set()

                task.ContinueWith(self._task_str_action_type(on_continued), self._sync_scheduler)
            except Exception as ex:
                result_box["error"] = ex
                done.set()

        self._run_on_ui(start_task)
        if not done.wait(timeout=timeout):
            raise TimeoutError(f"WebView2 操作超时 ({timeout}s)")
        if result_box["error"] is not None:
            raise RuntimeError(str(result_box["error"]))
        return result_box["value"]

    def navigate(self, url: str) -> None:
        def _go() -> None:
            if self._chaoxing_wv and self._chaoxing_wv.CoreWebView2:
                self._chaoxing_wv.CoreWebView2.Navigate(url)

        self._run_on_ui(_go)

    def go_back(self) -> None:
        def _act() -> None:
            if self._chaoxing_wv and self._chaoxing_wv.CoreWebView2 and self._chaoxing_wv.CoreWebView2.CanGoBack:
                self._chaoxing_wv.CoreWebView2.GoBack()

        self._run_on_ui(_act)

    def go_forward(self) -> None:
        def _act() -> None:
            if self._chaoxing_wv and self._chaoxing_wv.CoreWebView2 and self._chaoxing_wv.CoreWebView2.CanGoForward:
                self._chaoxing_wv.CoreWebView2.GoForward()

        self._run_on_ui(_act)

    def reload(self) -> None:
        def _act() -> None:
            if self._chaoxing_wv and self._chaoxing_wv.CoreWebView2:
                self._chaoxing_wv.CoreWebView2.Reload()

        self._run_on_ui(_act)

    def get_url(self) -> str:
        return self._current_url

    def list_frames(self) -> list[FrameInfo]:
        frames: list[FrameInfo] = [
            FrameInfo(frame_id="main", name="mainFrame", url=self._current_url, is_main=True)
        ]
        with self._frames_lock:
            snapshot = list(self._frames.items())

        if snapshot and self._form is not None and not self._form.IsDisposed:
            done = threading.Event()
            box: list[FrameInfo] = []

            def _ui_collect() -> None:
                try:
                    for fid, fobj in snapshot:
                        try:
                            if hasattr(fobj, "IsDestroyed") and fobj.IsDestroyed():
                                continue
                            fname = str(getattr(fobj, "Name", "") or f"frame#{fid}")
                            box.append(FrameInfo(frame_id=fid, name=fname, url="", is_main=False))
                        except Exception:
                            continue
                finally:
                    done.set()

            self._run_on_ui(_ui_collect)
            done.wait(timeout=3.0)
            frames.extend(box)
        return frames

    def eval_js(self, script: str, frame_id: str | None = None, timeout: float = 15.0) -> Any:
        if not frame_id or frame_id == "main":
            return self._run_string_task_on_ui(
                lambda: self._chaoxing_wv.CoreWebView2.ExecuteScriptAsync(script),
                timeout=timeout,
            )

        with self._frames_lock:
            target_frame = self._frames.get(frame_id)
        if target_frame is None:
            raise RuntimeError(f"子 Frame 不存在或已销毁: {frame_id}")

        return self._run_string_task_on_ui(
            lambda: target_frame.ExecuteScriptAsync(script),
            timeout=timeout,
        )

    def capture_rect_png(
        self,
        x: float,
        y: float,
        width: float,
        height: float,
        vw: float = 0.0,
        vh: float = 0.0,
    ) -> bytes | None:
        """WYSIWYG visible-viewport capture + DPR-safe Bitmap crop + blank-image fallback."""
        if width < 10 or height < 10:
            return None
        # 截取当前屏幕真实可见像素（避免 CDP clip 在滚动页面下截偏/全白）
        raw = self._run_string_task_on_ui(
            lambda: self._chaoxing_wv.CoreWebView2.CallDevToolsProtocolMethodAsync(
                "Page.captureScreenshot", json.dumps({"format": "png"})
            ),
            timeout=15.0,
        )
        if not raw:
            return None
        obj = json.loads(raw)
        b64 = obj.get("data")
        if not b64:
            return None
        full_png = base64.b64decode(b64)

        try:
            from System.Drawing import Bitmap, Rectangle  # type: ignore
            from System.Drawing.Imaging import ImageFormat  # type: ignore
            from System.IO import MemoryStream  # type: ignore

            ms_in = MemoryStream(full_png)
            full_bmp = Bitmap(ms_in)
            img_w, img_h = int(full_bmp.Width), int(full_bmp.Height)

            # 自动根据真实截图宽度与视口 CSS 宽度换算精确缩放比例（适配 100%~200% DPI）
            scale_x = (img_w / vw) if vw and vw > 50 else 1.0
            scale_y = (img_h / vh) if vh and vh > 50 else scale_x

            cx = max(0, min(img_w - 20, int(x * scale_x)))
            cy = max(0, min(img_h - 20, int(y * scale_y)))
            cw = max(20, min(img_w - cx, int(width * scale_x)))
            ch = max(20, min(img_h - cy, int(height * scale_y)))

            cropped = full_bmp.Clone(Rectangle(cx, cy, cw, ch), full_bmp.PixelFormat)

            # 轻量检测裁剪图是否为纯白/纯色（采样网格像素），若几乎空白则自动回退整屏视口图
            def _looks_blank(bmp: Any) -> bool:
                bw, bh = int(bmp.Width), int(bmp.Height)
                step_x = max(1, bw // 24)
                step_y = max(1, bh // 18)
                first = bmp.GetPixel(0, 0)
                diff = 0
                for px in range(0, bw, step_x):
                    for py in range(0, bh, step_y):
                        p = bmp.GetPixel(px, py)
                        if abs(int(p.R) - int(first.R)) + abs(int(p.G) - int(first.G)) + abs(int(p.B) - int(first.B)) > 25:
                            diff += 1
                            if diff >= 8:
                                return False
                return True

            if _looks_blank(cropped):
                cropped.Dispose()
                full_bmp.Dispose()
                ms_in.Dispose()
                return full_png

            ms_out = MemoryStream()
            cropped.Save(ms_out, ImageFormat.Png)
            out_bytes = bytes(ms_out.ToArray())
            ms_out.Dispose()
            cropped.Dispose()
            full_bmp.Dispose()
            ms_in.Dispose()
            return out_bytes
        except Exception:
            return full_png

    def open_external_url(self, url: str) -> None:
        if url:
            webbrowser.open(url)

    def open_auth_url(self, url: str) -> None:
        if not url:
            return
        if self._auth_opener:
            self._run_on_ui(lambda: self._auth_opener(url))
        else:
            self.open_external_url(url)

    def close_auth_window(self) -> None:
        if self._auth_closer:
            self._run_on_ui(self._auth_closer)

    def request_app_exit(self) -> bool:
        if not self._form:
            return False
        def _close() -> None:
            try:
                if self._form and not self._form.IsDisposed:
                    self._form.Close()
            except Exception:
                pass
        self._run_on_ui(_close)
        return True

    def get_system_theme_info(self) -> dict[str, Any]:
        return read_windows_theme_info()

    def refresh_appearance(self) -> None:
        if self._theme_refresher:
            self._run_on_ui(self._theme_refresher)

    def get_chaoxing_cookies(self, timeout: float = 10.0) -> list[dict[str, Any]]:
        """Extract all live Chaoxing/Cldisk cookies (domain-aware, including HttpOnly) via CDP."""
        if not self.is_available():
            return []
        done = threading.Event()
        holder: dict[str, Any] = {"cookies": []}

        def _start() -> None:
            try:
                core = self._chaoxing_wv.CoreWebView2
                task = core.CallDevToolsProtocolMethodAsync("Network.getAllCookies", "{}")

                def _on_done(t: Any) -> None:
                    try:
                        raw = str(t.Result or "{}")
                        payload = json.loads(raw)
                        entries: list[dict[str, Any]] = []
                        for c in payload.get("cookies") or []:
                            domain = str(c.get("domain") or "").lower()
                            if "chaoxing.com" in domain or "cldisk.com" in domain:
                                name = str(c.get("name") or "")
                                val = str(c.get("value") or "")
                                if name:
                                    entries.append(
                                        {
                                            "name": name,
                                            "value": val,
                                            "domain": domain,
                                            "path": str(c.get("path") or "/"),
                                            "secure": bool(c.get("secure")),
                                            "expires": c.get("expires"),
                                        }
                                    )
                        holder["cookies"] = entries
                    except Exception:
                        pass
                    finally:
                        done.set()

                task.ContinueWith(self._task_str_action_type(_on_done), self._sync_scheduler)
            except Exception:
                done.set()

        self._run_on_ui(_start)
        done.wait(timeout=timeout)
        return holder["cookies"]

    def open_map_picker(self) -> None:
        if self._map_picker_opener:
            self._run_on_ui(self._map_picker_opener)
        else:
            self.open_external_url("https://api.map.baidu.com/lbsapi/getpoint/index.html")

    def set_onboarding_fullscreen(self, active: bool) -> None:
        if self._onboarding_toggler:
            self._run_on_ui(lambda: self._onboarding_toggler(bool(active)))

    def get_muted(self) -> bool:
        return bool(self._muted)

    def set_muted(self, muted: bool) -> bool:
        want = bool(muted)
        self._muted = want
        done = threading.Event()

        def _apply() -> None:
            try:
                if self._chaoxing_wv is not None and self._chaoxing_wv.CoreWebView2 is not None:
                    # 直接在 Chromium 音频输出层静音（CoreWebView2.IsMuted），网页端 video.muted 仍为 false，无法被浏览器页面检测到
                    self._chaoxing_wv.CoreWebView2.IsMuted = want
            except Exception as ex:
                log.warning(f"设置 WebView2 软件层静音失败: {ex}")
            finally:
                done.set()

        if self._form is not None and not self._form.IsDisposed and self._action_type is not None:
            self._run_on_ui(_apply)
            done.wait(timeout=3.0)
        return self._muted

    def get_viewport_state(self) -> dict[str, Any]:
        return dict(self._viewport_state)

    def apply_viewport_settings(self, cfg: dict[str, Any] | None = None) -> dict[str, Any]:
        if (
            self._viewport_applier is None
            or self._form is None
            or self._form.IsDisposed
            or self._action_type is None
        ):
            norm = normalize_viewport_config(cfg if cfg is not None else load_config())
            self._viewport_state = compute_browser_zoom(
                float(self._viewport_state.get("left_logical_width") or 0.0),
                mode=norm["browser_zoom_mode"],
                manual_percent=norm["browser_zoom_percent"],
                preset=norm["browser_viewport_preset"],
                sidebar_collapsed=bool(self._viewport_state.get("sidebar_collapsed", False)),
                supported=True,
            )
            return dict(self._viewport_state)
        done = threading.Event()
        holder: dict[str, Any] = {"state": dict(self._viewport_state)}

        def _invoke() -> None:
            try:
                res = self._viewport_applier(cfg)
                if isinstance(res, dict):
                    holder["state"] = dict(res)
            except Exception as ex:
                log.warning(f"应用 Windows 网页缩放设置失败: {ex}")
            finally:
                done.set()

        self._run_on_ui(_invoke)
        done.wait(timeout=3.0)
        return holder["state"]

    def set_sidebar_collapsed(self, collapsed: bool) -> dict[str, Any]:
        if (
            self._sidebar_toggler is None
            or self._form is None
            or self._form.IsDisposed
            or self._action_type is None
        ):
            return dict(self._viewport_state)
        done = threading.Event()
        holder: dict[str, Any] = {"state": dict(self._viewport_state)}

        def _invoke() -> None:
            try:
                res = self._sidebar_toggler(bool(collapsed))
                if isinstance(res, dict):
                    holder["state"] = dict(res)
            except Exception as ex:
                log.warning(f"切换 Windows 右侧助手栏失败: {ex}")
            finally:
                done.set()

        self._run_on_ui(_invoke)
        done.wait(timeout=3.0)
        return holder["state"]

    def save_text_file(
        self,
        default_name: str,
        content: str,
        title: str = "导出调试日志",
    ) -> dict[str, Any] | None:
        if (
            self._file_saver is None
            or self._form is None
            or self._form.IsDisposed
            or self._action_type is None
        ):
            return None
        done = threading.Event()
        holder: dict[str, Any] = {"result": None, "error": None}

        def _invoke() -> None:
            try:
                holder["result"] = self._file_saver(default_name, content, title)
            except Exception as ex:
                holder["error"] = ex
            finally:
                done.set()

        self._run_on_ui(_invoke)
        if not done.wait(timeout=300.0):
            raise TimeoutError("等待保存文件对话框超时")
        if holder["error"] is not None:
            raise RuntimeError(str(holder["error"]))
        return holder["result"]


def _get_window_dpi_scale(hwnd: int = 0) -> float:
    """Return the active monitor DPI scale factor (e.g. 1.0, 1.25, 1.5, 1.75, 2.0)."""
    dpi = 96
    try:
        user32 = ctypes.windll.user32
        if hwnd:
            fn = getattr(user32, "GetDpiForWindow", None)
            if fn is not None:
                fn.argtypes = [ctypes.c_void_p]
                fn.restype = ctypes.c_uint
                val = int(fn(ctypes.c_void_p(hwnd)))
                if 72 <= val <= 480:
                    dpi = val
        if dpi == 96:
            fn_sys = getattr(user32, "GetDpiForSystem", None)
            if fn_sys is not None:
                fn_sys.restype = ctypes.c_uint
                val = int(fn_sys())
                if 72 <= val <= 480:
                    dpi = val
    except Exception:
        pass
    return max(1.0, min(3.5, float(dpi) / 96.0))


def launch_desktop_shell(
    bridge: WebView2Bridge,
    controller: PipelineController,
    ui_url: str,
    on_close: Any = None,
) -> None:
    """Create and run the Windows Forms dual-WebView2 window on a proper STA thread."""
    dpi_set = False
    try:
        # Prefer Per-Monitor Aware V2 (-4) so switching between external monitor & laptop screen updates DPI cleanly
        fn_ctx = getattr(ctypes.windll.user32, "SetProcessDpiAwarenessContext", None)
        if fn_ctx is not None:
            fn_ctx.argtypes = [ctypes.c_void_p]
            fn_ctx.restype = ctypes.c_int
            dpi_set = bool(fn_ctx(ctypes.c_void_p(-4)))
    except Exception:
        dpi_set = False
    if not dpi_set:
        try:
            ctypes.windll.shcore.SetProcessDpiAwareness(2)
            dpi_set = True
        except Exception:
            pass
    if not dpi_set:
        try:
            ctypes.windll.shcore.SetProcessDpiAwareness(1)
            dpi_set = True
        except Exception:
            try:
                ctypes.windll.user32.SetProcessDPIAware()
            except Exception:
                pass

    lib_dir = _add_webview2_dll_path()
    os.environ.setdefault("COMPLUS_LoadFromRemoteSources", "1")

    import clr  # type: ignore

    clr.AddReference("System")
    clr.AddReference("System.Drawing")
    clr.AddReference("System.Windows.Forms")
    clr.AddReference("System.Threading")
    clr.AddReference(str(lib_dir / "Microsoft.Web.WebView2.Core.dll"))
    clr.AddReference(str(lib_dir / "Microsoft.Web.WebView2.WinForms.dll"))

    from Microsoft.Win32 import SystemEvents  # type: ignore
    from System import Action, Array, Boolean, Environment, Object, Single, String  # type: ignore
    from System.Drawing import (  # type: ignore
        Color,
        Font,
        FontStyle,
        GraphicsUnit,
        Icon,
        Pen,
        Point,
        PointF,
        RectangleF,
        Size,
        SolidBrush,
        StringAlignment,
        StringFormat,
        StringFormatFlags,
    )
    from System.Drawing.Drawing2D import (  # type: ignore
        CompositingMode,
        GraphicsPath,
        LineCap,
        LineJoin,
        PixelOffsetMode,
        SmoothingMode,
    )
    from System.Drawing.Text import TextRenderingHint  # type: ignore
    from System.Reflection import BindingFlags  # type: ignore
    from System.Threading import ApartmentState, Thread as NetThread, ThreadStart  # type: ignore
    from System.Threading.Tasks import Task, TaskScheduler  # type: ignore
    from System.Windows.Forms import (  # type: ignore
        AnchorStyles,
        Application,
        BorderStyle,
        Button,
        ControlStyles,
        Cursors,
        DialogResult,
        DockStyle,
        FlatStyle,
        Form,
        FormWindowState,
        KeyEventArgs,
        Keys,
        Label,
        MessageBox,
        MessageBoxButtons,
        MessageBoxIcon,
        MouseButtons,
        Orientation,
        Panel,
        SaveFileDialog,
        Screen,
        SplitContainer,
        TextBox,
        TextFormatFlags,
        TextRenderer,
        Timer as WinFormsTimer,
    )
    from Microsoft.Web.WebView2.Core import (  # type: ignore
        CoreWebView2PermissionState,
        CoreWebView2PreferredColorScheme,
    )
    from Microsoft.Web.WebView2.WinForms import (  # type: ignore
        CoreWebView2CreationProperties,
        WebView2,
    )

    err_holder: list[BaseException] = []

    def make_creation_props() -> Any:
        props = CoreWebView2CreationProperties()
        props.UserDataFolder = str(PROFILE_DIR)
        props.Language = "zh-CN"
        props.AdditionalBrowserArguments = (
            "--lang=zh-CN "
            "--autoplay-policy=no-user-gesture-required "
            "--disable-background-timer-throttling "
            "--disable-renderer-backgrounding "
            "--disable-backgrounding-occluded-windows "
            "--disable-features=ElasticOverscroll,CalculateNativeWinOcclusion,IntensiveWakeUpThrottling"
        )
        return props

    def run_sta() -> None:
        try:
            Application.EnableVisualStyles()
            Application.SetCompatibleTextRenderingDefault(False)

            icon_path = NEO_ROOT / "launcher" / "app.ico"
            app_icon = None
            if icon_path.exists():
                try:
                    app_icon = Icon(str(icon_path))
                except Exception:
                    app_icon = None

            form = Form()
            form.Text = "XXT助手"
            form.Size = Size(1440, 900)
            form.MinimumSize = Size(960, 620)
            form.WindowState = FormWindowState.Maximized
            form.KeyPreview = True
            if app_icon is not None:
                form.Icon = app_icon

            splitter = SplitContainer()
            splitter.Dock = DockStyle.Fill
            splitter.Orientation = Orientation.Vertical
            splitter.SplitterWidth = 6
            # 禁用 WinForms 旧式黑白虚线拖影，改为实时跟随鼠标平滑调整左右面板宽度
            splitter.IsSplitterFixed = True
            splitter_drag = {"active": False, "hover": False, "offset": 0}

            def enable_double_buffer(ctrl: Any, enabled: bool = True) -> None:
                try:
                    prop = ctrl.GetType().GetProperty(
                        "DoubleBuffered",
                        BindingFlags.Instance | BindingFlags.NonPublic,
                    )
                    if prop is not None:
                        prop.SetValue(ctrl, enabled, None)
                except Exception:
                    pass

            def configure_chrome_paint(ctrl: Any) -> None:
                # These controls paint their entire surface, including alpha, in
                # Paint. Suppress the separate GDI background erase: it can be
                # presented as a black rectangle before the glass paint arrives.
                styles = ControlStyles.Opaque | ControlStyles.AllPaintingInWmPaint | ControlStyles.ResizeRedraw
                setter = ctrl.GetType().GetMethod(
                    "SetStyle", BindingFlags.Instance | BindingFlags.NonPublic
                )
                setter.Invoke(ctrl, Array[Object]([styles, Boolean(True)]))

            def preserve_child_surfaces(ctrl: Any) -> None:
                # A native parent must not erase the HWND surfaces hosted below
                # it. Let WebView2 retain and composite its own valid content.
                def on_created(_s: Any = None, _e: Any = None) -> None:
                    user32 = ctypes.windll.user32
                    user32.GetWindowLongW.argtypes = [ctypes.c_void_p, ctypes.c_int]
                    user32.GetWindowLongW.restype = ctypes.c_long
                    user32.SetWindowLongW.argtypes = [ctypes.c_void_p, ctypes.c_int, ctypes.c_long]
                    hwnd = ctypes.c_void_p(ctrl.Handle.ToInt64())
                    style = user32.GetWindowLongW(hwnd, -16)
                    user32.SetWindowLongW(hwnd, -16, style | 0x02000000)  # WS_CLIPCHILDREN

                ctrl.HandleCreated += on_created
                if ctrl.IsHandleCreated:
                    on_created()

            for native_host in (form, splitter, splitter.Panel1, splitter.Panel2):
                preserve_child_surfaces(native_host)
            configure_chrome_paint(splitter)

            # --- Left pane: themed browser toolbar + Chaoxing WebView2 ---
            nav_panel = Panel()
            nav_panel.Dock = DockStyle.Top
            nav_panel.Height = 44
            configure_chrome_paint(nav_panel)
            enable_double_buffer(nav_panel)

            def current_dpi_scale() -> float:
                hwnd = form.Handle.ToInt64() if form.IsHandleCreated else 0
                return _get_window_dpi_scale(hwnd)

            def px(logical_px: float, scale: float | None = None) -> int:
                sc = current_dpi_scale() if scale is None else scale
                return max(1, int(round(float(logical_px) * sc)))

            def make_chrome_font(logical_px: float, scale: float) -> Any:
                return Font(
                    "Microsoft YaHei UI",
                    Single(round(float(logical_px) * max(1.0, float(scale)), 1)),
                    FontStyle.Regular,
                    GraphicsUnit.Pixel,
                )

            def paint_chrome(g: Any) -> None:
                g.CompositingMode = CompositingMode.SourceCopy
                g.Clear(Color.Transparent if nav_palette["mica"] else nav_palette["bg_bar"])
                g.CompositingMode = CompositingMode.SourceOver

            init_sc = current_dpi_scale()
            chrome_fonts: dict[str, Any] = {
                "dpi": init_sc,
                "btn": make_chrome_font(12.0, init_sc),
                "url": make_chrome_font(12.5, init_sc),
                "lock": make_chrome_font(12.0, init_sc),
            }
            btn_font = chrome_fonts["btn"]

            def build_squircle_path(
                x: float, y: float, w: float, h: float, radius: float, n: float = 3.0, steps: int = 10
            ) -> Any:
                """Build an anti-aliased G2-continuous squircle corner path (Apple continuous curve n≈3.0)."""
                r = max(1.0, min(radius, w * 0.48, h * 0.48))
                exp = 2.0 / n
                pts: list[Any] = []
                # 4 corners clockwise: top-right, bottom-right, bottom-left, top-left
                corners = (
                    (x + w - r, y + r, -math.pi / 2.0, 0.0),
                    (x + w - r, y + h - r, 0.0, math.pi / 2.0),
                    (x + r, y + h - r, math.pi / 2.0, math.pi),
                    (x + r, y + r, math.pi, 1.5 * math.pi),
                )
                for cx, cy, a0, a1 in corners:
                    for i in range(steps + 1):
                        ang = a0 + (a1 - a0) * (i / steps)
                        c = math.cos(ang)
                        s = math.sin(ang)
                        px = cx + math.copysign(abs(c) ** exp, c) * r
                        py = cy + math.copysign(abs(s) ** exp, s) * r
                        pts.append(PointF(Single(px), Single(py)))
                path = GraphicsPath()
                path.AddPolygon(Array[PointF](pts))
                path.CloseFigure()
                return path

            nav_palette: dict[str, Any] = {
                "mica": False,
                "drag": False,
                "bg_bar": Color.FromArgb(255, 243, 243, 243),
                "bg_btn": Color.FromArgb(255, 255, 255, 255),
                "bg_btn_hover": Color.FromArgb(255, 232, 232, 232),
                "bg_btn_down": Color.FromArgb(255, 214, 214, 214),
                "bg_input": Color.FromArgb(255, 255, 255, 255),
                "border": Color.FromArgb(255, 214, 214, 214),
                "accent": Color.FromArgb(255, 0, 103, 192),
                "fg": Color.FromArgb(255, 26, 26, 26),
            }

            def on_nav_panel_paint(_s: Any, pe: Any) -> None:
                g = pe.Graphics
                paint_chrome(g)

            nav_panel.Paint += on_nav_panel_paint

            def make_nav_btn(
                text: str,
                x: int,
                w: int = 68,
                *,
                pill: bool = False,
                sidebar_icon: bool = False,
            ) -> Any:
                b = Button()
                b.Text = text
                b.Font = chrome_fonts["btn"]
                b.Location = Point(x, 8)
                b.Size = Size(w, 28)
                b.FlatStyle = FlatStyle.Flat
                b.FlatAppearance.BorderSize = 0
                b.TabStop = False
                configure_chrome_paint(b)
                enable_double_buffer(b)
                btn_state = {"hover": False, "down": False}

                def on_enter(_s: Any, _e: Any) -> None:
                    btn_state["hover"] = True
                    b.Invalidate()

                def on_leave(_s: Any, _e: Any) -> None:
                    btn_state["hover"] = False
                    btn_state["down"] = False
                    b.Invalidate()

                def on_down(_s: Any, _e: Any) -> None:
                    btn_state["down"] = True
                    b.Invalidate()

                def on_up(_s: Any, _e: Any) -> None:
                    btn_state["down"] = False
                    b.Invalidate()

                def on_paint(_s: Any, pe: Any) -> None:
                    g = pe.Graphics
                    sc = current_dpi_scale()
                    paint_chrome(g)
                    g.SmoothingMode = SmoothingMode.AntiAlias
                    g.PixelOffsetMode = PixelOffsetMode.HighQuality
                    fill_col = (
                        nav_palette["bg_btn_down"]
                        if btn_state["down"]
                        else (nav_palette["bg_btn_hover"] if btn_state["hover"] else nav_palette["bg_btn"])
                    )
                    pen_w = max(1.0, round(sc, 1))
                    inset = pen_w * 0.5
                    bw = max(4.0, float(b.Width) - pen_w - 0.5)
                    bh = max(4.0, float(b.Height) - pen_w - 0.5)
                    radius = (bh * 0.5) if pill else (11.5 * sc)
                    path = build_squircle_path(
                        inset,
                        inset,
                        bw,
                        bh,
                        radius,
                        n=(2.0 if pill else 3.0),
                        steps=(12 if pill else 10),
                    )
                    border_col = nav_palette["border"]
                    if pill and btn_state["hover"]:
                        ac = nav_palette["accent"]
                        border_col = Color.FromArgb(140, ac.R, ac.G, ac.B)
                    brush = SolidBrush(fill_col)
                    pen = Pen(border_col, Single(pen_w))
                    txt_brush = SolidBrush(nav_palette["fg"])
                    sf = StringFormat(StringFormat.GenericTypographic)
                    sf.FormatFlags = sf.FormatFlags | StringFormatFlags.NoWrap | StringFormatFlags.MeasureTrailingSpaces
                    sf.Alignment = StringAlignment.Near
                    sf.LineAlignment = StringAlignment.Center
                    icon_pen = None
                    icon_path = None
                    try:
                        g.FillPath(brush, path)
                        g.DrawPath(pen, path)

                        # Use native ClearType subpixel rendering with PixelOffsetMode.Default
                        # on opaque button fill so CJK text is razor-sharp at every DPI.
                        g.PixelOffsetMode = PixelOffsetMode.Default
                        g.TextRenderingHint = TextRenderingHint.ClearTypeGridFit
                        g.TextContrast = 4
                        text_sz = g.MeasureString(b.Text, b.Font, PointF(Single(0.0), Single(0.0)), sf)
                        tw = float(text_sz.Width)
                        if sidebar_icon:
                            icon_sz = 13.0 * sc
                            gap_px = 5.0 * sc
                            total_w = icon_sz + gap_px + tw
                            start_x = (float(b.Width) - total_w) * 0.5
                            iy = (float(b.Height) - icon_sz) * 0.5
                            unit = icon_sz / 16.0
                            g.PixelOffsetMode = PixelOffsetMode.HighQuality
                            icon_pen = Pen(nav_palette["fg"], Single(max(1.15, 1.35 * sc)))
                            icon_pen.StartCap = LineCap.Round
                            icon_pen.EndCap = LineCap.Round
                            icon_pen.LineJoin = LineJoin.Round
                            icon_path = build_squircle_path(
                                start_x + 1.5 * unit,
                                iy + 2.5 * unit,
                                13.0 * unit,
                                11.0 * unit,
                                2.0 * unit,
                                n=2.0,
                                steps=6,
                            )
                            g.DrawPath(icon_pen, icon_path)
                            div_x = Single(start_x + 10.2 * unit)
                            g.DrawLine(
                                icon_pen,
                                div_x,
                                Single(iy + 2.5 * unit),
                                div_x,
                                Single(iy + 13.5 * unit),
                            )
                            g.PixelOffsetMode = PixelOffsetMode.Default
                            tx = start_x + icon_sz + gap_px
                        else:
                            tx = (float(b.Width) - tw) * 0.5
                        g.DrawString(
                            b.Text,
                            b.Font,
                            txt_brush,
                            RectangleF(
                                Single(tx),
                                Single(0.0),
                                Single(tw + 6.0 * sc),
                                Single(float(b.Height)),
                            ),
                            sf,
                        )
                    finally:
                        if icon_path is not None:
                            icon_path.Dispose()
                        if icon_pen is not None:
                            icon_pen.Dispose()
                        sf.Dispose()
                        txt_brush.Dispose()
                        brush.Dispose()
                        pen.Dispose()
                        path.Dispose()

                b.MouseEnter += on_enter
                b.MouseLeave += on_leave
                b.MouseDown += on_down
                b.MouseUp += on_up
                b.Paint += on_paint
                return b

            btn_back = make_nav_btn("← 后退", 6)
            btn_reload = make_nav_btn("↻ 刷新", 78)
            btn_home = make_nav_btn("⌂ 首页", 150)
            btn_expand_sidebar = make_nav_btn("展开助手", 620, w=92, pill=True, sidebar_icon=True)
            btn_expand_sidebar.Visible = False

            url_wrap = Panel()
            url_wrap.Location = Point(224, 8)
            url_wrap.Size = Size(480, 28)
            configure_chrome_paint(url_wrap)
            enable_double_buffer(url_wrap)
            url_focus = {"focused": False}

            def on_url_wrap_paint(_s: Any, pe: Any) -> None:
                g = pe.Graphics
                sc = current_dpi_scale()
                paint_chrome(g)
                g.SmoothingMode = SmoothingMode.AntiAlias
                g.PixelOffsetMode = PixelOffsetMode.HighQuality
                pen_w_val = (1.5 if url_focus["focused"] else 1.0) * max(1.0, round(sc, 1))
                inset = pen_w_val * 0.5
                path = build_squircle_path(
                    inset,
                    inset,
                    max(4.0, float(url_wrap.Width) - pen_w_val - 0.5),
                    max(4.0, float(url_wrap.Height) - pen_w_val - 0.5),
                    11.5 * sc,
                )
                brush = SolidBrush(nav_palette["bg_input"])
                pen_col = nav_palette["accent"] if url_focus["focused"] else nav_palette["border"]
                pen = Pen(pen_col, Single(pen_w_val))
                try:
                    g.FillPath(brush, path)
                    g.DrawPath(pen, path)
                finally:
                    brush.Dispose()
                    pen.Dispose()
                    path.Dispose()

            url_wrap.Paint += on_url_wrap_paint
            url_wrap.Resize += lambda _s, _e: url_wrap.Invalidate()

            url_box = TextBox()
            url_box.Font = chrome_fonts["url"]
            url_box.BorderStyle = getattr(BorderStyle, "None")
            url_box.Location = Point(10, 5)
            url_box.Size = Size(460, 18)
            url_box.Text = CHAOXING_HOME_URL

            def sync_nav_layout(_s: Any = None, _e: Any = None, force_repaint: bool = False) -> None:
                try:
                    # Keep the editor and its rounded surround in the same pane
                    # layout, with valid pixels before exposing added width.
                    sc = current_dpi_scale()
                    pad_r = px(6, sc)
                    inner_pad = px(10, sc)
                    right_reserve = pad_r
                    if btn_expand_sidebar.Visible:
                        exp_w = px(92, sc)
                        exp_h = px(28, sc)
                        pad_exp_r = px(12, sc)
                        exp_x = max(url_wrap.Left + px(90, sc), nav_panel.ClientSize.Width - exp_w - pad_exp_r)
                        exp_y = max(2, (nav_panel.Height - exp_h) // 2)
                        btn_expand_sidebar.Location = Point(exp_x, exp_y)
                        btn_expand_sidebar.Size = Size(exp_w, exp_h)
                        right_reserve = exp_w + pad_exp_r + px(8, sc)
                    w = max(px(80, sc), nav_panel.ClientSize.Width - url_wrap.Left - right_reserve)
                    bw = max(px(40, sc), w - inner_pad * 2)
                    resized = url_wrap.Width != w
                    # Prepare a growing layered editor while its parent still
                    # clips to the old width. Expose it only after its added
                    # pixels have been painted; shrink the parent first.
                    if w > url_wrap.Width and url_box.Width != bw:
                        url_box.Width = bw
                        url_box.Refresh()
                    if url_wrap.Width != w:
                        url_wrap.Width = w
                    if url_box.Width != bw:
                        url_box.Width = bw
                    box_y = max(2, (url_wrap.Height - url_box.PreferredHeight) // 2)
                    if url_box.Left != inner_pad or url_box.Top != box_y:
                        url_box.Location = Point(inner_pad, box_y)
                    if force_repaint or resized:
                        # Only flush the 40 px toolbar, never either WebView2.
                        # Include the layered editor so its newly exposed area
                        # is painted in this update rather than a later WM_PAINT.
                        nav_panel.Invalidate()
                        url_wrap.Invalidate(True)
                        nav_panel.Update()
                        # UpdateWindow on the parent doesn't flush WM_PAINT for
                        # child HWNDs. Finish the rounded plate before its native
                        # layered editor can be presented at the new width.
                        url_wrap.Update()
                        # A native EDIT can retain newly sized layered pixels
                        # even when its parent has no pending paint. Explicitly
                        # invalidate the editor itself before flushing it.
                        url_box.Refresh()
                except Exception:
                    pass

            nav_panel.Resize += sync_nav_layout

            def on_url_box_handle_created(_s: Any, _e: Any) -> None:
                if url_box.IsHandleCreated:
                    _make_child_opaque_layered(url_box.Handle.ToInt64())

            url_box.HandleCreated += on_url_box_handle_created

            def on_url_got_focus(_s: Any, _e: Any) -> None:
                url_focus["focused"] = True
                url_wrap.Invalidate()

            def on_url_lost_focus(_s: Any, _e: Any) -> None:
                url_focus["focused"] = False
                url_wrap.Invalidate()

            url_box.GotFocus += on_url_got_focus
            url_box.LostFocus += on_url_lost_focus
            url_wrap.Controls.Add(url_box)

            nav_panel.Controls.Add(btn_back)
            nav_panel.Controls.Add(btn_reload)
            nav_panel.Controls.Add(btn_home)
            nav_panel.Controls.Add(url_wrap)
            nav_panel.Controls.Add(btn_expand_sidebar)

            chaoxing_wv = WebView2()
            chaoxing_wv.Dock = DockStyle.Fill
            chaoxing_wv.CreationProperties = make_creation_props()

            lock_banner = Label()
            lock_banner.Dock = DockStyle.Top
            lock_banner.Height = 28
            lock_banner.Visible = False
            lock_banner.Text = "任务执行中，浏览器已锁定防误触（如需操作请先点击右侧「暂停当前任务」）"
            lock_banner.TextAlign = getattr(
                __import__("System.Drawing", fromlist=["ContentAlignment"]),
                "ContentAlignment",
            ).MiddleCenter
            lock_banner.Font = chrome_fonts["lock"]
            lock_banner.BackColor = Color.FromArgb(224, 240, 255)
            lock_banner.ForeColor = Color.FromArgb(16, 72, 140)

            splitter.Panel1.Controls.Add(chaoxing_wv)
            splitter.Panel1.Controls.Add(lock_banner)
            splitter.Panel1.Controls.Add(nav_panel)

            # --- Right pane: HTML Control Panel WebView2 ---
            ui_wv = WebView2()
            ui_wv.Dock = DockStyle.Fill
            ui_wv.CreationProperties = make_creation_props()
            splitter.Panel2.Controls.Add(ui_wv)

            enable_double_buffer(splitter)

            def on_splitter_paint(_s: Any, pe: Any) -> None:
                if splitter.Panel1Collapsed:
                    return
                g = pe.Graphics
                rect = splitter.SplitterRectangle
                brush = SolidBrush(Color.Transparent if nav_palette["mica"] else nav_palette["border"])
                if nav_palette["mica"]:
                    g.CompositingMode = CompositingMode.SourceCopy
                try:
                    g.FillRectangle(brush, rect)
                finally:
                    brush.Dispose()
                    g.CompositingMode = CompositingMode.SourceOver
                if splitter_drag["hover"] and not splitter_drag["active"]:
                    rect = splitter.SplitterRectangle
                    if rect.Width >= 2 and rect.Height > 40:
                        g.SmoothingMode = SmoothingMode.AntiAlias
                        bar_h = min(44.0, rect.Height * 0.22)
                        bar_x = float(rect.X) + (float(rect.Width) - 2.4) * 0.5
                        bar_y = float(rect.Y) + (float(rect.Height) - bar_h) * 0.5
                        col = nav_palette["accent"]
                        path = build_squircle_path(bar_x, bar_y, 2.4, bar_h, 1.2, n=2.0)
                        brush = SolidBrush(col)
                        try:
                            g.FillPath(brush, path)
                        finally:
                            brush.Dispose()
                            path.Dispose()

            window_resize = {"active": False}

            def notify_ui_drag() -> None:
                # Only pause background animation; retain the page's existing
                # material/compositor layers throughout either resize gesture.
                active = bool(splitter_drag["active"] or window_resize["active"] or sidebar_anim["active"])
                try:
                    if ui_wv is not None and ui_wv.CoreWebView2 is not None:
                        flag = "true" if active else "false"
                        ui_wv.CoreWebView2.ExecuteScriptAsync(
                            f"window.__neoSetDragging && window.__neoSetDragging({flag});"
                        )
                except Exception:
                    pass
                try:
                    event_bus.publish("window_drag", {"active": active})
                except Exception:
                    pass

            def on_splitter_mouse_down(_s: Any, e: Any) -> None:
                if (
                    e.Button == MouseButtons.Left
                    and not splitter.Panel1Collapsed
                    and splitter.SplitterRectangle.Contains(e.Location)
                ):
                    stop_sidebar_animation()
                    splitter_drag["active"] = True
                    splitter_drag["hover"] = False
                    splitter_drag["offset"] = int(e.X - splitter.SplitterDistance)
                    nav_palette["drag"] = True
                    splitter.Capture = True
                    splitter.Cursor = Cursors.VSplit
                    splitter.Invalidate()
                    notify_ui_drag()

            layout_state: dict[str, Any] = {
                "user_dragged": False,
                "last_dpi": 0.0,
                "applying": False,
                "sidebar_collapsed": False,
                "saved_sidebar_dist": 0,
                "last_zoom": None,
                "last_vp_sig": "",
            }

            def sync_chaoxing_zoom(cfg: dict[str, Any] | None = None, broadcast: bool = True) -> dict[str, Any]:
                norm = normalize_viewport_config(cfg if cfg is not None else load_config())
                sc = current_dpi_scale()
                left_px = 0.0
                try:
                    if not form.IsDisposed and not splitter.Panel1Collapsed:
                        left_px = float(chaoxing_wv.ClientSize.Width or splitter.Panel1.ClientSize.Width or 0)
                except Exception:
                    left_px = 0.0
                left_logical_w = (left_px / sc) if sc > 0.0 else left_px
                vp = compute_browser_zoom(
                    left_logical_w,
                    mode=norm["browser_zoom_mode"],
                    manual_percent=norm["browser_zoom_percent"],
                    preset=norm["browser_viewport_preset"],
                    sidebar_collapsed=bool(layout_state["sidebar_collapsed"]),
                    supported=True,
                )
                try:
                    if chaoxing_wv is not None and chaoxing_wv.CoreWebView2 is not None:
                        want_zoom = float(vp["zoom"])
                        cur_zoom = float(chaoxing_wv.ZoomFactor)
                        if abs(cur_zoom - want_zoom) > 0.004:
                            chaoxing_wv.ZoomFactor = want_zoom
                            layout_state["last_zoom"] = want_zoom
                except Exception as ex:
                    log.warning(f"设置 WebView2 页面缩放失败: {ex}")
                bridge._viewport_state = dict(vp)
                sig = json.dumps(vp, sort_keys=True)
                if broadcast and sig != layout_state["last_vp_sig"]:
                    layout_state["last_vp_sig"] = sig
                    try:
                        event_bus.publish("viewport", vp)
                    except Exception:
                        pass
                return vp

            SIDEBAR_ANIM_DURATION_S = 0.22
            sidebar_anim: dict[str, Any] = {
                "active": False,
                "collapsing": False,
                "webviews_locked": False,
                "start_t": 0.0,
                "start_dist": 0,
                "target_dist": 0,
                "p1_min": 25,
                "p2_min": 25,
                "split_w": 6,
            }
            sidebar_anim_timer = WinFormsTimer()
            sidebar_anim_timer.Interval = 8

            def lock_webviews_for_gpu_slide(total_w: int, p2_fixed_w: int) -> None:
                """Keep both WebView2 surfaces at fixed size during the slide so DWM composites
                their existing DirectComposition GPU textures without per-frame HTML/CSS reflow."""
                try:
                    total_h = max(1, int(splitter.ClientSize.Height or form.ClientSize.Height or 1))
                    cx_top = int(nav_panel.Height) + (int(lock_banner.Height) if lock_banner.Visible else 0)
                    cx_h = max(1, total_h - cx_top)
                    dock_none = getattr(DockStyle, "None")

                    if chaoxing_wv.Dock != dock_none:
                        chaoxing_wv.Dock = dock_none
                    chaoxing_wv.Location = Point(0, cx_top)
                    chaoxing_wv.Size = Size(max(1, int(total_w)), cx_h)

                    if ui_wv.Dock != dock_none:
                        ui_wv.Dock = dock_none
                    ui_wv.Location = Point(0, 0)
                    ui_wv.Size = Size(max(120, int(p2_fixed_w)), total_h)
                    sidebar_anim["webviews_locked"] = True
                except Exception as ex:
                    log.warning(f"锁定 WebView2 尺寸以启用 GPU 合成滑移失败: {ex}")

            def unlock_webviews_after_gpu_slide() -> None:
                if not sidebar_anim.get("webviews_locked"):
                    return
                sidebar_anim["webviews_locked"] = False
                try:
                    if not form.IsDisposed:
                        if chaoxing_wv.Dock != DockStyle.Fill:
                            chaoxing_wv.Dock = DockStyle.Fill
                        if ui_wv.Dock != DockStyle.Fill:
                            ui_wv.Dock = DockStyle.Fill
                except Exception:
                    pass

            def compute_expanded_splitter_metrics(
                force_auto: bool = False,
                saved_dist: int = 0,
            ) -> tuple[int, int, int, int]:
                total_w = int(splitter.ClientSize.Width or form.ClientSize.Width or 0)
                sc = current_dpi_scale()
                split_w = px(6, sc)
                logical_w = total_w / sc if sc > 0.0 else float(total_w)
                panes = compute_pane_widths(logical_w, divider_logical_w=6.0)
                target_p2_px = px(panes["right_w"], sc)
                p2_min = min(px(panes["min_right_w"], sc), max(120, int(total_w * 0.36)))
                p1_min = min(px(panes["min_left_w"], sc), max(160, int(total_w - p2_min - split_w - 20)))
                p2_min = min(p2_min, max(100, int(total_w - p1_min - split_w)))
                max_dist = max(p1_min, int(total_w - p2_min - split_w))
                if not force_auto and saved_dist > 0:
                    target_dist = max(p1_min, min(max_dist, int(saved_dist)))
                elif not force_auto and layout_state["user_dragged"]:
                    target_dist = max(p1_min, min(max_dist, int(splitter.SplitterDistance)))
                else:
                    target_dist = max(p1_min, min(max_dist, int(total_w - target_p2_px - split_w)))
                return target_dist, p1_min, p2_min, split_w

            def stop_sidebar_animation() -> None:
                was_active = bool(sidebar_anim["active"])
                sidebar_anim["active"] = False
                try:
                    sidebar_anim_timer.Stop()
                except Exception:
                    pass
                unlock_webviews_after_gpu_slide()
                if was_active:
                    notify_ui_drag()

            def on_sidebar_anim_tick(_s: Any = None, _e: Any = None) -> None:
                if form.IsDisposed or not sidebar_anim["active"]:
                    stop_sidebar_animation()
                    return
                try:
                    elapsed = max(0.0, time.perf_counter() - float(sidebar_anim["start_t"]))
                    progress = min(1.0, elapsed / SIDEBAR_ANIM_DURATION_S)
                    # Cubic ease-out (Windows 11 Fluent decelerate curve)
                    eased = 1.0 - (1.0 - progress) ** 3
                    total_w = int(splitter.ClientSize.Width or form.ClientSize.Width or 0)
                    split_w = int(sidebar_anim["split_w"])
                    max_safe = max(1, total_w - split_w - 1)
                    s_dist = int(sidebar_anim["start_dist"])
                    t_dist = int(sidebar_anim["target_dist"])
                    cur_dist = int(round(s_dist + (t_dist - s_dist) * eased))
                    cur_dist = max(1, min(max_safe, cur_dist))

                    if progress < 1.0:
                        if splitter.SplitterDistance != cur_dist:
                            splitter.SplitterDistance = cur_dist
                        sync_nav_layout()
                        return

                    # Animation finished: commit final state and restore Dock=Fill
                    collapsing = bool(sidebar_anim["collapsing"])
                    p1_min = int(sidebar_anim["p1_min"])
                    p2_min = int(sidebar_anim["p2_min"])
                    sidebar_anim["active"] = False
                    try:
                        sidebar_anim_timer.Stop()
                    except Exception:
                        pass

                    if collapsing:
                        splitter.Panel2Collapsed = True
                        unlock_webviews_after_gpu_slide()
                        btn_expand_sidebar.Visible = True
                        sync_nav_layout(force_repaint=True)
                    else:
                        final_dist = max(p1_min, min(max_safe, t_dist))
                        splitter.Panel1MinSize = 0
                        splitter.Panel2MinSize = 0
                        splitter.SplitterDistance = final_dist
                        splitter.Panel1MinSize = p1_min
                        splitter.Panel2MinSize = p2_min
                        unlock_webviews_after_gpu_slide()
                        sync_nav_layout(force_repaint=True)
                    notify_ui_drag()
                    sync_chaoxing_zoom(broadcast=True)
                except Exception as ex:
                    log.warning(f"右侧助手栏过渡动画帧失败: {ex}")
                    stop_sidebar_animation()

            sidebar_anim_timer.Tick += on_sidebar_anim_tick

            def set_sidebar_collapsed(collapsed: bool) -> dict[str, Any]:
                want = bool(collapsed)
                if form.IsDisposed or splitter.Panel1Collapsed:
                    return sync_chaoxing_zoom(broadcast=True)
                try:
                    if want == layout_state["sidebar_collapsed"] and not sidebar_anim["active"]:
                        return sync_chaoxing_zoom(broadcast=False)
                    total_w = int(splitter.ClientSize.Width or form.ClientSize.Width or 0)
                    sc = current_dpi_scale()
                    split_w = px(6, sc)
                    if total_w < 300:
                        stop_sidebar_animation()
                        layout_state["sidebar_collapsed"] = want
                        splitter.Panel2Collapsed = want
                        btn_expand_sidebar.Visible = want
                        sync_nav_layout(force_repaint=True)
                        return sync_chaoxing_zoom(broadcast=True)

                    max_safe = max(1, total_w - split_w - 1)
                    if want:
                        if not layout_state["sidebar_collapsed"] and not sidebar_anim["active"] and splitter.SplitterDistance > 0:
                            layout_state["saved_sidebar_dist"] = int(splitter.SplitterDistance)
                        cur_dist = int(splitter.SplitterDistance) if not splitter.Panel2Collapsed else max_safe
                        p2_fixed_w = max(
                            px(316, sc),
                            int(ui_wv.Width if sidebar_anim["webviews_locked"] else (total_w - cur_dist - split_w)),
                        )
                        lock_webviews_for_gpu_slide(total_w, p2_fixed_w)
                        layout_state["sidebar_collapsed"] = True
                        splitter.Panel1MinSize = 0
                        splitter.Panel2MinSize = 0
                        sidebar_anim.update({
                            "active": True,
                            "collapsing": True,
                            "start_t": time.perf_counter(),
                            "start_dist": max(1, min(max_safe, cur_dist)),
                            "target_dist": max_safe,
                            "p1_min": 25,
                            "p2_min": 25,
                            "split_w": split_w,
                        })
                        notify_ui_drag()
                        sidebar_anim_timer.Start()
                    else:
                        saved_d = int(layout_state.get("saved_sidebar_dist") or 0)
                        target_dist, p1_min, p2_min, split_w = compute_expanded_splitter_metrics(
                            force_auto=(saved_d <= 0 or not layout_state["user_dragged"]),
                            saved_dist=saved_d,
                        )
                        max_safe = max(1, total_w - split_w - 1)
                        clamped_target = max(p1_min, min(max_safe, target_dist))
                        p2_fixed_w = max(p2_min, total_w - clamped_target - split_w)
                        layout_state["sidebar_collapsed"] = False
                        btn_expand_sidebar.Visible = False
                        splitter.Panel1MinSize = 0
                        splitter.Panel2MinSize = 0
                        if splitter.Panel2Collapsed:
                            splitter.Panel2Collapsed = False
                            lock_webviews_for_gpu_slide(total_w, p2_fixed_w)
                            splitter.SplitterDistance = max_safe
                            start_dist = max_safe
                        else:
                            lock_webviews_for_gpu_slide(total_w, p2_fixed_w)
                            start_dist = max(1, min(max_safe, int(splitter.SplitterDistance)))
                        sync_nav_layout(force_repaint=True)
                        sidebar_anim.update({
                            "active": True,
                            "collapsing": False,
                            "start_t": time.perf_counter(),
                            "start_dist": start_dist,
                            "target_dist": clamped_target,
                            "p1_min": p1_min,
                            "p2_min": p2_min,
                            "split_w": split_w,
                        })
                        notify_ui_drag()
                        sidebar_anim_timer.Start()
                except Exception as ex:
                    log.warning(f"切换 Windows 右侧助手栏失败: {ex}")
                    stop_sidebar_animation()
                # Return updated sidebar_collapsed immediately so HTTP API responds without waiting 220ms;
                # final zoom & width will broadcast when the slide animation completes.
                vp = dict(bridge._viewport_state)
                vp["sidebar_collapsed"] = bool(layout_state["sidebar_collapsed"])
                bridge._viewport_state = dict(vp)
                return vp

            def apply_dpi_chrome_layout() -> float:
                """Scale left browser toolbar, buttons, URL bar, lock banner, fonts & form min size to the active monitor DPI."""
                sc = current_dpi_scale()
                try:
                    if abs(sc - float(chrome_fonts.get("dpi") or 0.0)) > 0.01:
                        old_fonts = [chrome_fonts.get("btn"), chrome_fonts.get("url"), chrome_fonts.get("lock")]
                        new_btn_font = make_chrome_font(12.0, sc)
                        new_url_font = make_chrome_font(12.5, sc)
                        new_lock_font = make_chrome_font(12.0, sc)
                        chrome_fonts["dpi"] = sc
                        chrome_fonts["btn"] = new_btn_font
                        chrome_fonts["url"] = new_url_font
                        chrome_fonts["lock"] = new_lock_font
                        for b_ctrl in (btn_back, btn_reload, btn_home, btn_expand_sidebar):
                            b_ctrl.Font = new_btn_font
                        url_box.Font = new_url_font
                        lock_banner.Font = new_lock_font
                        for old_f in old_fonts:
                            if old_f is not None:
                                try:
                                    old_f.Dispose()
                                except Exception:
                                    pass

                    nav_h = px(44, sc)
                    btn_w = px(68, sc)
                    btn_h = px(28, sc)
                    btn_y = max(2, (nav_h - btn_h) // 2)
                    pad_x = px(6, sc)
                    gap = px(4, sc)

                    if nav_panel.Height != nav_h:
                        nav_panel.Height = nav_h
                    for idx_b, b_ctrl in enumerate((btn_back, btn_reload, btn_home)):
                        bx = pad_x + idx_b * (btn_w + gap)
                        b_ctrl.Location = Point(bx, btn_y)
                        b_ctrl.Size = Size(btn_w, btn_h)

                    url_x = pad_x + 3 * (btn_w + gap) + px(2, sc)
                    url_wrap.Location = Point(url_x, btn_y)
                    url_wrap.Height = btn_h

                    lock_h = px(28, sc)
                    if lock_banner.Height != lock_h:
                        lock_banner.Height = lock_h

                    try:
                        wa = Screen.FromControl(form).WorkingArea
                        min_w = min(px(900, sc), max(640, int(wa.Width * 0.85)))
                        min_h = min(px(560, sc), max(460, int(wa.Height * 0.85)))
                        form.MinimumSize = Size(min_w, min_h)
                    except Exception:
                        pass

                    sync_nav_layout(force_repaint=True)
                except Exception as ex:
                    log.warning(f"应用 DPI 顶栏布局失败: {ex}")
                return sc

            def apply_adaptive_splitter_layout(force_auto: bool = False, saved_dist: int = 0) -> None:
                """Auto-size right HTML control panel to a comfortable logical CSS width across any DPI/laptop screen."""
                if form.IsDisposed or splitter.Panel1Collapsed or layout_state["applying"] or sidebar_anim["active"]:
                    return
                if layout_state["sidebar_collapsed"] or splitter.Panel2Collapsed:
                    sync_nav_layout()
                    sync_chaoxing_zoom(broadcast=True)
                    return
                if form.WindowState == FormWindowState.Minimized:
                    return
                total_w = int(splitter.ClientSize.Width or form.ClientSize.Width or 0)
                if total_w < 300:
                    return
                layout_state["applying"] = True
                try:
                    sc = current_dpi_scale()
                    layout_state["last_dpi"] = sc
                    target_dist, p1_min, p2_min, split_w = compute_expanded_splitter_metrics(
                        force_auto=force_auto,
                        saved_dist=saved_dist,
                    )

                    # Reset min sizes first so WinForms SplitContainer never throws InvalidOperationException on DPI/width changes
                    splitter.Panel1MinSize = 25
                    splitter.Panel2MinSize = 25
                    if splitter.SplitterWidth != split_w:
                        splitter.SplitterWidth = split_w
                    splitter.SplitterDistance = target_dist
                    splitter.Panel1MinSize = p1_min
                    splitter.Panel2MinSize = p2_min
                    sync_nav_layout()
                except Exception as ex:
                    log.warning(f"自适应分栏布局调整失败: {ex}")
                finally:
                    layout_state["applying"] = False
                sync_chaoxing_zoom(broadcast=True)

            def on_splitter_mouse_move(_s: Any, e: Any) -> None:
                if splitter.Panel1Collapsed:
                    return
                if splitter_drag["active"]:
                    cur_x = _coalesce_mousemove_x(
                        splitter.Handle.ToInt64() if splitter.IsHandleCreated else 0,
                        int(e.X),
                    )
                    min_d = max(120, int(splitter.Panel1MinSize))
                    max_d = max(min_d, int(splitter.ClientSize.Width - splitter.Panel2MinSize - splitter.SplitterWidth))
                    target_d = max(min_d, min(max_d, int(cur_x - splitter_drag["offset"])))
                    if target_d != splitter.SplitterDistance:
                        layout_state["user_dragged"] = True
                        try:
                            splitter.SplitterDistance = target_d
                        except Exception:
                            pass
                    return
                in_bar = splitter.SplitterRectangle.Contains(e.Location)
                splitter.Cursor = Cursors.VSplit if in_bar else Cursors.Default
                if in_bar != splitter_drag["hover"]:
                    splitter_drag["hover"] = in_bar
                    splitter.Invalidate()

            def on_splitter_drag_end(_s: Any, _e: Any) -> None:
                if not splitter_drag["active"]:
                    return
                splitter_drag["active"] = False
                try:
                    splitter.Capture = False
                except Exception:
                    pass
                nav_palette["drag"] = False
                notify_ui_drag()
                sync_nav_layout(force_repaint=True)
                splitter.Invalidate()
                sync_chaoxing_zoom(broadcast=True)

            def on_splitter_mouse_leave(_s: Any, _e: Any) -> None:
                if not splitter_drag["active"]:
                    splitter.Cursor = Cursors.Default
                    if splitter_drag["hover"]:
                        splitter_drag["hover"] = False
                        splitter.Invalidate()

            splitter.Paint += on_splitter_paint
            splitter.MouseDown += on_splitter_mouse_down
            splitter.MouseMove += on_splitter_mouse_move
            splitter.MouseUp += on_splitter_drag_end
            splitter.MouseCaptureChanged += on_splitter_drag_end
            splitter.MouseLeave += on_splitter_mouse_leave

            def on_window_resize_begin(_s: Any, _e: Any) -> None:
                stop_sidebar_animation()
                window_resize["active"] = True
                notify_ui_drag()

            def on_window_resize_end(_s: Any, _e: Any) -> None:
                window_resize["active"] = False
                notify_ui_drag()
                if not form.IsDisposed and not splitter.Panel1Collapsed:
                    cur_sc = current_dpi_scale()
                    if abs(cur_sc - layout_state["last_dpi"]) > 0.01:
                        layout_state["user_dragged"] = False
                        apply_dpi_chrome_layout()
                        apply_adaptive_splitter_layout(force_auto=True)
                    else:
                        apply_adaptive_splitter_layout(force_auto=not layout_state["user_dragged"])

            def on_form_size_changed(_s: Any, _e: Any) -> None:
                if form.IsDisposed or form.WindowState == FormWindowState.Minimized:
                    return
                if splitter.Panel1Collapsed or splitter_drag["active"] or window_resize["active"] or sidebar_anim["active"]:
                    return
                cur_sc = current_dpi_scale()
                if abs(cur_sc - layout_state["last_dpi"]) > 0.01:
                    layout_state["user_dragged"] = False
                    apply_dpi_chrome_layout()
                    apply_adaptive_splitter_layout(force_auto=True)
                else:
                    apply_adaptive_splitter_layout(force_auto=not layout_state["user_dragged"])

            def on_dpi_changed(_s: Any, _e: Any) -> None:
                if form.IsDisposed:
                    return
                stop_sidebar_animation()
                layout_state["user_dragged"] = False
                apply_dpi_chrome_layout()
                if not splitter.Panel1Collapsed:
                    apply_adaptive_splitter_layout(force_auto=True)

            form.ResizeBegin += on_window_resize_begin
            form.ResizeEnd += on_window_resize_end
            form.SizeChanged += on_form_size_changed
            try:
                form.DpiChanged += on_dpi_changed
            except Exception:
                pass

            form.Controls.Add(splitter)

            auth_forms: list[Any] = []
            task_str_action = Action[Task[String]]
            initial_theme = read_windows_theme_info()
            theme_state: dict[str, Any] = {
                "dark": initial_theme["theme"] == "dark",
                "info": initial_theme,
                "sig": json.dumps(initial_theme, sort_keys=True),
            }

            def set_wv_color_scheme(wv: Any, is_dark: bool, transparent: bool = False) -> None:
                try:
                    if transparent:
                        wv.DefaultBackgroundColor = Color.Transparent
                    else:
                        wv.DefaultBackgroundColor = (
                            Color.FromArgb(255, 32, 32, 32) if is_dark else Color.FromArgb(255, 243, 243, 243)
                        )
                    if wv.CoreWebView2 and hasattr(wv.CoreWebView2, "Profile") and wv.CoreWebView2.Profile:
                        wv.CoreWebView2.Profile.PreferredColorScheme = (
                            CoreWebView2PreferredColorScheme.Dark
                            if is_dark
                            else CoreWebView2PreferredColorScheme.Light
                        )
                except Exception:
                    pass

            def apply_native_theme(theme_info: dict[str, Any], broadcast: bool = True) -> None:
                info = dict(theme_info)
                is_dark = info.get("theme") == "dark"
                want_mica = bool(info.get("transparent"))
                effective_mica = want_mica

                if form.IsHandleCreated:
                    dwm_ok = apply_dwm_window_backdrop(
                        form.Handle.ToInt64(), is_dark, want_mica, str(info.get("material") or "mica")
                    )
                    if want_mica and not dwm_ok:
                        effective_mica = False
                        info["transparent"] = False

                theme_state["dark"] = is_dark
                theme_state["info"] = info
                theme_state["sig"] = json.dumps(info, sort_keys=True)

                ar, ag, ab = _hex_to_rgb(str(info.get("primary") or ("#60cdff" if is_dark else "#005fb8")))
                accent_col = Color.FromArgb(255, ar, ag, ab)

                # Windows 11 Fluent Design 官方中性色板（按钮使用不透明底色，确保 ClearType 亚像素文字在 Mica 上零边缘伪影）
                if is_dark:
                    bg_main = Color.FromArgb(255, 32, 32, 32)       # #202020 Win11 SolidBackgroundFillColorBase
                    bg_bar = Color.FromArgb(255, 32, 32, 32)        # #202020
                    bg_btn = Color.FromArgb(255, 45, 45, 45)
                    bg_btn_hover = Color.FromArgb(255, 58, 58, 58)
                    bg_btn_down = Color.FromArgb(255, 68, 68, 68)
                    bg_input = Color.FromArgb(255, 43, 43, 43)      # #2b2b2b (与 url_box 完全一致的不透明底色)
                    border_col = Color.FromArgb(255, 68, 68, 68)    # #444444
                    fg_text = Color.FromArgb(255, 245, 245, 245)    # #f5f5f5
                else:
                    bg_main = Color.FromArgb(255, 243, 243, 243)    # #f3f3f3 Win11 SolidBackgroundFillColorBase
                    bg_bar = Color.FromArgb(255, 243, 243, 243)     # #f3f3f3
                    bg_btn = Color.FromArgb(255, 255, 255, 255)
                    bg_btn_hover = Color.FromArgb(255, 240, 240, 240)
                    bg_btn_down = Color.FromArgb(255, 226, 226, 226)
                    bg_input = Color.FromArgb(255, 255, 255, 255)   # #ffffff (与 url_box 完全一致的不透明底色)
                    border_col = Color.FromArgb(255, 214, 214, 214) # #d6d6d6
                    fg_text = Color.FromArgb(255, 26, 26, 26)       # #1a1a1a

                # 当 Win11 DWM Mica 云母开启时，将主窗体、分隔条、顶部导航栏与右侧面板底色设为 Color.Black (DWM Alpha=0)，
                # 并由 GDI+ SourceCopy 清除圆角外缘为 Color.Transparent，使标题栏、左侧工具栏与右侧控制面板融为无缝 Mica 一体；
                # 地址栏 TextBox 通过 WS_EX_LAYERED(Alpha=255) 隔离 GDI 透明穿透，网页 WebView2 保持不透明。
                chrome_bg = Color.Black if effective_mica else bg_bar
                form.BackColor = Color.Black if effective_mica else bg_main
                form.ForeColor = fg_text
                splitter.BackColor = Color.Black if effective_mica else border_col
                splitter.Panel1.BackColor = Color.Black if effective_mica else bg_main
                splitter.Panel2.BackColor = Color.Black if effective_mica else bg_main
                nav_panel.BackColor = chrome_bg

                nav_palette["mica"] = effective_mica
                nav_palette["bg_bar"] = bg_bar
                nav_palette["bg_btn"] = bg_btn
                nav_palette["bg_btn_hover"] = bg_btn_hover
                nav_palette["bg_btn_down"] = bg_btn_down
                nav_palette["bg_input"] = bg_input
                nav_palette["border"] = border_col
                nav_palette["accent"] = accent_col
                nav_palette["fg"] = fg_text
                # Preserve alpha on native glass; buffered GDI BitBlt loses it.
                for chrome_control in (splitter, nav_panel, btn_back, btn_reload, btn_home, btn_expand_sidebar, url_wrap):
                    enable_double_buffer(chrome_control, not effective_mica)

                nav_panel.Invalidate()
                for btn in (btn_back, btn_reload, btn_home, btn_expand_sidebar):
                    btn.BackColor = chrome_bg
                    btn.ForeColor = fg_text
                    btn.Invalidate()

                url_wrap.BackColor = chrome_bg
                url_wrap.Invalidate()
                url_box.BackColor = bg_input
                url_box.ForeColor = fg_text
                if url_box.IsHandleCreated:
                    _make_child_opaque_layered(url_box.Handle.ToInt64())

                set_wv_color_scheme(chaoxing_wv, is_dark, transparent=False)
                set_wv_color_scheme(ui_wv, is_dark, transparent=effective_mica)

                for dlg in list(auth_forms):
                    try:
                        if not dlg.IsDisposed:
                            dlg.BackColor = bg_main
                            if dlg.IsHandleCreated:
                                apply_dwm_window_backdrop(dlg.Handle.ToInt64(), is_dark, False)
                            for ctrl in dlg.Controls:
                                if isinstance(ctrl, WebView2):
                                    set_wv_color_scheme(ctrl, is_dark, transparent=False)
                    except Exception:
                        pass

                if broadcast:
                    event_bus.publish("theme", info)

            apply_native_theme(initial_theme, broadcast=False)

            def sync_windows_theme_if_changed() -> None:
                if form.IsDisposed or splitter_drag["active"] or window_resize["active"] or sidebar_anim["active"]:
                    return
                new_info = read_windows_theme_info()
                new_sig = json.dumps(new_info, sort_keys=True)
                if new_sig != theme_state["sig"]:
                    apply_native_theme(new_info, broadcast=True)
                # 让 GDI 控件的透明边缘在系统材质上及时重绘。
                try:
                    nav_panel.Invalidate()
                except Exception:
                    pass

            def on_user_pref_changed(_sender: Any, _args: Any) -> None:
                try:
                    if form.IsHandleCreated and not form.IsDisposed:
                        form.BeginInvoke(Action(sync_windows_theme_if_changed))
                except Exception:
                    pass

            bridge._theme_refresher = sync_windows_theme_if_changed
            SystemEvents.UserPreferenceChanged += on_user_pref_changed

            # Windows 修改主题强调色 (AccentPalette) 或“透明效果”开关时，.NET UserPreferenceChanged 不总是触发，
            # 使用轻量 2.5 秒定时器监听注册表变化，实现不重启软件即可实时跟随 Windows 颜色与毛玻璃开关。
            theme_poll_timer = WinFormsTimer()
            theme_poll_timer.Interval = 2500
            theme_poll_timer.Tick += lambda _s, _e: sync_windows_theme_if_changed()
            theme_poll_timer.Start()

            def close_all_auth_dialogs() -> None:
                for dlg in list(auth_forms):
                    try:
                        if not dlg.IsDisposed:
                            dlg.Close()
                    except Exception:
                        pass
                auth_forms.clear()

            def open_auth_dialog(url: str) -> None:
                # Reuse or replace existing auth dialog cleanly
                close_all_auth_dialogs()
                dlg = Form()
                dlg.Text = "账号登录授权（登录完成后将自动检测并关闭）"
                dlg.Size = Size(960, 700)
                if app_icon is not None:
                    dlg.Icon = app_icon
                is_dark = theme_state["dark"]
                dlg.BackColor = Color.FromArgb(255, 32, 32, 32) if is_dark else Color.FromArgb(255, 243, 243, 243)

                wv = WebView2()
                wv.Dock = DockStyle.Fill
                wv.CreationProperties = make_creation_props()
                set_wv_color_scheme(wv, is_dark, transparent=False)
                dlg.Controls.Add(wv)
                auth_forms.append(dlg)

                def on_dlg_closed(_s: Any, _e: Any) -> None:
                    if dlg in auth_forms:
                        auth_forms.remove(dlg)

                def on_auth_wv_ready(_s: Any, e: Any) -> None:
                    if e.IsSuccess and wv.CoreWebView2:
                        set_wv_color_scheme(wv, theme_state["dark"], transparent=False)
                        wv.CoreWebView2.Navigate(url)

                def on_dlg_shown(_s: Any, _e: Any) -> None:
                    if dlg.IsHandleCreated:
                        apply_dwm_window_backdrop(dlg.Handle.ToInt64(), theme_state["dark"], False)
                    wv.EnsureCoreWebView2Async(None)

                dlg.FormClosed += on_dlg_closed
                wv.CoreWebView2InitializationCompleted += on_auth_wv_ready
                dlg.Shown += on_dlg_shown
                dlg.Show(form)

            map_forms: list[Any] = []

            def close_map_pickers() -> None:
                for md in list(map_forms):
                    try:
                        if not md.IsDisposed:
                            md.Close()
                    except Exception:
                        pass
                map_forms.clear()

            def open_map_picker_dialog() -> None:
                """Open built-in login-free Chinese map picker (zero developer account, auto BD-09 conversion)."""
                close_map_pickers()
                dlg = Form()
                dlg.Text = "高德地图选点（免登录 · 搜索学校/教学楼、查看我的位置或点击地图选点）"
                dlg.Size = Size(1020, 700)
                if app_icon is not None:
                    dlg.Icon = app_icon
                is_dark = theme_state["dark"]
                dlg.BackColor = Color.FromArgb(255, 32, 32, 32) if is_dark else Color.FromArgb(255, 243, 243, 243)

                wv = WebView2()
                wv.Dock = DockStyle.Fill
                wv.CreationProperties = make_creation_props()
                set_wv_color_scheme(wv, is_dark, transparent=False)
                dlg.Controls.Add(wv)
                map_forms.append(dlg)

                def on_web_msg(_s: Any, args: Any) -> None:
                    try:
                        raw = str(args.TryGetWebMessageAsString() or "").strip()
                        if raw == "close_map_picker" and not dlg.IsDisposed:
                            dlg.Close()
                    except Exception:
                        pass

                def on_map_permission(_s: Any, args: Any) -> None:
                    try:
                        uri = str(args.Uri or "").lower()
                        if uri.startswith("http://127.0.0.1") or uri.startswith("http://localhost"):
                            args.State = CoreWebView2PermissionState.Allow
                    except Exception:
                        pass

                def on_map_wv_ready(_s: Any, e: Any) -> None:
                    if not (e.IsSuccess and wv.CoreWebView2):
                        return
                    core = wv.CoreWebView2
                    core.Settings.IsStatusBarEnabled = False
                    set_wv_color_scheme(wv, theme_state["dark"], transparent=False)
                    core.PermissionRequested += on_map_permission
                    core.WebMessageReceived += on_web_msg
                    picker_url = ui_url.rstrip("/") + "/map-picker.html"
                    core.Navigate(picker_url)

                def on_map_shown(_s: Any, _e: Any) -> None:
                    if dlg.IsHandleCreated:
                        apply_dwm_window_backdrop(dlg.Handle.ToInt64(), theme_state["dark"], False)
                    wv.EnsureCoreWebView2Async(None)

                def on_map_closed(_s: Any, _e: Any) -> None:
                    if dlg in map_forms:
                        map_forms.remove(dlg)

                dlg.FormClosed += on_map_closed
                wv.CoreWebView2InitializationCompleted += on_map_wv_ready
                dlg.Shown += on_map_shown
                dlg.Show(form)

            def on_chaoxing_ready(_sender: Any, e: Any) -> None:
                if not e.IsSuccess:
                    ex = getattr(e, "InitializationException", "未知错误")
                    log.error(f"学习通 WebView2 初始化失败: {ex}")
                    MessageBox.Show(
                        f"初始化系统 Edge WebView2 失败，请确认已安装 Edge WebView2 Runtime。\n\n详情：{ex}",
                        "WebView2 初始化失败",
                        MessageBoxButtons.OK,
                        MessageBoxIcon.Error,
                    )
                    return

                core = chaoxing_wv.CoreWebView2
                core.Settings.AreDefaultContextMenusEnabled = True
                core.Settings.IsStatusBarEnabled = False
                try:
                    core.IsMuted = bridge.get_muted()
                except Exception:
                    pass
                set_wv_color_scheme(chaoxing_wv, theme_state["dark"])

                def on_new_window(_s: Any, args: Any) -> None:
                    args.Handled = True
                    uri = str(args.Uri or "")
                    if uri:
                        core.Navigate(uri)

                def on_source_changed(_s: Any, _args: Any) -> None:
                    u = str(core.Source or "")
                    url_box.Text = u
                    bridge.set_current_url(u)
                    controller.on_url_changed(u)

                def on_nav_completed(_s: Any, args: Any) -> None:
                    sync_chaoxing_zoom(broadcast=True)
                    if args.IsSuccess:
                        u = str(core.Source or "")
                        bridge.set_current_url(u)
                        controller.on_page_loaded(u)

                def on_frame_created(_s: Any, args: Any) -> None:
                    bridge.register_frame(args.Frame)

                core.NewWindowRequested += on_new_window
                core.SourceChanged += on_source_changed
                core.NavigationCompleted += on_nav_completed
                core.FrameCreated += on_frame_created

                sync_scheduler = TaskScheduler.FromCurrentSynchronizationContext()
                bridge.attach(
                    form,
                    chaoxing_wv,
                    Action,
                    task_str_action,
                    sync_scheduler,
                    open_auth_dialog,
                    close_all_auth_dialogs,
                    open_map_picker_dialog,
                )
                sync_chaoxing_zoom(broadcast=True)

                # 开启 Chromium 底层永久焦点仿真（即使窗口切至后台或最小化，内核仍视页面为前台聚焦状态）
                try:
                    core.CallDevToolsProtocolMethodAsync(
                        "Emulation.setFocusEmulationEnabled",
                        json.dumps({"enabled": True}),
                    )
                except Exception as cdp_ex:
                    log.warning(f"开启 WebView2 焦点仿真失败（将回退纯脚本保护）: {cdp_ex}")

                # 在首次导航前注册 document_start 注入脚本（覆盖主页面与所有嵌套 iframe，早于学习通任何脚本执行）
                def _after_init_script(_task: Any) -> None:
                    try:
                        if not form.IsDisposed and chaoxing_wv.CoreWebView2:
                            chaoxing_wv.CoreWebView2.Navigate(CHAOXING_HOME_URL)
                    except Exception as nav_ex:
                        log.error(f"初始导航失败: {nav_ex}")

                try:
                    init_task = core.AddScriptToExecuteOnDocumentCreatedAsync(build_always_foreground_init_js())
                    init_task.ContinueWith(task_str_action(_after_init_script), sync_scheduler)
                except Exception as init_ex:
                    log.warning(f"注册 document_start 前台保活脚本失败: {init_ex}")
                    core.Navigate(CHAOXING_HOME_URL)

                event_bus.emit_log("系统 Edge WebView2 内核已就绪（已启用底层永久前台伪装与防切窗暂停保护）。")

            def on_ui_ready(_sender: Any, e: Any) -> None:
                if not e.IsSuccess:
                    ex = getattr(e, "InitializationException", "未知错误")
                    log.error(f"HTML 控制面板 WebView2 初始化失败: {ex}")
                    return
                ui_wv.CoreWebView2.Settings.IsStatusBarEnabled = False

                def on_ui_permission(_s: Any, args: Any) -> None:
                    try:
                        uri = str(args.Uri or "").lower()
                        if uri.startswith("http://127.0.0.1") or uri.startswith("http://localhost"):
                            args.State = CoreWebView2PermissionState.Allow
                    except Exception:
                        pass

                ui_wv.CoreWebView2.PermissionRequested += on_ui_permission
                set_wv_color_scheme(
                    ui_wv,
                    theme_state["dark"],
                    transparent=bool(theme_state["info"].get("transparent")),
                )
                ui_wv.CoreWebView2.Navigate(ui_url)
                log.info(f"HTML 控制面板已加载: {ui_url}")

            chaoxing_wv.CoreWebView2InitializationCompleted += on_chaoxing_ready
            ui_wv.CoreWebView2InitializationCompleted += on_ui_ready

            onboarding_ui_state = {
                "fullscreen": False,
                "saved_distance": 0,
                "chaoxing_started": False,
            }

            def ensure_chaoxing_started() -> None:
                if onboarding_ui_state["chaoxing_started"]:
                    return
                onboarding_ui_state["chaoxing_started"] = True
                try:
                    chaoxing_wv.EnsureCoreWebView2Async(None)
                except Exception:
                    pass

            def set_onboarding_fullscreen(active: bool) -> None:
                want = bool(active)
                try:
                    if form.IsDisposed:
                        return
                    if want:
                        stop_sidebar_animation()
                        if not splitter.Panel1Collapsed and splitter.SplitterDistance > 0:
                            onboarding_ui_state["saved_distance"] = int(splitter.SplitterDistance)
                        onboarding_ui_state["fullscreen"] = True
                        splitter.Panel1Collapsed = True
                    else:
                        stop_sidebar_animation()
                        onboarding_ui_state["fullscreen"] = False
                        layout_state["sidebar_collapsed"] = False
                        btn_expand_sidebar.Visible = False
                        splitter.Panel2Collapsed = False
                        splitter.Panel1Collapsed = False
                        saved = onboarding_ui_state["saved_distance"]
                        apply_dpi_chrome_layout()
                        apply_adaptive_splitter_layout(
                            force_auto=(saved <= 0 or not layout_state["user_dragged"]),
                            saved_dist=saved,
                        )
                        ensure_chaoxing_started()
                        sync_chaoxing_zoom(broadcast=True)
                except Exception as ob_ex:
                    log.warning(f"切换引导全屏布局失败: {ob_ex}")

            def save_text_file_dialog(default_name: str, content: str, title: str = "导出调试日志") -> dict[str, Any]:
                if form.IsDisposed:
                    return {"saved": False, "cancelled": True}
                dlg = SaveFileDialog()
                try:
                    dlg.Title = title or "导出调试日志"
                    dlg.FileName = default_name or "XxtAssistant_debug.log"
                    dlg.DefaultExt = "log"
                    dlg.Filter = "调试日志 (*.log;*.txt)|*.log;*.txt|所有文件 (*.*)|*.*"
                    dlg.AddExtension = True
                    dlg.OverwritePrompt = True
                    try:
                        desktop_dir = str(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory) or "")
                        if desktop_dir and Path(desktop_dir).exists():
                            dlg.InitialDirectory = desktop_dir
                    except Exception:
                        pass
                    res = dlg.ShowDialog(form)
                    if res != DialogResult.OK or not str(dlg.FileName or "").strip():
                        return {"saved": False, "cancelled": True}
                    out_path = Path(str(dlg.FileName))
                    out_path.parent.mkdir(parents=True, exist_ok=True)
                    out_path.write_text(content, encoding="utf-8")
                    return {"saved": True, "cancelled": False, "path": str(out_path)}
                finally:
                    try:
                        dlg.Dispose()
                    except Exception:
                        pass

            def on_shown(_s: Any, _e: Any) -> None:
                apply_native_theme(read_windows_theme_info(), broadcast=False)
                bridge.attach_shell_handlers(
                    form,
                    Action,
                    open_auth_dialog,
                    close_all_auth_dialogs,
                    open_map_picker_dialog,
                    set_onboarding_fullscreen,
                    save_text_file_dialog,
                    lambda cfg=None: sync_chaoxing_zoom(cfg, broadcast=True),
                    set_sidebar_collapsed,
                )
                need_onboarding = not bool(load_config().get("onboarding_completed", False))
                layout_state["user_dragged"] = False
                apply_dpi_chrome_layout()
                if need_onboarding:
                    # 首次启动直接以窗口内全屏展示使用教程，零左侧网页闪烁
                    onboarding_ui_state["fullscreen"] = True
                    splitter.Panel1Collapsed = True
                else:
                    apply_adaptive_splitter_layout(force_auto=True)
                    ensure_chaoxing_started()
                ui_wv.EnsureCoreWebView2Async(None)

            btn_back.Click += lambda _s, _e: bridge.go_back()
            btn_reload.Click += lambda _s, _e: bridge.reload()
            btn_home.Click += lambda _s, _e: bridge.navigate(CHAOXING_HOME_URL)
            btn_expand_sidebar.Click += lambda _s, _e: set_sidebar_collapsed(False)

            def on_form_keydown(_s: Any, e: KeyEventArgs) -> None:
                if not e.Control or e.Alt:
                    return
                if e.KeyCode in (Keys.Oemplus, Keys.Add):
                    e.SuppressKeyPress = True
                    cur_pct = int(bridge.get_viewport_state().get("zoom_percent") or 100)
                    nxt = step_manual_zoom_percent(cur_pct, 5)
                    saved = save_config({"browser_zoom_mode": "manual", "browser_zoom_percent": nxt})
                    sync_chaoxing_zoom(saved, broadcast=True)
                elif e.KeyCode in (Keys.OemMinus, Keys.Subtract):
                    e.SuppressKeyPress = True
                    cur_pct = int(bridge.get_viewport_state().get("zoom_percent") or 100)
                    nxt = step_manual_zoom_percent(cur_pct, -5)
                    saved = save_config({"browser_zoom_mode": "manual", "browser_zoom_percent": nxt})
                    sync_chaoxing_zoom(saved, broadcast=True)
                elif e.KeyCode in (Keys.D0, Keys.NumPad0):
                    e.SuppressKeyPress = True
                    saved = save_config({"browser_zoom_mode": "auto"})
                    sync_chaoxing_zoom(saved, broadcast=True)
                elif e.KeyCode == Keys.OemPipe:
                    e.SuppressKeyPress = True
                    set_sidebar_collapsed(not layout_state["sidebar_collapsed"])

            form.KeyDown += on_form_keydown

            def on_url_keydown(_s: Any, e: KeyEventArgs) -> None:
                if e.KeyCode == Keys.Enter:
                    e.SuppressKeyPress = True
                    txt = str(url_box.Text or "").strip()
                    if txt:
                        if "://" not in txt:
                            txt = "https://" + txt
                        bridge.navigate(txt)

            url_box.KeyDown += on_url_keydown
            form.Shown += on_shown

            # Lock left-pane Chaoxing WebView2 while a task is actively running (and NOT paused)
            browser_lock_state = {"locked": False}

            def sync_browser_lock_state(_s: Any = None, _e: Any = None) -> None:
                if form.IsDisposed:
                    return
                try:
                    ts = controller.get_task_state()
                    should_lock = bool(ts.get("running")) and not bool(ts.get("paused"))
                    if should_lock != browser_lock_state["locked"]:
                        browser_lock_state["locked"] = should_lock
                        chaoxing_wv.Enabled = not should_lock
                        nav_panel.Enabled = not should_lock
                        lock_banner.Visible = should_lock
                except Exception:
                    pass

            browser_lock_timer = WinFormsTimer()
            browser_lock_timer.Interval = 180
            browser_lock_timer.Tick += sync_browser_lock_state
            browser_lock_timer.Start()

            def on_closing(_s: Any, _e: Any) -> None:
                try:
                    stop_sidebar_animation()
                    sidebar_anim_timer.Dispose()
                except Exception:
                    pass
                try:
                    browser_lock_timer.Stop()
                    browser_lock_timer.Dispose()
                except Exception:
                    pass
                try:
                    theme_poll_timer.Stop()
                    theme_poll_timer.Dispose()
                except Exception:
                    pass
                try:
                    SystemEvents.UserPreferenceChanged -= on_user_pref_changed
                except Exception:
                    pass
                close_all_auth_dialogs()
                close_map_pickers()
                controller.stop_solve()
                if on_close:
                    try:
                        on_close()
                    except Exception:
                        pass

            form.FormClosing += on_closing
            Application.Run(form)
        except BaseException as exc:
            err_holder.append(exc)

    sta_thread = NetThread(ThreadStart(run_sta))
    sta_thread.SetApartmentState(ApartmentState.STA)
    sta_thread.Start()
    sta_thread.Join()

    if err_holder:
        raise err_holder[0]
