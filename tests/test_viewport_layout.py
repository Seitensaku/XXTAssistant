"""Unit & integration tests for cross-platform desktop viewport layout and adaptive zoom."""
from __future__ import annotations

import http.client
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from core import config
from core.bridge import NullBrowserBridge, PipelineController
from core.server import NeoAppServer
from desktop.viewport_layout import (
    DEFAULT_VIEWPORT_PRESET,
    MIN_AUTO_ZOOM,
    VIEWPORT_PRESET_TARGETS,
    compute_browser_zoom,
    compute_initial_window_frame,
    compute_pane_widths,
    normalize_viewport_config,
    step_manual_zoom_percent,
)


class ViewportLayoutMathTests(unittest.TestCase):
    def test_laptop_screens_mac_and_windows_achieve_comfortable_exam_css_width(self):
        # Typical laptop logical screen widths (MacBook 13/14/16 + Windows 1080p/2.5K @ 125%-200% DPI)
        laptop_scenarios = [
            ("MacBook 1280x800", 1280.0, 800.0, 1.0),
            ("MacBook Air 1440x900", 1440.0, 900.0, 1.0),
            ("MacBook Air M2/M3 1470x859", 1470.0, 859.0, 1.0),
            ("MacBook Pro 14 1512x945", 1512.0, 945.0, 1.0),
            ("Win 1080p@150% / 2.5K@200% (1280)", 1280.0, 720.0, 6.0),
            ("Win 2.5K@175% (1463)", 1463.0, 880.0, 6.0),
            ("Win 1080p@125% (1536)", 1536.0, 824.0, 6.0),
        ]
        target = VIEWPORT_PRESET_TARGETS["standard"]
        for name, sw, sh, div in laptop_scenarios:
            with self.subTest(name=name):
                _, _, win_w, _ = compute_initial_window_frame(sw, sh)
                # Windows maximizes to sw; macOS opens near-full visible frame
                total_w = sw if div >= 6.0 else win_w
                panes = compute_pane_widths(total_w, divider_logical_w=div)
                self.assertGreaterEqual(panes["right_w"], 316.0)
                self.assertLessEqual(panes["right_w"], 370.0)

                vp = compute_browser_zoom(panes["left_w"], mode="auto", preset="standard")
                self.assertGreaterEqual(vp["effective_css_width"], int(target))
                self.assertGreaterEqual(vp["zoom"], MIN_AUTO_ZOOM)
                self.assertLessEqual(vp["zoom"], 1.0)

    def test_large_desktop_monitor_stays_at_100_percent(self):
        panes = compute_pane_widths(1920.0, divider_logical_w=6.0)
        self.assertGreaterEqual(panes["left_w"], 1500.0)
        vp = compute_browser_zoom(panes["left_w"], mode="auto", preset="standard")
        self.assertEqual(vp["zoom"], 1.0)
        self.assertEqual(vp["zoom_percent"], 100)

    def test_presets_and_manual_zoom_clamping(self):
        std = compute_browser_zoom(1090.0, mode="auto", preset="standard")
        cmp_vp = compute_browser_zoom(1090.0, mode="auto", preset="compact")
        self.assertGreater(std["zoom"], cmp_vp["zoom"])
        # Legacy aliases map seamlessly
        self.assertEqual(compute_browser_zoom(1090.0, mode="auto", preset="comfort")["preset"], "standard")
        self.assertEqual(compute_browser_zoom(1090.0, mode="auto", preset="spacious")["preset"], "compact")

        man_lo = compute_browser_zoom(1090.0, mode="manual", manual_percent=10)
        man_hi = compute_browser_zoom(1090.0, mode="manual", manual_percent=300)
        self.assertEqual(man_lo["zoom_percent"], 50)
        self.assertEqual(man_hi["zoom_percent"], 150)

    def test_step_manual_zoom_snaps_to_5_percent(self):
        self.assertEqual(step_manual_zoom_percent(77, 5), 80)
        self.assertEqual(step_manual_zoom_percent(77, -5), 75)
        self.assertEqual(step_manual_zoom_percent(80, 5), 85)
        self.assertEqual(step_manual_zoom_percent(50, -5), 50)
        self.assertEqual(step_manual_zoom_percent(150, 5), 150)

    def test_normalize_viewport_config_handles_invalid_inputs(self):
        norm = normalize_viewport_config(
            {"browser_zoom_mode": "invalid", "browser_zoom_percent": "bad", "browser_viewport_preset": "huge"}
        )
        self.assertEqual(norm["browser_zoom_mode"], "auto")
        self.assertEqual(norm["browser_zoom_percent"], 100)
        self.assertEqual(norm["browser_viewport_preset"], DEFAULT_VIEWPORT_PRESET)


