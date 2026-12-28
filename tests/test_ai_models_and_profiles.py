"""Tests for language-model filtering, real thinking profiles, Claude CLI discovery, and exam AI status API."""
from __future__ import annotations

import http.client
import json
import logging
import os
import tempfile
import unittest
from unittest.mock import patch

_sandbox = tempfile.TemporaryDirectory(prefix="xxt-ai-profiles-tests-")
_previous_user_root = os.environ.get("XXTCRACKED_USER_ROOT")
os.environ["XXTCRACKED_USER_ROOT"] = _sandbox.name

from core import ai_engine, config  # noqa: E402
from core.bridge import NullBrowserBridge, PipelineController  # noqa: E402
from core.server import NeoAppServer, set_exam_bridge_token  # noqa: E402


def tearDownModule() -> None:
    set_exam_bridge_token(None)
    if _previous_user_root is None:
        os.environ.pop("XXTCRACKED_USER_ROOT", None)
    else:
        os.environ["XXTCRACKED_USER_ROOT"] = _previous_user_root


class LanguageModelFilteringTests(unittest.TestCase):
    def test_filters_non_language_models_and_keeps_chat_and_vision_llms(self) -> None:
        raw_items = [
            {"id": "qwen-plus"},
            {"id": "qwen3-vl-plus"},
            {"id": "qwen-image-edit"},
            {"id": "qwen-tts-realtime"},
            {"id": "qwen-mt-turbo"},
            {"id": "qwen-ocr-latest"},
            {"id": "text-embedding-v4"},
            {"id": "gte-rerank"},
            {"id": "wan2.1-t2v-turbo"},
            {"id": "cosyvoice-v2"},
            {"id": "doubao-seed-1-6-flash-250615"},
            {"id": "doubao-seedream-3-0-t2i"},
            {"id": "doubao-seedance-1-0-pro"},
            {"id": "doubao-1-5-vision-pro-32k-250115"},
            {"id": "kimi-k2.5"},
            {"id": "moonshot-v1-8k-vision-preview"},
            {"id": "glm-4.5-flash"},
            {"id": "glm-4-voice"},
            {"id": "cogview-4"},
            {"id": "cogvideox-2"},
            {"id": "babbage-002"},
            {"id": "ada"},
            {"id": "my-custom-embed-meta", "type": "embedding"},
            {"id": "my-custom-img-meta", "output_modalities": ["image"]},
            {"id": "my-custom-chat-meta", "output_modalities": ["text"]},
        ]
        filtered = ai_engine._filter_language_models("qwen", raw_items)
        ids = {item["id"] for item in filtered}

        for expected_keep in (
            "qwen-plus",
            "qwen3-vl-plus",
            "doubao-seed-1-6-flash-250615",
            "doubao-1-5-vision-pro-32k-250115",
            "kimi-k2.5",
            "moonshot-v1-8k-vision-preview",
            "glm-4.5-flash",
            "my-custom-chat-meta",
        ):
            self.assertIn(expected_keep, ids)

        for expected_drop in (
            "qwen-image-edit",
            "qwen-tts-realtime",
            "qwen-mt-turbo",
            "qwen-ocr-latest",
            "text-embedding-v4",
            "gte-rerank",
            "wan2.1-t2v-turbo",
            "cosyvoice-v2",
            "doubao-seedream-3-0-t2i",
            "doubao-seedance-1-0-pro",
            "glm-4-voice",
            "cogview-4",
            "cogvideox-2",
            "babbage-002",
            "ada",
            "my-custom-embed-meta",
            "my-custom-img-meta",
        ):
            self.assertNotIn(expected_drop, ids)


