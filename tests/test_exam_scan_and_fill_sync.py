from __future__ import annotations

import json
import unittest
from unittest import mock

from core.bridge import PipelineController
from core.scripts import build_extract_questions_js, build_fill_single_answer_js


class _DummyBridge:
    def __init__(self, url: str = "") -> None:
        self._url = url
        self.eval_calls: list[str] = []

    def get_url(self) -> str:
        return self._url

    def eval_js(self, script: str, frame_id=None, timeout: float = 5.0):
        self.eval_calls.append(script)
        return ""

    def list_frames(self):
        return []


class ExamScanAndFillSyncTests(unittest.TestCase):
    def _make_worker(self, bridge: _DummyBridge) -> PipelineController:
        worker = PipelineController.__new__(PipelineController)
        worker.bridge = bridge
        worker._stop_requested = False
        worker._paused = False
        return worker

    def test_extract_questions_sig_does_not_depend_on_innerhtml_length(self) -> None:
        js = build_extract_questions_js()
        self.assertNotIn('(el.innerHTML || "").length', js)
        self.assertIn("const qSig = `${qDomId}|${ansKey}|${formulaCnt}|${rawText.slice(0, 120)}`;", js)

    def test_fill_single_answer_js_preserves_shuffled_native_answer_field(self) -> None:
        js = build_fill_single_answer_js("1", ["D"])
        self.assertIn("getCanonicalOptionInfo", js)
        self.assertIn("targetTokenExplicit", js)
        self.assertIn("needFallbackSync", js)
        self.assertIn("!allTargetsSelected", js)
        # Ensure the old unconditional single-choice overwrite is gone
        self.assertNotIn(
            "if (expectedVal && (!curVal || (!isMulti && curVal.toUpperCase() !== expectedVal.toUpperCase())))",
            js,
        )

    def test_is_page_dom_ready_returns_false_on_empty_or_exception(self) -> None:
        bridge = _DummyBridge()
        worker = self._make_worker(bridge)
        self.assertFalse(worker._is_page_dom_ready())

        bridge.eval_js = mock.Mock(side_effect=RuntimeError("webview navigating"))
        self.assertFalse(worker._is_page_dom_ready())

        bridge.eval_js = mock.Mock(return_value='"ready"')
        self.assertTrue(worker._is_page_dom_ready())

        bridge.eval_js = mock.Mock(return_value='"loading"')
        self.assertFalse(worker._is_page_dom_ready())

    def test_wait_for_question_change_ignores_dom_churn_before_start_param_changes(self) -> None:
        prev_url = "https://mooc1-api.chaoxing.com/exam-ans/exam/test/reVersionTestStartNew?start=7&isphone=true#INNER"
        next_url = "https://mooc1-api.chaoxing.com/exam-ans/exam/test/reVersionTestStartNew?start=8&isphone=true#INNER"
        bridge = _DummyBridge(url=prev_url)
        worker = self._make_worker(bridge)

        # Simulate:
        # Poll 1: Still on start=7, DOM churn changed sig slightly -> MUST NOT return early!
        # Poll 2: Navigated to start=8, DOM still loading -> MUST NOT return early!
        # Poll 3: On start=8, DOM ready, Q9 signature loaded -> returns Q9 sig after settle!
        poll_idx = {"n": 0}

        def fake_ready(allow_interactive: bool = False) -> bool:
            poll_idx["n"] += 1
            if poll_idx["n"] == 1:
                bridge._url = prev_url
                return True
            if poll_idx["n"] == 2:
                bridge._url = next_url
                return False
            bridge._url = next_url
            return True

        def fake_peek():
            if bridge._url == prev_url:
                return 1, "q8|ans8|0|mutated_old_question_sig"
            return 1, "q9|ans9|0|real_question_9_sig"

        worker._is_page_dom_ready = fake_ready  # type: ignore[method-assign]
        worker._peek_questions_snapshot = fake_peek  # type: ignore[method-assign]
        worker._sleep_cancelable = lambda _s: True  # type: ignore[method-assign]

        result = worker._wait_for_question_change(
            prev_sig="q8|ans8|0|original_old_question_sig",
            max_wait=5.0,
            prev_url=prev_url,
        )
        self.assertEqual(result, "q9|ans9|0|real_question_9_sig")
        self.assertEqual(bridge._url, next_url)
        self.assertGreaterEqual(poll_idx["n"], 4)

    def test_ensure_on_expected_question_auto_corrects_off_by_one_before_fill(self) -> None:
        # WebView is sitting on Q38 (start=37), but backfill expects Q37 (start=36)
        bridge = _DummyBridge(
            url="https://mooc1-api.chaoxing.com/exam-ans/exam/test/reVersionTestStartNew?start=37&isphone=true#INNER"
        )
        worker = self._make_worker(bridge)

        def fake_eval(script: str, frame_id=None, timeout: float = 5.0):
            bridge.eval_calls.append(script)
            if "getTheNextQuestion(-1)" in script or "上一题" in script:
                bridge._url = (
                    "https://mooc1-api.chaoxing.com/exam-ans/exam/test/"
                    "reVersionTestStartNew?start=36&isphone=true#INNER"
                )
                return json.dumps({"clicked": True, "label": "上一题"})
            return json.dumps({"clicked": False})

        bridge.eval_js = fake_eval  # type: ignore[method-assign]
        worker._peek_questions_snapshot = lambda: (1, "q37|ans37|0|question_37")  # type: ignore[method-assign]
        worker._wait_for_question_change = lambda *a, **kw: "q37|ans37|0|question_37"  # type: ignore[method-assign]
        worker._wait_if_paused = lambda: (True, False)  # type: ignore[method-assign]

        ok = worker._ensure_on_expected_question(36, "q37|ans37|0|question_37", "考试模式", reason="回填前")
        self.assertTrue(ok)
        self.assertEqual(worker._get_url_question_index(), 36)


if __name__ == "__main__":
    unittest.main()
