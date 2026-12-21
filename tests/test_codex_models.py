"""Regression tests for online Codex model catalog refresh."""
from __future__ import annotations

import http.client
import json
import logging
import os
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

_sandbox = tempfile.TemporaryDirectory(prefix="xxt-codex-models-tests-")
_previous_user_root = os.environ.get("XXTCRACKED_USER_ROOT")
os.environ["XXTCRACKED_USER_ROOT"] = _sandbox.name

from core import ai_engine, config  # noqa: E402
from core.bridge import NullBrowserBridge, PipelineController  # noqa: E402
from core.server import NeoAppServer  # noqa: E402


def tearDownModule() -> None:
    logging.shutdown()
    _sandbox.cleanup()
    if _previous_user_root is None:
        os.environ.pop("XXTCRACKED_USER_ROOT", None)
    else:
        os.environ["XXTCRACKED_USER_ROOT"] = _previous_user_root


def _debug_models_payload() -> str:
    return (
        "[WARN] some warning line\n"
        + json.dumps(
            {
                "models": [
                    {
                        "slug": "gpt-6.3-astra",
                        "display_name": "GPT-6.3-Astra",
                        "visibility": "list",
                        "supported_reasoning_levels": [
                            {"effort": "low", "description": "fast"},
                            {"effort": "high", "description": "deep"},
                        ],
                    },
                    {
                        "slug": "gpt-reserve",
                        "display_name": "GPT-Reserve",
                        "visibility": "hide",
                        "supported_reasoning_levels": [{"effort": "low"}],
                    },
                    {
                        "slug": "gpt-6.2-sol",
                        "displayName": "GPT-6.2-Sol",
                        "hidden": False,
                        "supportedReasoningEfforts": [{"reasoningEffort": "medium"}],
                    },
                ]
            },
            ensure_ascii=False,
        )
    )


class CodexCatalogParserTests(unittest.TestCase):
    def test_parse_debug_models_payload_filters_hidden_and_reads_efforts(self) -> None:
        parsed = config.parse_codex_models_payload(_debug_models_payload())
        self.assertEqual([item["id"] for item in parsed], ["gpt-6.3-astra", "gpt-6.2-sol"])
        self.assertEqual(parsed[0]["label"], "GPT-6.3-Astra")
        self.assertEqual(parsed[0]["efforts"], ["low", "high"])
        self.assertEqual(parsed[1]["label"], "GPT-6.2-Sol")
        self.assertEqual(parsed[1]["efforts"], ["medium"])

    def test_parse_extracts_default_effort_without_changing_raw_id(self) -> None:
        payload = json.dumps(
            {
                "models": [
                    {
                        "slug": "gpt-6.2-sol",
                        "display_name": "GPT-6.2-Sol",
                        "visibility": "list",
                        "default_reasoning_level": "high",
                        "supported_reasoning_levels": [{"effort": "low"}, {"effort": "high"}],
                    }
                ]
            }
        )
        parsed = config.parse_codex_models_payload(payload)
        self.assertEqual(len(parsed), 1)
        self.assertEqual(parsed[0]["id"], "gpt-6.2-sol")
        self.assertEqual(parsed[0]["label"], "GPT-6.2-Sol")
        self.assertEqual(parsed[0]["efforts"], ["low", "high"])
        self.assertEqual(parsed[0]["default_effort"], "high")

    def test_parse_keeps_hidden_default_model(self) -> None:
        parsed = config.parse_codex_models_payload(
            _debug_models_payload(),
            default_model="gpt-reserve",
        )
        self.assertIn("gpt-reserve", [item["id"] for item in parsed])