class ThinkingProfileTests(unittest.TestCase):
    def test_real_documented_profiles_never_fabricate(self) -> None:
        ds_chat = ai_engine.get_api_model_thinking_profile("deepseek", "deepseek-chat")
        self.assertTrue(ds_chat["configurable"])
        self.assertEqual([e["value"] for e in ds_chat["efforts"]], ["none", "enabled"])

        ds_reasoner = ai_engine.get_api_model_thinking_profile("deepseek", "deepseek-reasoner")
        self.assertTrue(ds_reasoner["supported"])
        self.assertFalse(ds_reasoner["configurable"])
        self.assertEqual(ds_reasoner["efforts"], [])

        kimi_old = ai_engine.get_api_model_thinking_profile("kimi", "moonshot-v1-8k-vision-preview")
        self.assertFalse(kimi_old["supported"])
        self.assertFalse(kimi_old["configurable"])
        self.assertEqual(kimi_old["efforts"], [])

        kimi_k25 = ai_engine.get_api_model_thinking_profile("kimi", "kimi-k2.5")
        self.assertTrue(kimi_k25["configurable"])
        self.assertEqual([e["value"] for e in kimi_k25["efforts"]], ["none", "enabled"])

        doubao_seed = ai_engine.get_api_model_thinking_profile("doubao", "doubao-seed-1-6-flash-250615")
        self.assertTrue(doubao_seed["configurable"])
        self.assertEqual([e["value"] for e in doubao_seed["efforts"]], ["minimal", "low", "medium", "high"])

        glm_old = ai_engine.get_api_model_thinking_profile("zhipu", "glm-4-flash")
        self.assertFalse(glm_old["supported"])
        self.assertEqual(glm_old["efforts"], [])

        qwen_qwq = ai_engine.get_api_model_thinking_profile("qwen", "qwq-plus")
        self.assertTrue(qwen_qwq["supported"])
        self.assertFalse(qwen_qwq["configurable"])

        custom_o3 = ai_engine.get_api_model_thinking_profile("custom", "o3-mini")
        self.assertEqual([e["value"] for e in custom_o3["efforts"]], ["low", "medium", "high"])

        custom_meta_none = ai_engine.get_api_model_thinking_profile(
            "custom", "some-model", {"supported_parameters": ["temperature", "max_tokens"]}
        )
        self.assertFalse(custom_meta_none["supported"])


class ClaudeCatalogDiscoveryTests(unittest.TestCase):
    def test_parse_claude_control_response_honors_supported_effort_levels(self) -> None:
        raw = json.dumps(
            {
                "type": "control_response",
                "request_id": "neo_init",
                "response": {
                    "subtype": "success",
                    "response": {
                        "models": [
                            {
                                "value": "claude-sonnet-4-6",
                                "displayName": "Sonnet 4.6",
                                "supportsEffort": True,
                                "supportedEffortLevels": ["low", "medium", "high"],
                            },
                            {
                                "value": "claude-haiku-4-5",
                                "displayName": "Haiku 4.5",
                                "supportsEffort": False,
                                "supportedEffortLevels": ["low"],
                            },
                        ]
                    },
                },
            }
        )
        parsed = config.parse_claude_models_payload(raw)
        self.assertEqual(len(parsed), 2)
        self.assertEqual(parsed[0]["id"], "claude-sonnet-4-6")
        self.assertEqual(parsed[0]["efforts"], ["low", "medium", "high"])
        self.assertEqual(parsed[1]["id"], "claude-haiku-4-5")
        self.assertEqual(parsed[1]["efforts"], [])

    def test_presets_hide_cli_models_when_not_logged_in(self) -> None:
        presets = config.get_presets_payload(
            cli_auth_hints={
                "agy": {"logged_in": False},
                "codex": {"logged_in": False},
                "claude": {"logged_in": False},
            }
        )
        self.assertEqual(presets["agy_order"], [])
        self.assertEqual(presets["agy_groups"], {})
        self.assertEqual(presets["codex_models"], [])
        self.assertEqual(presets["claude_models"], [])


class ExamOverlayAiStatusRouteTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.controller = PipelineController(NullBrowserBridge())
        cls.server = NeoAppServer(cls.controller)
        cls.server.start()

    @classmethod
    def tearDownClass(cls) -> None:
        cls.server.stop()

    def _get(self, path: str, token: str = "") -> tuple[int, dict]:
        conn = http.client.HTTPConnection("127.0.0.1", self.server.port, timeout=10)
        try:
            headers = {"Authorization": f"Bearer {token}"} if token else {}
            conn.request("GET", path, headers=headers)
            resp = conn.getresponse()
            return resp.status, json.loads(resp.read())
        finally:
            conn.close()

    def test_ai_status_requires_bearer_token_and_reports_unconfigured_api(self) -> None:
        set_exam_bridge_token("secret-test-token")
        status_401, body_401 = self._get("/api/exam_overlay/ai_status")
        self.assertEqual(status_401, 401)
        self.assertFalse(body_401.get("ok"))

        with patch(
            "core.server.load_config",
            return_value={
                "ai_provider": "DeepSeek API",
                "deepseek_api_key": "",
                "deepseek_model": "deepseek-chat",
                "deepseek_reasoning_effort": "enabled",
            },
        ):
            status_200, body_200 = self._get("/api/exam_overlay/ai_status", token="secret-test-token")
        self.assertEqual(status_200, 200)
        self.assertTrue(body_200["ok"])
        self.assertFalse(body_200["engine_ok"])
        self.assertEqual(body_200["provider"], "DeepSeek API")
        self.assertEqual(body_200["effort_label"], "开启思考")
        self.assertIn("未配置", body_200["status_text"])

    def test_ai_status_reports_healthy_cli(self) -> None:
        set_exam_bridge_token("secret-test-token")
        with (
            patch(
                "core.server.load_config",
                return_value={
                    "ai_provider": "Codex (ChatGPT)",
                    "codex_model": "gpt-5.4",
                    "codex_effort": "high",
                },
            ),
            patch(
                "core.cli_manager.check_cli_status",
                return_value={"ok": True, "message": "已登录授权"},
            ),
        ):
            status_200, body_200 = self._get("/api/exam_overlay/ai_status", token="secret-test-token")
        self.assertEqual(status_200, 200)
        self.assertTrue(body_200["ok"])
        self.assertTrue(body_200["engine_ok"])
        self.assertEqual(body_200["provider"], "Codex (ChatGPT)")
        self.assertEqual(body_200["effort_label"], "高 (High)")
        self.assertIn("正常", body_200["status_text"])

    def test_ai_status_timeout_uses_local_credential_fallback_only_when_logged_in(self) -> None:
        ai_engine.clear_all_ai_engine_session_health()
        with (
            patch(
                "core.cli_manager.get_local_cli_auth_hint",
                return_value={"logged_in": True, "message": "本地凭据"},
            ),
            patch(
                "core.cli_manager.check_cli_status",
                return_value={
                    "ok": False,
                    "installed": True,
                    "timed_out": True,
                    "message": "[APK原生库] 检测超时，请检查网络后重新检测",
                },
            ),
        ):
            res_ok = ai_engine.get_active_ai_engine_status(
                {"ai_provider": "Antigravity (Gemini)", "agy_model": "gemini-4-neon-low", "agy_effort": "low"}
            )
        self.assertTrue(res_ok["engine_ok"])
        self.assertIn("本地凭据就绪", res_ok["status_text"])

        ai_engine.clear_all_ai_engine_session_health()
        with (
            patch(
                "core.cli_manager.get_local_cli_auth_hint",
                return_value={"logged_in": False, "message": ""},
            ),
            patch(
                "core.cli_manager.check_cli_status",
                return_value={
                    "ok": False,
                    "installed": True,
                    "timed_out": True,
                    "message": "[APK原生库] 检测超时，请检查网络后重新检测",
                },
            ),
        ):
            res_err = ai_engine.get_active_ai_engine_status(
                {"ai_provider": "Antigravity (Gemini)", "agy_model": "gemini-4-neon-low", "agy_effort": "low"}
            )
        self.assertFalse(res_err["engine_ok"])
        self.assertIn("检测超时", res_err["status_text"])