class DummyDesktopBridge(NullBrowserBridge):
    platform_name = "macos_wkwebview"

    def __init__(self) -> None:
        self.left_w = 1090.0
        self.sidebar_collapsed = False
        self.state = compute_browser_zoom(self.left_w, supported=True)

    def get_viewport_state(self):
        return dict(self.state)

    def apply_viewport_settings(self, cfg=None):
        norm = normalize_viewport_config(cfg)
        self.state = compute_browser_zoom(
            1440.0 if self.sidebar_collapsed else self.left_w,
            mode=norm["browser_zoom_mode"],
            manual_percent=norm["browser_zoom_percent"],
            preset=norm["browser_viewport_preset"],
            sidebar_collapsed=self.sidebar_collapsed,
            supported=True,
        )
        return dict(self.state)

    def set_sidebar_collapsed(self, collapsed: bool):
        self.sidebar_collapsed = bool(collapsed)
        return self.apply_viewport_settings(config.load_config())


class ViewportApiTests(unittest.TestCase):
    def setUp(self):
        self._td = tempfile.TemporaryDirectory(prefix="xxt-viewport-api-")
        self._cfg_file = Path(self._td.name) / "config.json"
        self._cfg_patch = patch.object(config, "CONFIG_FILE", self._cfg_file)
        self._cfg_patch.start()
        self._cfg_file.write_text(
            json.dumps({**config.DEFAULT_CONFIG, "onboarding_completed": True}),
            encoding="utf-8",
        )

    def tearDown(self):
        self._cfg_patch.stop()
        self._td.cleanup()

    def _req(self, port: int, path: str, body=None):
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        try:
            hdrs = {"Content-Type": "application/json"} if body is not None else {}
            conn.request(
                "POST" if body is not None else "GET",
                path,
                json.dumps(body) if body is not None else None,
                hdrs,
            )
            resp = conn.getresponse()
            return resp.status, json.loads(resp.read().decode("utf-8"))
        finally:
            conn.close()

    def test_desktop_viewport_api_roundtrip_and_sidebar_collapse(self):
        bridge = DummyDesktopBridge()
        controller = PipelineController(bridge)
        server = NeoAppServer(controller)
        server.start()
        try:
            status, boot = self._req(server.port, "/api/bootstrap")
            self.assertEqual(status, 200)
            self.assertTrue(boot["viewport_state"]["supported"])
            self.assertEqual(boot["viewport_state"]["mode"], "auto")
            self.assertEqual(boot["viewport_state"]["preset"], "standard")

            # Switch preset to compact (1520px)
            status, res = self._req(server.port, "/api/browser/viewport", {"mode": "auto", "preset": "compact"})
            self.assertEqual(status, 200)
            self.assertEqual(res["config"]["browser_viewport_preset"], "compact")
            self.assertEqual(res["viewport"]["target_css_width"], 1520)

            # Manual step zoom
            status, res = self._req(server.port, "/api/browser/viewport", {"step": 5})
            self.assertEqual(status, 200)
            self.assertEqual(res["config"]["browser_zoom_mode"], "manual")
            self.assertEqual(res["viewport"]["zoom_percent"], 75)

            # Reset to auto
            status, res = self._req(server.port, "/api/browser/viewport", {"step": "reset"})
            self.assertEqual(status, 200)
            self.assertEqual(res["config"]["browser_zoom_mode"], "auto")

            # Collapse sidebar widens left pane and raises auto zoom
            zoom_before = res["viewport"]["zoom_percent"]
            status, res2 = self._req(server.port, "/api/browser/viewport", {"sidebar_collapsed": True})
            self.assertEqual(status, 200)
            self.assertTrue(res2["viewport"]["sidebar_collapsed"])
            self.assertGreater(res2["viewport"]["zoom_percent"], zoom_before)
        finally:
            server.stop()

    def test_android_or_non_desktop_bridge_reports_viewport_unsupported(self):
        bridge = NullBrowserBridge()
        bridge.platform_name = "android_webview"
        controller = PipelineController(bridge)
        server = NeoAppServer(controller)
        server.start()
        try:
            status, boot = self._req(server.port, "/api/bootstrap")
            self.assertEqual(status, 200)
            self.assertFalse(boot["viewport_state"]["supported"])
        finally:
            server.stop()

    def test_narrow_panel_css_does_not_add_double_padding_to_ai_cards(self):
        css = (Path(__file__).resolve().parent.parent / "web" / "styles.css").read_text(encoding="utf-8")
        idx = css.find("@media (max-width: 365px)")
        self.assertGreater(idx, 0)
        narrow_block = css[idx : idx + 900]
        self.assertIn(".card:not(.ai-card)", narrow_block)
        self.assertIn(".card.ai-card", narrow_block)

    def test_sidebar_toggle_buttons_have_unified_dimensions_crisp_font_and_animation(self):
        root = Path(__file__).resolve().parent.parent
        appearance_css = (root / "web" / "appearance.css").read_text(encoding="utf-8")
        macos_css = (root / "web" / "macos.css").read_text(encoding="utf-8")
        win_shell = (root / "desktop" / "webview2_shell.py").read_text(encoding="utf-8")
        mac_shell = (root / "desktop" / "macos_shell.py").read_text(encoding="utf-8")

        for css_text in (appearance_css, macos_css):
            self.assertIn("width: 92px;", css_text)
            self.assertIn("height: 28px;", css_text)

        self.assertIn("btn_expand_sidebar = make_nav_btn(\"展开助手\", 620, w=92, pill=True, sidebar_icon=True)", win_shell)
        self.assertIn("exp_w = px(92, sc)", win_shell)
        self.assertIn("exp_h = px(28, sc)", win_shell)
        self.assertIn("TextRenderingHint.ClearTypeGridFit", win_shell)
        self.assertIn("GraphicsUnit.Pixel", win_shell)
        self.assertIn("SIDEBAR_ANIM_DURATION_S", win_shell)
        self.assertIn("on_sidebar_anim_tick", win_shell)

        self.assertIn("EXPAND_BTN_W = 92.0", mac_shell)
        self.assertIn("SIDEBAR_ANIM_DURATION_S", mac_shell)
        self.assertIn("onSidebarAnimTick_", mac_shell)

    def test_share_app_button_desktop_clipboard_and_android_native_share(self):
        root = Path(__file__).resolve().parent.parent
        html = (root / "web" / "index.html").read_text(encoding="utf-8")
        js = (root / "web" / "app.js").read_text(encoding="utf-8")
        slots = (
            root / "mobile" / "android" / "app" / "src" / "main" / "java"
            / "com" / "xxtcracked" / "neo" / "ui" / "components" / "WorkspaceWebViewSlots.kt"
        ).read_text(encoding="utf-8")
        injector = (
            root / "mobile" / "android" / "app" / "src" / "main" / "java"
            / "com" / "xxtcracked" / "neo" / "ui" / "theme" / "Material3WebInjector.kt"
        ).read_text(encoding="utf-8")

        self.assertIn(">重看教程<", html)
        self.assertIn('id="btnShareApp"', html)
        self.assertIn('id="btnAboutApp"', html)
        self.assertIn("分享XXT助手", html)
        self.assertIn("关于XXT助手", html)
        self.assertIn('class="settings-footer-divider desktop-only"', html)
        self.assertIn('id="modalAboutApp"', html)
        self.assertIn("https://github.com/Seitensaku/XXTAssistant/issues", html)
        self.assertIn("https://xxt.reistone.top/", js)
        self.assertIn("window.__neoOpenAboutModal", js)
        self.assertIn('addJavascriptInterface', slots)
        self.assertIn('"AndroidShareBridge"', slots)
        self.assertIn("Intent.ACTION_SEND", slots)
        self.assertIn("Intent.createChooser", slots)
        self.assertIn("fun openExternalUrl", slots)
        self.assertIn("fun getAppVersion", slots)
        self.assertIn("__neo_android_share_app_btn", injector)
        self.assertIn("__neo_android_about_app_btn", injector)
        self.assertIn("neo-settings-footer-divider", injector)
        self.assertIn("window.AndroidShareBridge", injector)
        self.assertIn("https://xxt.reistone.top/", injector)

    def test_about_endpoint_returns_version_and_plugins(self):
        bridge = DummyDesktopBridge()
        controller = PipelineController(bridge)
        server = NeoAppServer(controller)
        server.start()
        try:
            with patch("core.server.get_installed_cli_versions", return_value=[{"id": "agy", "name": "Antigravity (agy)", "version": "v1.2.3"}]):
                status, res = self._req(server.port, "/api/app/about")
            self.assertEqual(status, 200)
            self.assertTrue(res["ok"])
            self.assertTrue(res["app_version"])
            self.assertEqual(res["plugins"][0]["version"], "v1.2.3")
        finally:
            server.stop()


if __name__ == "__main__":
    unittest.main()