class CodexCatalogSourceTests(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="xxt-codex-home-")
        self.addCleanup(self._tmp.cleanup)
        self.home = Path(self._tmp.name) / "home"
        (self.home / ".codex").mkdir(parents=True)
        self.home_patch = patch.object(Path, "home", return_value=self.home)
        self.home_patch.start()
        self.addCleanup(self.home_patch.stop)
        self.snapshot = Path(self._tmp.name) / "data" / "codex_models_cache.json"
        self.snapshot_patch = patch.object(config, "CODEX_MODELS_CACHE_FILE", self.snapshot)
        self.snapshot_patch.start()
        self.addCleanup(self.snapshot_patch.stop)

    def _write_cli_cache(self, fetched_at: str, model_ids: list[str]) -> None:
        cache = self.home / ".codex" / "models_cache.json"
        cache.write_text(
            json.dumps(
                {
                    "fetched_at": fetched_at,
                    "models": [
                        {
                            "slug": model_id,
                            "display_name": model_id,
                            "visibility": "list",
                            "supported_reasoning_levels": [{"effort": "high"}],
                        }
                        for model_id in model_ids
                    ],
                }
            ),
            encoding="utf-8",
        )

    def _write_snapshot(self, fetched_at: str, model_ids: list[str]) -> None:
        self.snapshot.parent.mkdir(parents=True, exist_ok=True)
        self.snapshot.write_text(
            json.dumps(
                {
                    "fetched_at": fetched_at,
                    "models": [
                        {"id": model_id, "label": model_id, "efforts": ["", "high"]}
                        for model_id in model_ids
                    ],
                }
            ),
            encoding="utf-8",
        )

    def test_load_prefers_newer_online_snapshot(self) -> None:
        self._write_cli_cache("2026-12-01T00:00:00Z", ["old-model"])
        self._write_snapshot("2026-12-15T00:00:00Z", ["gpt-6.3-astra"])
        models = config.load_codex_models()
        self.assertEqual([item["id"] for item in models], ["gpt-6.3-astra"])
        self.assertEqual(models[0]["efforts"], ["high"])

    def test_load_prefers_newer_cli_cache(self) -> None:
        self._write_cli_cache("2026-12-15T00:00:00Z", ["gpt-6.3-astra"])
        self._write_snapshot("2026-12-01T00:00:00Z", ["old-model"])
        models = config.load_codex_models()
        self.assertEqual([item["id"] for item in models], ["gpt-6.3-astra"])

    def test_read_codex_cli_defaults_from_config_toml(self) -> None:
        (self.home / ".codex" / "config.toml").write_text(
            'model = "gpt-6.2-sol"\nmodel_reasoning_effort = "High"\n',
            encoding="utf-8",
        )
        self.assertEqual(config.read_codex_cli_defaults(), ("gpt-6.2-sol", "high"))
        self.assertEqual(config.get_codex_defaults(), {"model": "gpt-6.2-sol", "effort": "high"})

    def test_load_returns_empty_without_any_live_source(self) -> None:
        models = config.load_codex_models()
        self.assertEqual(models, [])

    def test_parse_empty_efforts_does_not_fabricate_levels(self) -> None:
        payload = json.dumps(
            {
                "models": [
                    {
                        "slug": "gpt-no-efforts",
                        "display_name": "No Efforts",
                        "visibility": "list",
                        "supported_reasoning_levels": [],
                    }
                ]
            }
        )
        parsed = config.parse_codex_models_payload(payload)
        self.assertEqual(len(parsed), 1)
        self.assertEqual(parsed[0]["efforts"], [])

    def test_online_fetch_invokes_codex_without_bundled_and_persists_snapshot(self) -> None:
        seen: dict[str, object] = {}

        def runner(cmd: list[str], timeout_sec: int) -> str:
            seen["cmd"] = cmd
            seen["timeout_sec"] = timeout_sec
            return _debug_models_payload()

        with patch.object(ai_engine, "resolve_cli_binary", return_value="codex-test-bin"):
            models = ai_engine.fetch_codex_models_online(
                {"codex_path": "codex", "codex_source": "auto"},
                command_runner=runner,
                timeout_sec=17,
            )

        self.assertEqual(seen["cmd"], ["codex-test-bin", "debug", "models"])
        self.assertEqual(seen["timeout_sec"], 17)
        self.assertNotIn("--bundled", seen["cmd"])
        self.assertEqual([item["id"] for item in models], ["gpt-6.3-astra", "gpt-6.2-sol"])
        self.assertTrue(self.snapshot.is_file())
        saved = json.loads(self.snapshot.read_text(encoding="utf-8"))
        self.assertEqual([item["id"] for item in saved["models"]], ["gpt-6.3-astra", "gpt-6.2-sol"])
        self.assertEqual(saved["models"][0]["efforts"], ["low", "high"])

    def test_online_fetch_empty_catalog_raises_login_hint(self) -> None:
        with patch.object(ai_engine, "resolve_cli_binary", return_value="codex-test-bin"):
            with self.assertRaisesRegex(RuntimeError, "已登录"):
                ai_engine.fetch_codex_models_online(
                    {},
                    command_runner=lambda _cmd, _timeout: '{"models":[]}',
                )

    def test_online_fetch_returns_models_even_if_snapshot_write_fails(self) -> None:
        with (
            patch.object(ai_engine, "resolve_cli_binary", return_value="codex-test-bin"),
            patch.object(ai_engine, "save_codex_models_snapshot") as save_mock,
        ):
            models = ai_engine.fetch_codex_models_online(
                {},
                command_runner=lambda _cmd, _timeout: _debug_models_payload(),
            )
        self.assertEqual([item["id"] for item in models], ["gpt-6.3-astra", "gpt-6.2-sol"])
        save_mock.assert_called_once()

    def test_online_fetch_timeout_becomes_runtime_error(self) -> None:
        def runner(cmd: list[str], timeout_sec: int) -> str:
            raise subprocess.TimeoutExpired(cmd, timeout_sec)

        with patch.object(ai_engine, "resolve_cli_binary", return_value="codex-test-bin"):
            with self.assertRaisesRegex(RuntimeError, "超时"):
                ai_engine.fetch_codex_models_online({}, command_runner=runner, timeout_sec=5)


class CodexRefreshRouteTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.controller = PipelineController(NullBrowserBridge())
        cls.server = NeoAppServer(cls.controller)
        cls.server.start()

    @classmethod
    def tearDownClass(cls) -> None:
        cls.server.stop()

    def _post_refresh(self) -> tuple[int, dict]:
        conn = http.client.HTTPConnection("127.0.0.1", self.server.port, timeout=10)
        try:
            conn.request(
                "POST",
                "/api/models/refresh",
                json.dumps({"target": "codex"}),
                {"Content-Type": "application/json"},
            )
            response = conn.getresponse()
            return response.status, json.loads(response.read())
        finally:
            conn.close()

    def test_refresh_route_uses_online_fetcher(self) -> None:
        models = [
            {"id": "gpt-6.3-astra", "label": "GPT-6.3-Astra", "efforts": ["low"]},
        ]
        defaults = {"model": "gpt-6.3-astra", "effort": "low"}
        with (
            patch("core.server.event_bus.emit_log"),
            patch("core.server.fetch_available_models", return_value=models) as mocked,
            patch("core.server.get_codex_defaults", return_value=defaults),
        ):
            status, body = self._post_refresh()
        self.assertEqual(status, 200)
        self.assertTrue(body.get("ok"))
        self.assertEqual(body.get("models"), models)
        self.assertEqual(body.get("defaults"), defaults)
        mocked.assert_called_once()

    def test_refresh_route_surfaces_online_failure(self) -> None:
        with (
            patch("core.server.event_bus.emit_log"),
            patch(
                "core.server.fetch_available_models",
                side_effect=RuntimeError("Codex 未登录"),
            ),
        ):
            status, body = self._post_refresh()
        self.assertEqual(status, 500)
        self.assertFalse(body.get("ok"))
        self.assertIn("未登录", body.get("error", ""))
