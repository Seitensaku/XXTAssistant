"""Cross-platform adaptive desktop viewport layout & page-zoom calculator.

Shared by both desktop/macos_shell.py (WKWebView.pageZoom) and
desktop/webview2_shell.py (WebView2.ZoomFactor) so laptop screens on macOS and
Windows keep Chaoxing course lists and dual-sidebar exam layouts completely
visible with comfortable margins.
"""

from __future__ import annotations

import math
from typing import Any

VIEWPORT_PRESET_TARGETS: dict[str, float] = {
    "standard": 1420.0,   # 标准（默认）：课程完整 + 考试左右双控件与适度留白
    "compact": 1520.0,    # 紧凑：更高信息密度 / 更大左右余量
}

_PRESET_ALIASES: dict[str, str] = {
    "standard": "standard",
    "comfort": "standard",
    "compact": "compact",
    "spacious": "compact",
}

DEFAULT_VIEWPORT_PRESET = "standard"
DEFAULT_ZOOM_MODE = "auto"
DEFAULT_MANUAL_ZOOM_PERCENT = 100

MIN_AUTO_ZOOM = 0.58
MAX_AUTO_ZOOM = 1.00
MIN_MANUAL_ZOOM_PERCENT = 50
MAX_MANUAL_ZOOM_PERCENT = 150
ZOOM_STEP_PERCENT = 5


def normalize_viewport_config(cfg: dict[str, Any] | None) -> dict[str, Any]:
    """Normalize persisted desktop browser viewport/zoom config fields."""
    src = cfg if isinstance(cfg, dict) else {}
    mode = str(src.get("browser_zoom_mode") or DEFAULT_ZOOM_MODE).strip().lower()
    if mode not in ("auto", "manual"):
        mode = DEFAULT_ZOOM_MODE

    raw_preset = str(src.get("browser_viewport_preset") or DEFAULT_VIEWPORT_PRESET).strip().lower()
    preset = _PRESET_ALIASES.get(raw_preset, DEFAULT_VIEWPORT_PRESET)

    raw_pct = src.get("browser_zoom_percent", DEFAULT_MANUAL_ZOOM_PERCENT)
    try:
        pct = int(round(float(raw_pct)))
    except (TypeError, ValueError, OverflowError):
        pct = DEFAULT_MANUAL_ZOOM_PERCENT
    pct = max(MIN_MANUAL_ZOOM_PERCENT, min(MAX_MANUAL_ZOOM_PERCENT, pct))

    return {
        "browser_zoom_mode": mode,
        "browser_zoom_percent": pct,
        "browser_viewport_preset": preset,
    }


def compute_initial_window_frame(
    visible_w: float,
    visible_h: float,
    origin_x: float = 0.0,
    origin_y: float = 0.0,
) -> tuple[float, float, float, float]:
    """Compute a generous initial desktop window rect centered inside visible screen bounds.

    On laptop displays (<= 1680 logical width), fill almost the entire visible width
    so the Chaoxing pane gets maximum real pixels and needs minimal zoom reduction.
    """
    vw = max(960.0, float(visible_w or 1440.0))
    vh = max(620.0, float(visible_h or 900.0))

    if vw <= 1680.0:
        margin_x = 12.0 if vw <= 1360.0 else 18.0
        margin_y = 12.0 if vh <= 820.0 else 18.0
        win_w = min(vw, max(960.0, vw - margin_x))
        win_h = min(vh, max(620.0, vh - margin_y))
    else:
        win_w = min(vw, max(1560.0, vw * 0.90))
        win_h = min(vh, max(860.0, vh * 0.92))

    win_x = float(origin_x) + (vw - win_w) * 0.5
    win_y = float(origin_y) + (vh - win_h) * 0.5
    return (round(win_x, 1), round(win_y, 1), round(win_w, 1), round(win_h, 1))