class AgyBackgroundDaemonTests(unittest.TestCase):
    def test_daemon_reuses_single_process_and_stops_on_provider_switch(self) -> None:
        import io
        import queue
        import threading
        from core import cli_manager

        class _FakeStdin:
            def __init__(self, q: queue.Queue) -> None:
                self._q = q
                self.closed = False
                self.messages: list[dict] = []

            def write(self, data: str) -> int:
                for line in data.splitlines():
                    if line.strip():
                        msg = json.loads(line)
                        self.messages.append(msg)
                        self._q.put(
                            json.dumps(
                                {
                                    "event": "result",
                                    "result": {
                                        "status": "SUCCESS",
                                        "response": f"ECHO:{msg['message']['content']}",
                                    },
                                }
                            )
                            + "\n"
                        )
                return len(data)

            def flush(self) -> None:
                pass

            def close(self) -> None:
                self.closed = True
                self._q.put(None)

        class _FakeStdout:
            def __init__(self, q: queue.Queue) -> None:
                self._q = q

            def readline(self) -> str:
                item = self._q.get()
                return "" if item is None else item

        class _FakeProc:
            def __init__(self) -> None:
                self._q: queue.Queue = queue.Queue()
                self._q.put(json.dumps({"event": "init", "conversation_id": "conv-1"}) + "\n")
                self.stdin = _FakeStdin(self._q)
                self.stdout = _FakeStdout(self._q)
                self.stderr = io.StringIO("")
                self.terminated = False

            def poll(self):
                return 0 if self.terminated else None

            def terminate(self) -> None:
                self.terminated = True
                self._q.put(None)

            def wait(self, timeout: float | None = None) -> int:
                return 0

            def kill(self) -> None:
                self.terminated = True
                self._q.put(None)

        spawned: list[_FakeProc] = []

        def fake_popen(*args, **kwargs):
            p = _FakeProc()
            spawned.append(p)
            return p

        daemon = cli_manager.AgyBackgroundDaemon()
        cfg_agy = {"ai_provider": "Antigravity (Gemini)", "agy_model": "gemini-4-neon-low", "agy_effort": "low"}
        with (
            patch.object(cli_manager, "get_local_cli_auth_hint", return_value={"logged_in": True}),
            patch.object(cli_manager, "resolve_cli_binary", return_value="agy-fake"),
            patch.object(cli_manager.subprocess, "Popen", side_effect=fake_popen),
        ):
            r1 = daemon.send_prompt("hello-1", cfg_agy, timeout=5)
            r2 = daemon.send_prompt("hello-2", cfg_agy, timeout=5)
            self.assertEqual(r1, "ECHO:hello-1")
            self.assertEqual(r2, "ECHO:hello-2")
            self.assertEqual(len(spawned), 1)
            self.assertEqual(daemon.get_state()["status"], "ready")
            self.assertEqual(spawned[0].stdin.messages[0]["event"], "user")

            # Switching provider terminates the background daemon cleanly
            daemon.sync_with_config({"ai_provider": "DeepSeek API"})
            self.assertTrue(spawned[0].terminated)
            self.assertEqual(daemon.get_state()["status"], "idle")


