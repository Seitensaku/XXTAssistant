from __future__ import annotations

import json
import pathlib
import shutil
import subprocess
import tempfile
import unittest
from unittest import mock

from core.bridge import PipelineController
from core.scripts import (
    build_click_next_question_js,
    build_dismiss_unanswered_subq_modal_js,
    build_dom_diagnostic_snapshot_js,
    build_enter_exam_preview_js,
    build_exam_submit_js,
    build_extract_questions_js,
    build_fill_single_answer_js,
    build_jump_to_question_js,
    build_next_question_js,
    build_prev_question_js,
)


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


class _NavDummyBridge(_DummyBridge):
    def __init__(self, url: str = "", prev_found: bool = False) -> None:
        super().__init__(url=url)
        self.navigated: list[str] = []
        self.prev_found = prev_found

    def navigate(self, url: str) -> None:
        self.navigated.append(url)
        self._url = url

    def eval_js(self, script: str, frame_id=None, timeout: float = 5.0):
        self.eval_calls.append(script)
        if "getTheNextQuestion(-1)" in script or "上一题" in script:
            return json.dumps({"found": self.prev_found, "clicked": False})
        return ""


class ExamScanAndFillSyncTests(unittest.TestCase):
    def _make_worker(self, bridge: _DummyBridge) -> PipelineController:
        worker = PipelineController.__new__(PipelineController)
        worker.bridge = bridge
        worker._stop_requested = False
        worker._paused = False
        return worker

    def _make_jump_worker(self, url: str, sigs: list[str]) -> PipelineController:
        bridge = _DummyBridge(url=url)
        bridge.eval_js = lambda script, frame_id=None, timeout=5.0: json.dumps({"ok": True})  # type: ignore[method-assign]
        worker = self._make_worker(bridge)
        worker._restore_answer_sheet = lambda: None  # type: ignore[method-assign]
        worker._dismiss_unanswered_subq_modal = mock.Mock(return_value=False)  # type: ignore[method-assign]
        worker._wait_for_question_change = lambda *a, **kw: ""  # type: ignore[method-assign]
        sig_iter = iter(sigs)
        worker._peek_questions_snapshot = lambda: (1, next(sig_iter, sigs[-1]))  # type: ignore[method-assign]
        return worker

    def test_jump_via_answer_sheet_returns_false_when_no_start_and_sig_unchanged(self) -> None:
        worker = self._make_jump_worker(
            "https://mooc1-api.chaoxing.com/exam-ans/exam/test/reVersionTestStartNew?isphone=true#INNER",
            ["q17|ans17|0|cloze_question", "q17|ans17|0|cloze_question"],
        )
        self.assertFalse(worker._jump_via_answer_sheet(0, "", "考试模式"))

    def test_jump_via_answer_sheet_returns_true_when_no_start_and_sig_changed(self) -> None:
        worker = self._make_jump_worker(
            "https://mooc1-api.chaoxing.com/exam-ans/exam/test/reVersionTestStartNew?isphone=true#INNER",
            ["q17|ans17|0|cloze_question", "q1|ans1|0|first_question"],
        )
        self.assertTrue(worker._jump_via_answer_sheet(0, "", "考试模式"))

    def test_jump_via_answer_sheet_returns_true_when_url_start_matches_target(self) -> None:
        worker = self._make_jump_worker(
            "https://mooc1-api.chaoxing.com/exam-ans/exam/test/reVersionTestStartNew?start=0&isphone=true#INNER",
            ["q17|ans17|0|cloze_question", "q17|ans17|0|cloze_question"],
        )
        self.assertTrue(worker._jump_via_answer_sheet(0, "", "考试模式"))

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

    def test_extract_questions_js_supports_official_type_and_composite_types(self) -> None:
        js = build_extract_questions_js()
        self.assertIn("input[name^='type']:not([name^='typeName'])", js)
        self.assertIn("input[name^='typeName']", js)
        self.assertIn("完型填空（共", js)
        self.assertIn("阅读理解（共", js)
        self.assertIn("排序题（请按正确先后顺序返回选项字母数组）", js)
        self.assertIn("选词填空（请返回对应选项字母）", js)
        self.assertIn("clozeTextNewQuesItem[data-itemid]", js)
        self.assertIn("swiper-slide[data-itemid]", js)

    def test_fill_single_answer_js_supports_true_false_composite_sort_and_vocab(self) -> None:
        js = build_fill_single_answer_js("17", ["C"])
        # 判断题：优先读取 DOM 底层属性（兼容 true/false 与 A/B 两套模板），无底层属性时回退 true/false
        self.assertIn("readAttrToken", js)
        self.assertIn("v === 'TRUE'", js)
        self.assertIn("v === 'FALSE'", js)
        self.assertIn("token: 'true'", js)
        self.assertIn("token: 'false'", js)
        self.assertIn("judgeLike", js)
        self.assertIn("trueOrFalse", js)
        self.assertIn("judgeoption", js)
        # 复合子题分支（完型填空/阅读理解）
        self.assertIn("compositeSubSlides", js)
        self.assertIn("clozeTextNewQuesItem[data-itemid]", js)
        self.assertIn(".readListNav .swiper-slide", js)
        self.assertIn("复合题已作答", js)
        self.assertIn("splitSubAnswer", js)
        # 排序题：单元素箭头/分隔符/连续字母拆分，隐藏域保持原顺序不 sort
        self.assertIn("parseLetterSequence", js)
        self.assertIn("isSortQuestion", js)
        self.assertIn("isSortQuestion ? targetTokens.filter(Boolean).join('')", js)
        self.assertIn("→", js)
        # 选词填空：匹配 <cc> / .answerInfo / 去掉前缀字母后的正文
        self.assertIn("getCandBodyText", js)
        self.assertIn("cc, .answerInfo", js)
        self.assertIn("matchCandidateForOpt", js)

    def test_next_click_and_dismiss_js_confirm_unanswered_subquestion_modal(self) -> None:
        for js in (build_next_question_js(click=True), build_click_next_question_js(click=True)):
            self.assertIn("仍有小题未作答", js)
            self.assertIn("继续作答下一题", js)
            self.assertIn("小题未作答", js)
            self.assertIn("确定", js)
            self.assertIn("t.includes('取消')", js)
            self.assertIn("confirmNextIfModalShown", js)
            self.assertIn("setTimeout", js)
            self.assertIn("150", js)
        dismiss_js = build_dismiss_unanswered_subq_modal_js()
        self.assertIn("仍有小题未作答", dismiss_js)
        self.assertIn("继续作答下一题", dismiss_js)
        self.assertIn("确定", dismiss_js)
        self.assertIn("t.includes('取消')", dismiss_js)
        self.assertIn("dismissed: true", dismiss_js)
        self.assertIn("touchend", dismiss_js)
        self.assertIn("tap", dismiss_js)
        self.assertIn("_data", dismiss_js)
        self.assertIn("pointerdown", dismiss_js)
        self.assertNotIn("t === '取消'", dismiss_js)
        self.assertNotIn('t === "取消"', dismiss_js)

    def test_record_exam_entry_url_and_key_parsing(self) -> None:
        bridge = _DummyBridge()
        worker = self._make_worker(bridge)
        worker._exam_entry_urls = {}
        worker._current_url = ""
        worker._auto_login_attempted = False
        base = "https://mooc1-api.chaoxing.com/exam-ans/exam/test/reVersionTestStartNew?"
        entry = (
            base
            + "courseId=1&classId=2&source=0&tId=TID123&id=EXAM456&p=1&isphone=true&tag=1&ut=s#INNER"
        )
        with mock.patch("core.bridge.event_bus.publish"):
            worker.on_url_changed(entry)
        self.assertEqual(worker._exam_entry_urls.get(("TID123", "EXAM456")), entry)

        later = base + "tId=TID123&id=EXAM456&p=1&start=7&isphone=true#INNER"
        with mock.patch("core.bridge.event_bus.publish"):
            worker.on_url_changed(later)
        self.assertEqual(worker._exam_entry_urls.get(("TID123", "EXAM456")), entry)

        zero = base + "tId=TID999&id=EXAM888&p=1&start=0&isphone=true#INNER"
        worker._record_exam_entry_url(zero)
        self.assertEqual(worker._exam_entry_urls.get(("TID999", "EXAM888")), zero)

    def test_jump_to_first_by_url_returns_true_when_verified(self) -> None:
        base = "https://mooc1-api.chaoxing.com/exam-ans/exam/test/reVersionTestStartNew?"
        entry = base + "courseId=1&tId=T1&id=E1&p=1&isphone=true&tag=1#INNER"
        cur = base + "tId=T1&id=E1&p=1&start=7&isphone=true#INNER"
        bridge = _NavDummyBridge(url=cur, prev_found=False)
        worker = self._make_worker(bridge)
        worker._exam_entry_urls = {("T1", "E1"): entry}
        sigs = iter(["q8|ans8|0|old_question", "q1|ans1|0|first_question"])
        worker._peek_questions_snapshot = lambda: (1, next(sigs, "q1|ans1|0|first_question"))  # type: ignore[method-assign]
        worker._wait_for_question_change = mock.Mock(return_value="q1|ans1|0|first_question")  # type: ignore[method-assign]

        with mock.patch("core.bridge.event_bus.emit_log") as emit:
            ok = worker._jump_to_first_by_url("考试模式")
        self.assertTrue(ok)
        self.assertEqual(bridge.navigated, [entry])
        self.assertTrue(any("已通过地址直接跳回第 1 题" in str(c.args[0]) for c in emit.call_args_list))

    def test_jump_to_first_by_url_tries_all_candidates_and_fails(self) -> None:
        base = "https://mooc1-api.chaoxing.com/exam-ans/exam/test/reVersionTestStartNew?"
        entry = base + "courseId=1&tId=T1&id=E1&p=1&isphone=true&tag=1#INNER"
        cur = base + "tId=T1&id=E1&p=1&start=7&isphone=true#INNER"
        bridge = _NavDummyBridge(url=cur, prev_found=True)
        worker = self._make_worker(bridge)
        worker._exam_entry_urls = {("T1", "E1"): entry}
        worker._peek_questions_snapshot = lambda: (1, "q8|ans8|0|unchanged_question")  # type: ignore[method-assign]
        worker._wait_for_question_change = mock.Mock(return_value="")  # type: ignore[method-assign]

        with mock.patch("core.bridge.event_bus.emit_log") as emit:
            ok = worker._jump_to_first_by_url("考试模式")
        self.assertFalse(ok)
        self.assertEqual(len(bridge.navigated), 3)
        self.assertIn(entry, bridge.navigated)
        self.assertIn(base + "tId=T1&id=E1&p=1&start=0&isphone=true#INNER", bridge.navigated)
        self.assertIn(base + "tId=T1&id=E1&p=1&isphone=true#INNER", bridge.navigated)
        warn_msgs = [str(c.args[0]) for c in emit.call_args_list if c.kwargs.get("level") == "warning"]
        self.assertTrue(any("入口URL" in msg for msg in warn_msgs))

    def test_dismiss_unanswered_subq_modal_js_includes_diagnostics(self) -> None:
        js = build_dismiss_unanswered_subq_modal_js()
        self.assertIn("popHtml", js)
        self.assertIn("btnInfo", js)
        self.assertIn("outerHTML", js)
        self.assertIn(".slice(0, 800)", js)
        self.assertIn("className", js)
        self.assertIn("events", js)

    def test_dismiss_modal_logs_diagnostic_once_when_click_ineffective(self) -> None:
        bridge = _DummyBridge()
        payload = json.dumps(
            {
                "dismissed": True,
                "popHtml": "<div class='popDiv'>仍有小题未作答</div>",
                "btnInfo": {"tag": "a", "className": "ok", "onclick": "", "events": ["click"]},
            }
        )
        bridge.eval_js = mock.Mock(return_value=payload)
        worker = self._make_worker(bridge)
        worker._sleep_cancelable = lambda _s: True  # type: ignore[method-assign]
        with mock.patch("core.bridge.event_bus.emit_log") as emit, mock.patch(
            "core.bridge.time.monotonic", side_effect=[10.0, 10.5, 11.0]
        ):
            self.assertTrue(worker._dismiss_unanswered_subq_modal())
            self.assertTrue(worker._dismiss_unanswered_subq_modal())
            self.assertTrue(worker._dismiss_unanswered_subq_modal())
        diag_calls = [c for c in emit.call_args_list if "[弹窗诊断]" in str(c.args[0])]
        self.assertEqual(len(diag_calls), 1)
        self.assertEqual(diag_calls[0].kwargs.get("level"), "warning")
        self.assertIn("popHtml", str(diag_calls[0].args[0]))
        self.assertIn("btnInfo", str(diag_calls[0].args[0]))

    def test_jump_to_question_js_auto_confirms_unanswered_and_triggers_li_nav_revise(self) -> None:
        js = build_jump_to_question_js(0)
        self.assertIn("openConfirmHint", js)
        self.assertIn("__neoOpenConfirmHintWrapped", js)
        self.assertIn("__neoAutoConfirmUnansweredUntil", js)
        self.assertIn("未作答", js)
        self.assertIn("继续作答", js)
        self.assertIn("交卷", js)
        self.assertIn("li.nav-revise", js)
        self.assertIn("w.jQuery(li).trigger('click')", js)
        self.assertIn("w.revise(w.jQuery(li))", js)
        self.assertIn(".countDown", js)
        self.assertIn("#seconds", js)
        self.assertIn("#minutes", js)

    def test_exam_submit_js_supports_phone_preview_button_and_auto_confirms(self) -> None:
        js = build_exam_submit_js()
        self.assertIn(".handPaperBtn.submitExam", js)
        self.assertIn("a.submitExam", js)
        self.assertIn("a.handPaperBtn", js)
        self.assertIn("openConfirmHint", js)
        self.assertIn("__neoOpenConfirmHintWrapped", js)
        self.assertIn("__neoAutoConfirmAllUntil", js)
        self.assertIn("Date.now() + 5000", js)
        self.assertIn("clicked: true", js)

    def test_enter_exam_preview_js_uses_to_answer_sheet_and_wraps_confirm(self) -> None:
        js = build_enter_exam_preview_js()
        self.assertIn("toAnswerSheet", js)
        self.assertIn("typeof w.toAnswerSheet === 'function'", js)
        self.assertIn("openConfirmHint", js)
        self.assertIn("__neoOpenConfirmHintWrapped", js)
        self.assertIn("__neoAutoConfirmUnansweredUntil", js)
        self.assertIn(".answerSheetBox", js)
        self.assertIn(".answerIcon", js)
        self.assertIn("整卷预览", js)
        self.assertIn("查看全部", js)
        self.assertIn("交卷", js)
        self.assertIn("ok: true", js)
        self.assertIn("via:", js)

    def test_new_jump_preview_and_submit_js_syntax_with_node(self) -> None:
        node_bin = shutil.which("node")
        if not node_bin:
            self.skipTest("node not installed; skip JS syntax check")
        samples = {
            "jump.js": build_jump_to_question_js(0),
            "next_click.js": build_next_question_js(click=True),
            "next_probe.js": build_next_question_js(click=False),
            "prev_click.js": build_prev_question_js(click=True),
            "prev_probe.js": build_prev_question_js(click=False),
            "exam_submit.js": build_exam_submit_js(),
            "enter_preview.js": build_enter_exam_preview_js(),
        }
        with tempfile.TemporaryDirectory(prefix="neo_js_check_") as tmpdir:
            for name, code in samples.items():
                path = pathlib.Path(tmpdir) / name
                path.write_text(code, encoding="utf-8")
                proc = subprocess.run(
                    [node_bin, "--check", str(path)],
                    capture_output=True,
                    text=True,
                    encoding="utf-8",
                    errors="replace",
                    timeout=20,
                )
                self.assertEqual(proc.returncode, 0, f"{name} syntax error: {proc.stderr or proc.stdout}")

    def test_generated_js_syntax_is_valid_with_node_check(self) -> None:
        node_bin = shutil.which("node")
        if not node_bin:
            self.skipTest("node not installed; skip JS syntax check")
        samples = {
            "extract.js": build_extract_questions_js(),
            "fill.js": build_fill_single_answer_js("17", ["C", "C", "D", "B", "C"]),
            "next.js": build_next_question_js(click=True),
            "click_next.js": build_click_next_question_js(click=True),
            "dismiss.js": build_dismiss_unanswered_subq_modal_js(),
            "dom_diag_q.js": build_dom_diagnostic_snapshot_js(q_id="1", card_index=None, max_html_chars=6000),
            "dom_diag_page.js": build_dom_diagnostic_snapshot_js(q_id=None, card_index=None, max_html_chars=14000),
        }
        with tempfile.TemporaryDirectory(prefix="neo_js_check_") as tmpdir:
            for name, code in samples.items():
                path = pathlib.Path(tmpdir) / name
                path.write_text(code, encoding="utf-8")
                proc = subprocess.run(
                    [node_bin, "--check", str(path)],
                    capture_output=True,
                    text=True,
                    encoding="utf-8",
                    errors="replace",
                    timeout=20,
                )
                self.assertEqual(proc.returncode, 0, f"{name} syntax error: {proc.stderr or proc.stdout}")


if __name__ == "__main__":
    unittest.main()