def compute_pane_widths(
    total_logical_w: float,
    divider_logical_w: float = 1.0,
) -> dict[str, float]:
    """Compute balanced logical widths & drag constraints for left Chaoxing + right control panel.

    Prioritizes giving the left Chaoxing browser maximum real space on laptop screens
    while keeping the right HTML control panel crisp and uncramped.
    """
    total = max(640.0, float(total_logical_w or 1280.0))
    div = max(0.0, float(divider_logical_w or 0.0))

    if total <= 1600.0:
        target_right = max(336.0, min(360.0, round(total * 0.24)))
    else:
        target_right = max(360.0, min(396.0, round(total * 0.22)))

    if total < 1040.0:
        target_right = min(target_right, max(308.0, round(total * 0.34)))

    min_right = min(316.0, max(240.0, round(total * 0.32)))
    min_left = min(460.0, max(280.0, round(total - min_right - div - 20.0)))
    min_right = min(min_right, max(200.0, round(total - min_left - div)))

    max_left = max(min_left, total - min_right - div)
    left_w = max(min_left, min(max_left, total - target_right - div))
    right_w = max(min_right, total - left_w - div)

    return {
        "total_w": total,
        "divider_w": div,
        "left_w": round(left_w, 1),
        "right_w": round(right_w, 1),
        "min_left_w": round(min_left, 1),
        "min_right_w": round(min_right, 1),
        "max_left_w": round(max_left, 1),
    }


def compute_browser_zoom(
    left_logical_w: float,
    mode: str = DEFAULT_ZOOM_MODE,
    manual_percent: int = DEFAULT_MANUAL_ZOOM_PERCENT,
    preset: str = DEFAULT_VIEWPORT_PRESET,
    *,
    sidebar_collapsed: bool = False,
    supported: bool = True,
) -> dict[str, Any]:
    """Compute the exact WebView zoom factor and rich UI status payload."""
    norm = normalize_viewport_config(
        {
            "browser_zoom_mode": mode,
            "browser_zoom_percent": manual_percent,
            "browser_viewport_preset": preset,
        }
    )
    eff_mode = norm["browser_zoom_mode"]
    eff_manual_pct = norm["browser_zoom_percent"]
    eff_preset = norm["browser_viewport_preset"]
    target_css = VIEWPORT_PRESET_TARGETS[eff_preset]

    lw = max(0.0, float(left_logical_w or 0.0))
    if lw <= 1.0:
        auto_zoom = 1.0
    elif lw >= target_css:
        auto_zoom = MAX_AUTO_ZOOM
    else:
        # Floor to 0.01 so effective CSS width stays >= target_css whenever above MIN_AUTO_ZOOM
        raw = lw / target_css
        floored = math.floor(raw * 100.0 + 1e-9) / 100.0
        auto_zoom = max(MIN_AUTO_ZOOM, min(MAX_AUTO_ZOOM, floored))

    auto_pct = int(round(auto_zoom * 100.0))

    if eff_mode == "manual":
        zoom = round(eff_manual_pct / 100.0, 2)
        zoom_pct = eff_manual_pct
    else:
        zoom = round(auto_zoom, 2)
        zoom_pct = auto_pct

    effective_css = int(round(lw / zoom)) if lw > 1.0 and zoom > 0.0 else int(round(target_css))

    return {
        "supported": bool(supported),
        "mode": eff_mode,
        "preset": eff_preset,
        "target_css_width": int(round(target_css)),
        "left_logical_width": int(round(lw)),
        "zoom": zoom,
        "zoom_percent": zoom_pct,
        "auto_zoom_percent": auto_pct,
        "manual_percent": eff_manual_pct,
        "effective_css_width": effective_css,
        "sidebar_collapsed": bool(sidebar_collapsed),
    }


def step_manual_zoom_percent(current_percent: int, delta: int) -> int:
    """Adjust zoom percent by delta, snapping cleanly to multiples of ZOOM_STEP_PERCENT."""
    cur = max(MIN_MANUAL_ZOOM_PERCENT, min(MAX_MANUAL_ZOOM_PERCENT, int(round(current_percent))))
    if delta > 0:
        nxt = ((cur // ZOOM_STEP_PERCENT) + 1) * ZOOM_STEP_PERCENT if cur % ZOOM_STEP_PERCENT else cur + delta
    elif delta < 0:
        nxt = (cur // ZOOM_STEP_PERCENT) * ZOOM_STEP_PERCENT if cur % ZOOM_STEP_PERCENT else cur + delta
    else:
        nxt = cur
    return max(MIN_MANUAL_ZOOM_PERCENT, min(MAX_MANUAL_ZOOM_PERCENT, int(nxt)))