class ThinkingEffortProbeTests(unittest.TestCase):
    def setUp(self) -> None:
        ai_engine._API_PROFILE_CACHE_MEM = {}
        if ai_engine.API_THINKING_PROFILES_CACHE_FILE.exists():
            ai_engine.API_THINKING_PROFILES_CACHE_FILE.unlink()

    def test_parse_reasoning_effort_error_formats(self) -> None:
        ds_422 = json.dumps(
            {
                "error": {
                    "message": (
                        "Failed to deserialize the JSON body into the target type: "
                        "reasoning_effort: unknown variant `__neo_probe__`, expected one of "
                        "`none`, `minimal`, `low`, `medium`, `high`, `xhigh`, `ultra`, `max` "
                        "at line 1 column 128 (request_id: abc)"
                    ),
                    "type": "invalid_request_error",
                }
            }
        )
        self.assertEqual(
            ai_engine._parse_reasoning_effort_error(ds_422),
            ["none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra"],
        )

        qwen_ds = json.dumps(
            {
                "error": {
                    "message": "'reasoning_effort' must be one of: 'none', 'minimal', 'low', 'medium', 'high', 'xhigh', 'max', 'ultra'"
                }
            }
        )
        self.assertEqual(
            ai_engine._parse_reasoning_effort_error(qwen_ds),
            ["none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra"],
        )

        # Deduplicates off when none is also present
        qwen4_max = json.dumps(
            {
                "error": {
                    "message": "'reasoning_effort' must be one of: 'none', 'off', 'minimal', 'low', 'medium', 'high', 'xhigh', 'max'"
                }
            }
        )
        self.assertEqual(
            ai_engine._parse_reasoning_effort_error(qwen4_max),
            ["none", "minimal", "low", "medium", "high", "xhigh", "max"],
        )

        glm54 = json.dumps(
            {
                "error": {
                    "code": "invalid_parameter_error",
                    "message": "'reasoning_effort' must be one of: 'low', 'high', 'max'",
                }
            }
        )
        self.assertEqual(ai_engine._parse_reasoning_effort_error(glm54), ["low", "high", "max"])

        self.assertEqual(
            ai_engine._parse_reasoning_effort_error('{"error":{"message":"invalid api key"}}'),
            [],
        )

    def test_probe_api_model_thinking_profile_and_cache(self) -> None:
        cfg = {"deepseek_api_key": "sk-test"}
        err_422 = json.dumps(
            {
                "error": {
                    "message": "reasoning_effort: unknown variant `__neo_probe__`, expected one of `none`, `minimal`, `low`, `medium`, `high`, `xhigh`, `ultra`, `max` at line 1"
                }
            }
        )
        with patch.object(ai_engine, "_raw_probe_chat", return_value=(422, err_422)) as mock_probe:
            prof = ai_engine.probe_api_model_thinking_profile("deepseek", "deepseek-flash", cfg)
            self.assertTrue(prof["probed"])
            self.assertEqual(prof["param_mode"], "reasoning_effort")
            self.assertEqual(
                [e["value"] for e in prof["efforts"]],
                ["none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra"],
            )
            self.assertEqual(mock_probe.call_count, 1)

            # Second call hits cache without HTTP request
            prof2 = ai_engine.probe_api_model_thinking_profile("deepseek", "deepseek-flash", cfg)
            self.assertEqual(prof2["efforts"], prof["efforts"])
            self.assertEqual(mock_probe.call_count, 1)

            # force_refresh bypasses cache
            ai_engine.probe_api_model_thinking_profile("deepseek", "deepseek-flash", cfg, force_refresh=True)
            self.assertEqual(mock_probe.call_count, 2)

    def test_probe_toggle_and_non_reasoning_models(self) -> None:
        qwen_cfg = {"qwen_api_key": "sk-test"}
        no_reason = json.dumps({"choices": [{"message": {"content": "Hi"}}]})
        with_reason = json.dumps({"choices": [{"message": {"content": "", "reasoning_content": "hmm"}}]})

        with patch.object(
            ai_engine,
            "_raw_probe_chat",
            side_effect=[(200, no_reason), (200, with_reason)],
        ):
            prof_toggle = ai_engine.probe_api_model_thinking_profile("qwen", "qwen-plus", qwen_cfg)
        self.assertTrue(prof_toggle["probed"])
        self.assertEqual(prof_toggle["param_mode"], "enable_thinking")
        self.assertEqual([e["value"] for e in prof_toggle["efforts"]], ["none", "enabled"])

        with patch.object(
            ai_engine,
            "_raw_probe_chat",
            side_effect=[(200, no_reason), (200, no_reason)],
        ):
            prof_none = ai_engine.probe_api_model_thinking_profile("qwen", "qwen-long", qwen_cfg)
        self.assertTrue(prof_none["probed"])
        self.assertFalse(prof_none["supported"])
        self.assertEqual(prof_none["efforts"], [])

    def test_call_openai_api_uses_probed_reasoning_effort(self) -> None:
        cfg = {
            "qwen_api_key": "sk-test",
            "qwen_model": "glm-5.4",
            "qwen_reasoning_effort": "high",
        }
        chat_url, _ = ai_engine._resolve_openai_api_urls("qwen", cfg)
        ai_engine.save_cached_api_thinking_profile(
            "qwen",
            chat_url,
            "glm-5.4",
            ai_engine._profile_efforts(["low", "high", "max"], default="low", probed=True, source="probe"),
        )
        captured: list[dict] = []

        def fake_post(url, payload, api_key, timeout_sec):
            captured.append(payload)
            return '{"1": ["A"]}'

        with patch.object(ai_engine, "_post_openai_chat", side_effect=fake_post):
            out = ai_engine._call_openai_api("qwen", [{"id": "1", "type": "单选", "text": "Q"}], cfg)
        self.assertEqual(out, '{"1": ["A"]}')
        self.assertEqual(captured[0].get("reasoning_effort"), "high")
        self.assertNotIn("enable_thinking", captured[0])

    def test_exam_ai_status_matches_main_app_when_saved_effort_not_in_probed_options(self) -> None:
        ai_engine.clear_all_ai_engine_session_health()
        cfg = {
            "ai_provider": "千问 API",
            "qwen_api_key": "sk-test",
            "qwen_model": "deepseek-v4.1-flash-1214",
            # Stale effort from a previous toggle-style Qwen model
            "qwen_reasoning_effort": "enabled",
        }
        chat_url, _ = ai_engine._resolve_openai_api_urls("qwen", cfg)
        ai_engine.save_cached_api_thinking_profile(
            "qwen",
            chat_url,
            "deepseek-v4.1-flash-1214",
            ai_engine._profile_efforts(["none", "minimal", "low", "medium", "high"], default="medium", probed=True, source="probe"),
        )
        with patch.object(
            ai_engine,
            "check_api_provider_status",
            return_value={"ok": True, "message": "已连接"},
        ):
            res = ai_engine.get_active_ai_engine_status(cfg)
        self.assertTrue(res["ok"])
        self.assertTrue(res["engine_ok"])
        self.assertEqual(res["effort"], "medium")
        self.assertEqual(res["effort_label"], "中 (Medium)")


