"""Regression tests for onboarding UI tweaks and "thinking on by default" (方案 B) defaults."""
from __future__ import annotations

import json
import re
import unittest
from pathlib import Path
from unittest.mock import patch

from core import ai_engine
from core.config import DEFAULT_CONFIG

ROOT = Path(__file__).resolve().parents[1]
WEB_DIR = ROOT / "web"
OFF_VALUES = {"none", "off"}


def _effort_values(profile: dict) -> list[str]:
    return [str(e.get("value") or "") for e in (profile.get("efforts") or [])]


class ThinkingDefaultTests(unittest.TestCase):
    def test_api_models_default_to_thinking_enabled(self) -> None:
        cases = {
            "deepseek": ["deepseek-chat", "deepseek-flash", "deepseek-v4-pro"],
            "qwen": ["qwen-plus", "qwen3-max", "qwen-flash"],
            "zhipu": ["glm-4.5-flash", "glm-4.6", "glm-5"],
            "kimi": ["kimi-k2.5"],
            "minimax": ["MiniMax-M2.5", "MiniMax-M2.7"],
            "custom": ["deepseek-chat", "glm-4.5", "qwen3-max", "kimi-k2.5"],
        }
        for target, models in cases.items():
            for model in models:
                with self.subTest(target=target, model=model):
                    prof = ai_engine.get_api_model_thinking_profile(target, model)
                    self.assertTrue(prof["supported"], "模型应支持思考模式")
                    self.assertTrue(prof["configurable"], "开关型模型应可配置思考深度")
                    default = str(prof.get("default") or "").strip().lower()
                    self.assertNotIn(default, OFF_VALUES)
                    self.assertIn(default, _effort_values(prof))
                    # 方案 B：默认开启，但下拉中仍保留「关闭思考」选项
                    self.assertIn("none", _effort_values(prof))
                    self.assertIn("enabled", _effort_values(prof))

    def test_doubao_multi_level_default_is_enabled(self) -> None:
        for model in (
            "doubao-seed-1-6-flash-250615",
            "doubao-seed-1-6-250615",
            "doubao-seed-1-8-250828",
            "doubao-seed-2-0-260215",
        ):
            with self.subTest(model=model):
                prof = ai_engine.get_api_model_thinking_profile("doubao", model)
                self.assertTrue(prof["supported"])
                self.assertTrue(prof["configurable"])
                values = _effort_values(prof)
                self.assertIn("medium", values)
                default = str(prof.get("default") or "").strip().lower()
                self.assertNotIn(default, OFF_VALUES)
                self.assertIn(default, values)

    def test_custom_multi_level_defaults_are_enabled(self) -> None:
        for model in ("gpt-5", "gpt-5.2", "o3", "o3-mini", "o1", "o4-mini"):
            with self.subTest(model=model):
                prof = ai_engine.get_api_model_thinking_profile("custom", model)
                self.assertTrue(prof["supported"])
                self.assertTrue(prof["configurable"])
                values = _effort_values(prof)
                self.assertGreaterEqual(len(values), 2)
                default = str(prof.get("default") or "").strip().lower()
                self.assertNotIn(default, OFF_VALUES)
                self.assertIn(default, values)

    def test_fixed_thinking_models_stay_fixed_on(self) -> None:
        for target, model in (
            ("deepseek", "deepseek-reasoner"),
            ("qwen", "qwq-plus"),
            ("zhipu", "glm-z1-flash"),
            ("kimi", "kimi-k2-thinking"),
            ("doubao", "doubao-seed-1-6-thinking-250615"),
        ):
            with self.subTest(target=target, model=model):
                prof = ai_engine.get_api_model_thinking_profile(target, model)
                self.assertTrue(prof["supported"])
                self.assertFalse(prof["configurable"])
                self.assertTrue(prof.get("fixed_label"))

    def test_probed_toggle_profile_defaults_to_enabled(self) -> None:
        no_reason = json.dumps({"choices": [{"message": {"content": "Hi"}}]})
        with_reason = json.dumps({"choices": [{"message": {"content": "", "reasoning_content": "hmm"}}]})
        with patch.object(
            ai_engine,
            "_raw_probe_chat",
            side_effect=[(200, no_reason), (200, with_reason)],
        ):
            prof = ai_engine.probe_api_model_thinking_profile(
                "qwen", "qwen-plus", {"qwen_api_key": "sk-test"}, force_refresh=True
            )
        self.assertTrue(prof["probed"])
        self.assertTrue(prof["configurable"])
        self.assertEqual(_effort_values(prof), ["none", "enabled"])
        self.assertEqual(prof["default"], "enabled")

    def test_provider_status_supports_force_refresh(self) -> None:
        seen: dict[str, bool] = {}

        def fake_probe(target, model_id, config, raw_item=None, force_refresh=False, timeout_sec=10):
            seen["force_refresh"] = force_refresh
            return ai_engine._profile_toggle("enabled", probed=True, source="probe")

        fake_models = ["deepseek-chat", "deepseek-flash"]
        with (
            patch.object(
                ai_engine,
                "_fetch_openai_api_models_with_profiles",
                return_value=(fake_models, False, {}),
            ),
            patch.object(ai_engine, "probe_api_model_thinking_profile", side_effect=fake_probe),
        ):
            res = ai_engine.check_api_provider_status(
                "deepseek",
                {"deepseek_api_key": "sk-test", "deepseek_model": "deepseek-chat"},
                force_refresh=True,
            )
        self.assertTrue(res["ok"])
        self.assertEqual(res["models"], fake_models)
        self.assertTrue(seen.get("force_refresh"))
        prof = res["model_profiles"]["deepseek-chat"]
        self.assertNotIn(str(prof.get("default") or "").lower(), OFF_VALUES)

    def test_minimax_multi_level_default_is_enabled(self) -> None:
        for model in ("MiniMax-M3", "MiniMax-M3.1-Flash", "MiniMax-M4", "MiniMax-M4-Highspeed"):
            with self.subTest(model=model):
                prof = ai_engine.get_api_model_thinking_profile("minimax", model)
                self.assertTrue(prof["supported"])
                self.assertTrue(prof["configurable"])
                values = _effort_values(prof)
                self.assertEqual(values, ["low", "medium", "high", "xhigh", "max"])
                default = str(prof.get("default") or "").strip().lower()
                self.assertNotIn(default, OFF_VALUES)
                self.assertIn(default, values)

    def test_default_config_efforts_are_not_disabled(self) -> None:
        effort_keys = [k for k in DEFAULT_CONFIG if k.endswith("_reasoning_effort")]
        self.assertIn("custom_reasoning_effort", effort_keys)
        self.assertIn("minimax_reasoning_effort", effort_keys)
        self.assertGreaterEqual(len(effort_keys), 7)
        for key in effort_keys:
            with self.subTest(key=key):
                self.assertIn(key, DEFAULT_CONFIG)
                val = str(DEFAULT_CONFIG[key] or "").strip().lower()
                self.assertTrue(val, f"{key} 不应为空")
                self.assertNotIn(val, OFF_VALUES)


class OnboardingUiTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.index_html = (WEB_DIR / "index.html").read_text(encoding="utf-8")
        cls.app_js = (WEB_DIR / "app.js").read_text(encoding="utf-8")
        cls.styles_css = (WEB_DIR / "styles.css").read_text(encoding="utf-8")

    def test_second_feature_card_has_no_highlight(self) -> None:
        match = re.search(
            r'<div\s+class="(?P<cls>[^"]*)"[^>]*>\s*<div class="ob-feature-badge">02</div>',
            self.index_html,
        )
        self.assertIsNotNone(match, "未找到第 2 项引导卡片（02 接入主流大模型）")
        self.assertNotIn("ob-feature-highlight", match.group("cls"))
        self.assertNotIn("ob-feature-highlight", self.index_html)
        self.assertIn("接入 DeepSeek、ChatGPT 等主流大模型", self.index_html)

        # 01 / 02 / 03 三张卡片的 class 完全一致
        classes = re.findall(
            r'<div\s+class="([^"]*)"[^>]*>\s*<div class="ob-feature-badge">0[123]</div>',
            self.index_html,
        )
        self.assertEqual(len(classes), 3)
        self.assertEqual(len(set(classes)), 1)

    def test_model_smartness_highlight_kept_and_visible(self) -> None:
        self.assertIn("<strong>模型越聪明，题目正确率越高</strong>", self.index_html)
        rule = re.search(r"\.ob-feature-desc strong\s*\{[^}]*\}", self.styles_css)
        self.assertIsNotNone(rule)
        self.assertRegex(rule.group(0), r"color:\s*var\(--text-accent\)")

    def test_inline_save_button_next_to_remark(self) -> None:
        self.assertIn('id="btnObSaveAccInline"', self.index_html)
        self.assertIn("保存并继续", self.index_html)

    def test_minimax_card_and_region_select_present(self) -> None:
        self.assertIn('id="aiCardMinimax"', self.index_html)
        self.assertIn('id="cfgMinimaxRegion"', self.index_html)
        self.assertIn('value="cn"', self.index_html)
        self.assertIn('value="intl"', self.index_html)
        self.assertIn("api.minimaxi.com", self.index_html)
        self.assertIn("api.minimax.io", self.index_html)
        self.assertIn('regionField: "minimax_region"', self.app_js)
        self.assertIn('regionEl: "cfgMinimaxRegion"', self.app_js)
        remark_row = re.search(
            r'<div class="ob-remark-row flex-1">\s*<input id="obAccRemark"[^>]*>\s*'
            r'<button[^>]*id="btnObSaveAccInline"[^>]*>',
            self.index_html,
        )
        self.assertIsNotNone(remark_row, "备注输入框与「保存并继续」按钮应位于同一横向容器")
        self.assertIn('id="obStageAccount"', self.index_html)
        self.assertRegex(self.styles_css, r"\.ob-remark-row\s*\{[^}]*display:\s*flex")
        self.assertRegex(self.styles_css, r"\.ob-remark-save-btn\s*\{[^}]*white-space:\s*nowrap")
        self.assertRegex(self.app_js, r"\$\(\"btnObSaveAccInline\"\)\?\.addEventListener\(\"click\", handleOnboardingNext\)")

    def test_frontend_thinking_defaults_are_enabled(self) -> None:
        self.assertNotIn('toggle("none")', self.app_js)
        self.assertIn('const toggle = (def = "enabled")', self.app_js)
        self.assertIn("pickDefaultLevel(levels, def)", self.app_js)
        self.assertIn("refreshCliModels(target, { silent: true })", self.app_js)


if __name__ == "__main__":
    unittest.main()
