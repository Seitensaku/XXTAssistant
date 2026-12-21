"""Unit tests for /api/exam_overlay/* routes and core.exam_overlay_engine."""
from __future__ import annotations

import base64
import http.client
import json
import logging
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

_sandbox = tempfile.TemporaryDirectory(prefix="xxt-exam-overlay-tests-")
_previous_user_root = os.environ.get("XXTCRACKED_USER_ROOT")
os.environ["XXTCRACKED_USER_ROOT"] = _sandbox.name

from core import config, exam_overlay_engine  # noqa: E402
from core.bridge import NullBrowserBridge, PipelineController  # noqa: E402
from core.paths import IMG_DIR, event_bus  # noqa: E402
from core.server import (  # noqa: E402
    NeoAppServer,
    get_exam_bridge_token,
    set_exam_bridge_token,
)


def tearDownModule() -> None:
    set_exam_bridge_token(None)
    os.environ.pop("NEO_EXAM_BRIDGE_TOKEN", None)
    logging.shutdown()
    _sandbox.cleanup()
    if _previous_user_root is None:
        os.environ.pop("XXTCRACKED_USER_ROOT", None)
    else:
        os.environ["XXTCRACKED_USER_ROOT"] = _previous_user_root


SAMPLE_NODES = [
    {
        "id": 1,
        "text": "1. 计算机网络中 TCP 属于哪一层？",
        "contentDesc": "",
        "className": "android.widget.TextView",
        "clickable": False,
        "editable": False,
        "left": 40,
        "top": 200,
        "right": 1000,
        "bottom": 280,
    },
    {
        "id": 2,
        "text": "A. 应用层",
        "contentDesc": "",
        "className": "android.widget.TextView",
        "clickable": True,
        "editable": False,
        "left": 60,
        "top": 320,
        "right": 900,
        "bottom": 400,
    },
    {
        "id": 3,
        "text": "B. 传输层",
        "contentDesc": "",
        "className": "android.widget.TextView",
        "clickable": True,
        "editable": False,
        "left": 60,
        "top": 420,
        "right": 900,
        "bottom": 500,
    },
    {
        "id": 4,
        "text": "下一题",
        "contentDesc": "",
        "className": "android.widget.Button",
        "clickable": True,
        "editable": False,
        "left": 600,
        "top": 1800,
        "right": 980,
        "bottom": 1900,
    },
    {
        "id": 9,
        "text": "交卷",
        "contentDesc": "",
        "className": "android.widget.Button",
        "clickable": True,
        "editable": False,
        "left": 820,
        "top": 100,
        "right": 1020,
        "bottom": 170,
    },
    {
        "id": 10,
        "text": "",
        "contentDesc": "确认提交试卷",
        "className": "android.widget.Button",
        "clickable": True,
        "editable": False,
        "left": 400,
        "top": 1200,
        "right": 700,
        "bottom": 1300,
    },
]

SAMPLE_JPEG_B64 = base64.b64encode(b"\xff\xd8\xff\xe0fake-jpeg-bytes\xff\xd9").decode("ascii")