class MiniMaxProviderTests(unittest.TestCase):
    def test_resolve_minimax_region_urls(self) -> None:
        chat_cn, models_cn = ai_engine._resolve_openai_api_urls("minimax", {"minimax_region": "cn"})
        self.assertEqual(chat_cn, "https://api.minimaxi.com/v1/chat/completions")
        self.assertEqual(models_cn, "https://api.minimaxi.com/v1/models")

        chat_intl, models_intl = ai_engine._resolve_openai_api_urls("minimax", {"minimax_region": "intl"})
        self.assertEqual(chat_intl, "https://api.minimax.io/v1/chat/completions")
        self.assertEqual(models_intl, "https://api.minimax.io/v1/models")

        # Default fallback is domestic cn
        chat_def, _ = ai_engine._resolve_openai_api_urls("minimax", {})
        self.assertEqual(chat_def, "https://api.minimaxi.com/v1/chat/completions")

        # Alias normalization
        chat_global, _ = ai_engine._resolve_openai_api_urls("minimax", {"minimax_region": "global"})
        self.assertEqual(chat_global, "https://api.minimax.io/v1/chat/completions")

    def test_filters_minimax_non_language_models(self) -> None:
        raw_items = [
            {"id": "MiniMax-M2.7"},
            {"id": "MiniMax-M4"},
            {"id": "MiniMax-M3.1-Flash"},
            {"id": "speech-02-hd"},
            {"id": "music-01"},
            {"id": "MiniMax-Hailuo-02"},
            {"id": "embo-01"},
            {"id": "image-01"},
            {"id": "video-01"},
            {"id": "t2a-01-hd"},
        ]
        filtered = ai_engine._filter_language_models("minimax", raw_items)
        ids = {item["id"] for item in filtered}
        for keep in ("MiniMax-M2.7", "MiniMax-M4", "MiniMax-M3.1-Flash"):
            self.assertIn(keep, ids)
        for drop in ("speech-02-hd", "music-01", "MiniMax-Hailuo-02", "embo-01", "image-01", "video-01", "t2a-01-hd"):
            self.assertNotIn(drop, ids)

    def test_extract_json_object_strips_think_tags(self) -> None:
        raw = '<think>{"draft": 1}</think>\n{"1": ["A"]}'
        self.assertEqual(ai_engine.extract_json_object(raw), {"1": ["A"]})

    def test_parse_minimax_reasoning_effort_error_and_probe(self) -> None:
        mm_400 = json.dumps(
            {
                "type": "error",
                "error": {
                    "type": "bad_request_error",
                    "message": 'invalid params, invalid reasoning_effort: "__neo_probe__" (allowed: low, medium, high, xhigh, max) (2013)',
                },
            }
        )
        self.assertEqual(
            ai_engine._parse_reasoning_effort_error(mm_400),
            ["low", "medium", "high", "xhigh", "max"],
        )
        with patch.object(ai_engine, "_raw_probe_chat", return_value=(400, mm_400)):
            prof = ai_engine.probe_api_model_thinking_profile(
                "minimax",
                "MiniMax-M4",
                {"minimax_api_key": "mm-test", "minimax_region": "cn"},
                force_refresh=True,
            )
        self.assertTrue(prof["probed"])
        self.assertTrue(prof["supported"])
        self.assertTrue(prof["configurable"])
        self.assertEqual(prof["param_mode"], "reasoning_effort")
        self.assertEqual([e["value"] for e in prof["efforts"]], ["low", "medium", "high", "xhigh", "max"])
        self.assertEqual(prof["default"], "medium")

    def test_response_has_reasoning_content_detects_think_and_details(self) -> None:
        self.assertTrue(
            ai_engine._response_has_reasoning_content(
                json.dumps({"choices": [{"message": {"content": "<think>plan</think>ok"}}]})
            )
        )
        self.assertTrue(
            ai_engine._response_has_reasoning_content(
                json.dumps({"choices": [{"message": {"content": "ok", "reasoning_details": [{"text": "step"}]}}]})
            )
        )

    def test_provider_status_forwards_minimax_region(self) -> None:
        controller = PipelineController(NullBrowserBridge())
        server = NeoAppServer(controller)
        server.start()
        try:
            captured: dict = {}

            def fake_check(target, cfg, timeout_sec=10, force_refresh=False):
                captured["target"] = target
                captured["minimax_region"] = cfg.get("minimax_region")
                captured["minimax_api_key"] = cfg.get("minimax_api_key")
                return {"ok": True, "connected": True, "message": "ok", "models": ["MiniMax-M2.7"], "model_profiles": {}}

            conn = http.client.HTTPConnection("127.0.0.1", server.port, timeout=10)
            try:
                body = json.dumps({"target": "minimax", "api_key": "mm-test-key", "region": "intl"}).encode("utf-8")
                with patch("core.server.check_api_provider_status", side_effect=fake_check):
                    conn.request("POST", "/api/provider/status", body=body, headers={"Content-Type": "application/json"})
                    resp = conn.getresponse()
                    data = json.loads(resp.read())
                self.assertEqual(resp.status, 200)
                self.assertTrue(data["ok"])
                self.assertEqual(captured["target"], "minimax")
                self.assertEqual(captured["minimax_region"], "intl")
                self.assertEqual(captured["minimax_api_key"], "mm-test-key")
            finally:
                conn.close()
        finally:
            server.stop()