class ExamOverlayEngineTests(unittest.TestCase):
    def test_parse_json_fenced_and_aliases(self) -> None:
        raw = (
            "以下是分析结果：\n"
            "```json\n"
            '{"questionType": "单选题", '
            '"actions": [{"type": "tap", "nodeId": "3", "text": ""}, {"type": "input", "node_id": 5, "text": "答案"}], '
            '"nextNodeId": "4", "isLastQuestion": "false", "summary": "选B"}\n'
            "```\n"
            "完毕"
        )
        res = exam_overlay_engine.parse_exam_overlay_response(raw, SAMPLE_NODES)
        self.assertTrue(res["ok"])
        self.assertEqual(res["question_type"], "单选题")
        self.assertEqual(
            res["actions"],
            [
                {"type": "click", "node_id": 3, "text": ""},
                {"type": "fill", "node_id": 5, "text": "答案"},
            ],
        )
        self.assertEqual(res["next_node_id"], 4)
        self.assertFalse(res["is_last_question"])
        self.assertEqual(res["summary"], "选B")
        self.assertEqual(res["explanation"], "")

    def test_parse_explanation_single_mode_and_fallbacks(self) -> None:
        raw_str = json.dumps(
            {
                "question_type": "单选题",
                "actions": [{"type": "click", "node_id": 3, "text": ""}],
                "next_node_id": None,
                "is_last_question": True,
                "summary": "选B",
                "explanation": "1. TCP 位于传输层。\n2. 应用层协议为 HTTP/DNS。",
            },
            ensure_ascii=False,
        )
        res = exam_overlay_engine.parse_exam_overlay_response(raw_str, SAMPLE_NODES)
        self.assertEqual(res["explanation"], "1. TCP 位于传输层。\n2. 应用层协议为 HTTP/DNS。")

        raw_list = json.dumps(
            {
                "question_type": "单选题",
                "actions": [{"type": "click", "node_id": 3, "text": ""}],
                "explanation": ["步骤一：看题干", "步骤二：选B"],
            },
            ensure_ascii=False,
        )
        res_list = exam_overlay_engine.parse_exam_overlay_response(raw_list, SAMPLE_NODES)
        self.assertEqual(res_list["explanation"], "步骤一：看题干\n步骤二：选B")

        raw_null = json.dumps(
            {
                "question_type": "单选题",
                "actions": [{"type": "click", "node_id": 3, "text": ""}],
                "explanation": None,
            },
            ensure_ascii=False,
        )
        res_null = exam_overlay_engine.parse_exam_overlay_response(raw_null, SAMPLE_NODES)
        self.assertEqual(res_null["explanation"], "")

    def test_parse_invalid_json_raises(self) -> None:
        with self.assertRaises(ValueError):
            exam_overlay_engine.parse_exam_overlay_response("not valid json at all", SAMPLE_NODES)

    def test_safety_filter_strips_submit_actions_and_next_node(self) -> None:
        raw = json.dumps(
            {
                "question_type": "单选题",
                "actions": [
                    {"type": "click", "node_id": 3, "text": ""},
                    {"type": "click", "node_id": 9, "text": ""},
                    {"type": "click", "node_id": 10, "text": ""},
                ],
                "next_node_id": 9,
                "is_last_question": False,
                "summary": "选B",
            },
            ensure_ascii=False,
        )
        res = exam_overlay_engine.parse_exam_overlay_response(raw, SAMPLE_NODES)
        self.assertEqual(res["actions"], [{"type": "click", "node_id": 3, "text": ""}])
        self.assertIsNone(res["next_node_id"])
        self.assertTrue(res["is_last_question"])
        self.assertIn("已拦截交卷操作", res["summary"])

    def test_prompt_contains_submit_guard_and_nodes(self) -> None:
        prompt_auto = exam_overlay_engine.build_exam_overlay_prompt(SAMPLE_NODES, mode="auto", has_image=False)
        self.assertIn("交卷", prompt_auto)
        self.assertIn("提交试卷", prompt_auto)
        self.assertIn("确认提交", prompt_auto)
        self.assertIn("防截屏黑屏降级模式", prompt_auto)
        self.assertIn("B. 传输层", prompt_auto)
        self.assertIn("Markdown + LaTeX", prompt_auto)
        self.assertIn('"actions": []', prompt_auto)

        prompt_single = exam_overlay_engine.build_exam_overlay_prompt(SAMPLE_NODES, mode="single", has_image=True)
        self.assertIn("Markdown + LaTeX", prompt_single)
        self.assertIn("$$...$$", prompt_single)
        self.assertIn("**最终结论：...**", prompt_single)
        self.assertIn("ImageView", prompt_single)
        self.assertIn("最左侧选项字母", prompt_single)

    def test_is_auto_fillable_question_type_and_manual_guard(self) -> None:
        for qtype in ("单选题", "多选题", "判断题", "填空题", "选择题", "是非题"):
            self.assertTrue(exam_overlay_engine.is_auto_fillable_question_type(qtype), qtype)
        for qtype in ("计算题", "证明题", "简答题", "解答题", "论述题", "应用题", "编程题", "未知题型"):
            self.assertFalse(exam_overlay_engine.is_auto_fillable_question_type(qtype), qtype)

        raw_calc = json.dumps(
            {
                "question_type": "计算题",
                "actions": [{"type": "fill", "node_id": 5, "text": "e^x"}],
                "next_node_id": 4,
                "is_last_question": False,
                "summary": "定积分计算",
                "explanation": "1. 换元法：\n$$\\int_0^1 x e^{x^2} dx = \\frac{e-1}{2}$$\n**最终结论：$(e-1)/2$**",
            },
            ensure_ascii=False,
        )
        res_calc = exam_overlay_engine.parse_exam_overlay_response(raw_calc, SAMPLE_NODES)
        self.assertTrue(res_calc["manual_required"])
        self.assertEqual(res_calc["actions"], [])
        self.assertIsNone(res_calc["next_node_id"])
        self.assertIn("\\int_0^1", res_calc["explanation"])

        raw_non_q = json.dumps(
            {
                "question_type": "非答题页面",
                "actions": [],
                "next_node_id": None,
                "is_last_question": True,
                "summary": "首页",
                "explanation": "",
            },
            ensure_ascii=False,
        )
        res_non_q = exam_overlay_engine.parse_exam_overlay_response(raw_non_q, SAMPLE_NODES)
        self.assertFalse(res_non_q["manual_required"])

    def test_solve_openai_provider_multimodal_and_black_screen_fallback(self) -> None:
        captured_payloads: list[dict] = []

        def fake_post(url: str, payload: dict, api_key: str, timeout_sec: int) -> str:
            captured_payloads.append(payload)
            return json.dumps(
                {
                    "question_type": "单选题",
                    "actions": [{"type": "click", "node_id": 3, "text": ""}],
                    "next_node_id": 4,
                    "is_last_question": False,
                    "summary": "第1题选B",
                },
                ensure_ascii=False,
            )

        cfg = {
            **config.DEFAULT_CONFIG,
            "ai_provider": "千问 API",
            "qwen_api_key": "test-qwen-key",
            "qwen_model": "qwen-vl-max",
        }

        with patch("core.ai_engine._post_openai_chat", side_effect=fake_post):
            res_img = exam_overlay_engine.solve_exam_overlay(
                f"data:image/jpeg;base64,{SAMPLE_JPEG_B64}", SAMPLE_NODES, "auto", cfg
            )
            self.assertTrue(res_img["ok"])
            self.assertEqual(res_img["actions"][0]["node_id"], 3)
            mm_content = captured_payloads[0]["messages"][0]["content"]
            self.assertIsInstance(mm_content, list)
            self.assertEqual(mm_content[1]["type"], "image_url")

            res_no_img = exam_overlay_engine.solve_exam_overlay("", SAMPLE_NODES, "single", cfg)
            self.assertTrue(res_no_img["ok"])
            text_content = captured_payloads[1]["messages"][0]["content"]
            self.assertIsInstance(text_content, str)
            self.assertIn("防截屏黑屏降级模式", text_content)

    def test_solve_cli_provider_saves_temp_frame_and_cleans_up(self) -> None:
        seen_image_bytes: list[bytes] = []
        seen_args: list[tuple] = []

        def fake_invoke(target: str, prompt: str, cfg: dict, images=None, should_stop=None) -> str:
            seen_args.append((target, prompt, images))
            self.assertTrue(images)
            frame_p = Path(images[0])
            self.assertEqual(frame_p, IMG_DIR / "exam_overlay_frame.jpg")
            self.assertTrue(frame_p.is_file())
            seen_image_bytes.append(frame_p.read_bytes())
            return json.dumps(
                {
                    "question_type": "单选题",
                    "actions": [{"type": "click", "node_id": 3, "text": ""}],
                    "next_node_id": None,
                    "is_last_question": True,
                    "summary": "CLI 选B",
                },
                ensure_ascii=False,
            )

        cfg = {**config.DEFAULT_CONFIG, "ai_provider": "Codex (ChatGPT)"}
        with patch("core.cli_manager.invoke_cli_prompt", side_effect=fake_invoke):
            res = exam_overlay_engine.solve_exam_overlay(SAMPLE_JPEG_B64, SAMPLE_NODES, "single", cfg)

        self.assertTrue(res["ok"])
        self.assertEqual(seen_args[0][0], "codex")
        self.assertEqual(seen_image_bytes[0], base64.b64decode(SAMPLE_JPEG_B64))
        self.assertFalse((IMG_DIR / "exam_overlay_frame.jpg").exists())

    def test_solve_direct_gemini_rest(self) -> None:
        class FakeResp:
            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self) -> bytes:
                body = {
                    "candidates": [
                        {
                            "content": {
                                "parts": [
                                    {
                                        "text": json.dumps(
                                            {
                                                "question_type": "单选题",
                                                "actions": [{"type": "click", "node_id": 3, "text": ""}],
                                                "next_node_id": 4,
                                                "is_last_question": False,
                                                "summary": "Gemini 选B",
                                            },
                                            ensure_ascii=False,
                                        )
                                    }
                                ]
                            }
                        }
                    ]
                }
                return json.dumps(body).encode("utf-8")

        captured_urls: list[str] = []

        def fake_urlopen(req, timeout=180):
            captured_urls.append(req.full_url)
            return FakeResp()

        cfg = {
            **config.DEFAULT_CONFIG,
            "ai_provider": "Antigravity (Gemini)",
            "agy_path": "AIzaSyDummyGoogleApiKeyForTesting123456",
            "agy_model": "gemini-2.5-flash-high",
        }
        with patch("core.exam_overlay_engine.cli_manager") as mock_cm, patch(
            "urllib.request.urlopen", side_effect=fake_urlopen
        ):
            mock_cm._android_arm64_patched = False
            res = exam_overlay_engine.solve_exam_overlay(SAMPLE_JPEG_B64, SAMPLE_NODES, "auto", cfg)

        self.assertTrue(res["ok"])
        self.assertEqual(res["summary"], "Gemini 选B")
        self.assertIn("gemini-2.5-flash:generateContent", captured_urls[0])


class ExamOverlayServerApiTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.controller = PipelineController(NullBrowserBridge())
        cls.server = NeoAppServer(cls.controller)
        cls.server.start()

    @classmethod
    def tearDownClass(cls) -> None:
        cls.server.stop()

    def setUp(self) -> None:
        set_exam_bridge_token("bridge-token-xyz")
        os.environ.pop("NEO_EXAM_BRIDGE_TOKEN", None)
        event_bus.clear_logs()
        config.CONFIG_FILE.write_text(
            json.dumps(
                {
                    **config.DEFAULT_CONFIG,
                    "onboarding_completed": True,
                    "ai_provider": "千问 API",
                    "qwen_api_key": "fake-key",
                    "qwen_model": "qwen-vl-plus",
                }
            ),
            encoding="utf-8",
        )

    def tearDown(self) -> None:
        set_exam_bridge_token(None)
        os.environ.pop("NEO_EXAM_BRIDGE_TOKEN", None)

    def _post(self, path: str, body: dict, headers: dict[str, str] | None = None) -> tuple[int, dict]:
        conn = http.client.HTTPConnection("127.0.0.1", self.server.port, timeout=10)
        try:
            hdrs = {"Content-Type": "application/json", **(headers or {})}
            conn.request("POST", path, json.dumps(body), hdrs)
            resp = conn.getresponse()
            raw = resp.read().decode("utf-8", errors="replace")
            return resp.status, json.loads(raw)
        finally:
            conn.close()

    def test_token_auth_rejects_missing_and_wrong_token(self) -> None:
        status, data = self._post("/api/exam_overlay/telemetry", {"statusText": "hi"})
        self.assertEqual(status, 401)
        self.assertFalse(data["ok"])

        status, data = self._post(
            "/api/exam_overlay/solve",
            {"image_b64": "", "nodes": SAMPLE_NODES, "mode": "single"},
            headers={"Authorization": "Bearer wrong-token"},
        )
        self.assertEqual(status, 401)
        self.assertFalse(data["ok"])

    def test_token_auth_reads_env_fallback(self) -> None:
        set_exam_bridge_token(None)
        os.environ["NEO_EXAM_BRIDGE_TOKEN"] = "env-secret-999"
        self.assertEqual(get_exam_bridge_token(), "env-secret-999")

        status, _ = self._post(
            "/api/exam_overlay/telemetry",
            {"statusText": "ping"},
            headers={"Authorization": "Bearer wrong"},
        )
        self.assertEqual(status, 401)

        status, data = self._post(
            "/api/exam_overlay/telemetry",
            {"statusText": "ping"},
            headers={"Authorization": "Bearer env-secret-999"},
        )
        self.assertEqual(status, 200)
        self.assertTrue(data["ok"])

    def test_solve_route_valid_token_and_safety_filter_and_logging(self) -> None:
        def fake_post(url: str, payload: dict, api_key: str, timeout_sec: int) -> str:
            return json.dumps(
                {
                    "question_type": "单选题",
                    "actions": [
                        {"type": "click", "node_id": 3, "text": ""},
                        {"type": "click", "node_id": 9, "text": ""},
                    ],
                    "next_node_id": 4,
                    "is_last_question": False,
                    "summary": "选B",
                    "explanation": "1. TCP 为面向连接的传输层协议 ($O(1)$ 查表)。\n\n**最终结论：选 B**",
                },
                ensure_ascii=False,
            )

        with patch("core.ai_engine._post_openai_chat", side_effect=fake_post):
            status, data = self._post(
                "/api/exam_overlay/solve",
                {"image_b64": SAMPLE_JPEG_B64, "nodes": SAMPLE_NODES, "mode": "single"},
                headers={"Authorization": "Bearer bridge-token-xyz"},
            )

        self.assertEqual(status, 200)
        self.assertTrue(data["ok"])
        self.assertFalse(data["manual_required"])
        self.assertEqual(data["question_type"], "单选题")
        self.assertEqual(data["actions"], [{"type": "click", "node_id": 3, "text": ""}])
        self.assertEqual(data["next_node_id"], 4)
        self.assertEqual(data["explanation"], "1. TCP 为面向连接的传输层协议 ($O(1)$ 查表)。\n\n**最终结论：选 B**")
        logs = event_bus.get_recent_logs()
        self.assertTrue(any("[考试悬浮窗]" in (item["data"].get("message") or "") for item in logs))

    def test_telemetry_route_logs_to_event_bus(self) -> None:
        status, data = self._post(
            "/api/exam_overlay/telemetry",
            {
                "running": True,
                "autoMode": True,
                "statusText": "正在作答第2题",
                "solvedCount": 1,
                "lastSummary": "第1题选B",
                "errorText": "",
            },
            headers={"Authorization": "Bearer bridge-token-xyz"},
        )
        self.assertEqual(status, 200)
        self.assertEqual(data, {"ok": True})
        logs = event_bus.get_recent_logs()
        self.assertTrue(any("正在作答第2题" in (item["data"].get("message") or "") for item in logs))

    def test_session_ai_health_reuse_and_invalidation(self) -> None:
        from core import ai_engine

        ai_engine.clear_all_ai_engine_session_health()
        api_cfg = {
            "ai_provider": "DeepSeek API",
            "deepseek_api_key": "sk-session-test-1",
            "deepseek_model": "deepseek-flash",
        }

        with patch(
            "core.ai_engine._fetch_openai_api_models_with_profiles",
            return_value=(["deepseek-flash", "deepseek-chat"], False, {}),
        ), patch(
            "core.ai_engine.probe_api_model_thinking_profile",
            return_value={"supported": True, "configurable": True, "options": ["low", "high"], "default": "high"},
        ):
            st = ai_engine.check_api_provider_status("deepseek", api_cfg)
            self.assertTrue(st["ok"])

        with patch(
            "core.ai_engine.check_api_provider_status",
            side_effect=AssertionError("Should reuse session-healthy API status"),
        ):
            active = ai_engine.get_active_ai_engine_status(api_cfg)
            self.assertTrue(active["ok"])
            self.assertTrue(active["engine_ok"])
            self.assertEqual(active["provider"], "DeepSeek API")
            self.assertEqual(active["model"], "deepseek-flash")

        cli_cfg = {
            "ai_provider": "Claude Code (Claude)",
            "claude_source": "auto",
            "claude_path": "",
            "claude_model": "sonnet",
            "claude_effort": "high",
        }
        ai_engine.mark_cli_engine_session_healthy("claude", cli_cfg)
        with patch(
            "core.cli_manager.check_cli_status",
            side_effect=AssertionError("Should reuse session-healthy CLI status"),
        ):
            cli_active = ai_engine.get_active_ai_engine_status(cli_cfg)
            self.assertTrue(cli_active["ok"])
            self.assertTrue(cli_active["engine_ok"])
            self.assertEqual(cli_active["provider"], "Claude Code (Claude)")

        # Changing AI config through /api/config invalidates the session cache
        status, _ = self._post(
            "/api/config",
            {"deepseek_api_key": "sk-session-test-2", "_log_save": False},
        )
        self.assertEqual(status, 200)
        with patch(
            "core.ai_engine.check_api_provider_status",
            return_value={"ok": False, "message": "rechecked"},
        ) as mock_check:
            after = ai_engine.get_active_ai_engine_status(
                {**api_cfg, "deepseek_api_key": "sk-session-test-2"}
            )
            self.assertEqual(mock_check.call_count, 1)
            self.assertFalse(after["engine_ok"])
        ai_engine.clear_all_ai_engine_session_health()

    def test_windows_app_update_helpers_and_routes(self) -> None:
        from core import server as srv

        self.assertEqual(srv.compare_semver("v2.2.7", "2.2.6"), 1)
        self.assertEqual(srv.compare_semver("2.10.0", "2.2.9"), 1)
        self.assertEqual(srv.compare_semver("v2.2.6", "2.2.6"), 0)
        self.assertEqual(srv.compare_semver("2.2.5", "2.2.6"), -1)
        self.assertRegex(srv.get_local_app_version(), r"^\d+\.\d+(?:\.\d+)?$")

        class _FakeResp:
            def __init__(self, payload: dict) -> None:
                self._raw = json.dumps(payload).encode("utf-8")

            def read(self) -> bytes:
                return self._raw

            def __enter__(self) -> "_FakeResp":
                return self

            def __exit__(self, *args: object) -> None:
                return None

        newer_payload = {
            "ok": True,
            "latest_version": "2.2.7",
            "files": {
                "XXTAssistant-Windows.exe": {
                    "filename": "XXTAssistant_v2.2.7_x64_Windows.exe",
                    "version": "2.2.7",
                    "url": "https://xxt.reistone.top/download/files/XXTAssistant_v2.2.7_x64_Windows.exe",
                }
            },
        }
        with patch("core.server.get_local_app_version", return_value="2.2.6"), patch(
            "core.server.urllib.request.urlopen",
            return_value=_FakeResp(newer_payload),
        ):
            status, data = self._post("/api/app/check-update", {})
            self.assertEqual(status, 200)
            self.assertTrue(data["ok"])
            self.assertTrue(data["update_available"])
            self.assertEqual(data["latest_version"], "2.2.7")
            self.assertEqual(data["filename"], "XXTAssistant_v2.2.7_x64_Windows.exe")

        with patch("core.server.get_local_app_version", return_value="2.2.7"), patch(
            "core.server.urllib.request.urlopen",
            return_value=_FakeResp(newer_payload),
        ):
            status, data = self._post("/api/app/check-update", {})
            self.assertEqual(status, 200)
            self.assertTrue(data["ok"])
            self.assertFalse(data["update_available"])

        with patch("core.server.urllib.request.urlopen", side_effect=OSError("offline")):
            res = srv.check_windows_app_update(timeout_sec=1)
            self.assertFalse(res["ok"])
            self.assertFalse(res["update_available"])

        with patch.object(self.controller.bridge, "open_external_url") as mock_open:
            status, data = self._post(
                "/api/app/open-update-download",
                {"url": "https://evil.example.com/bad.exe"},
            )
            self.assertEqual(status, 200)
            self.assertEqual(data["url"], srv.WINDOWS_UPDATE_FALLBACK_URL)
            mock_open.assert_called_once_with(srv.WINDOWS_UPDATE_FALLBACK_URL)

        with patch.object(self.controller.bridge, "open_external_url") as mock_open:
            target_url = "https://xxt.reistone.top/download/files/XXTAssistant_v2.2.7_x64_Windows.exe"
            status, data = self._post(
                "/api/app/open-update-download",
                {"url": target_url},
            )
            self.assertEqual(status, 200)
            self.assertEqual(data["url"], target_url)
            mock_open.assert_called_once_with(target_url)


if __name__ == "__main__":
    unittest.main()
