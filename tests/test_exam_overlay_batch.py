import json
import time
import unittest
from unittest.mock import patch

from core import ai_engine, exam_overlay_engine


class ExamOverlayBatchTests(unittest.TestCase):
    def test_subjective_question_keeps_fill_action_and_not_manual_required(self):
        raw = json.dumps(
            {
                "question_type": "计算题",
                "actions": [{"type": "fill", "node_id": 3, "text": "解：x = 1"}],
                "next_node_id": 5,
                "is_last_question": False,
                "summary": "计算题 x=1",
                "explanation": "1. 解得 x = 1",
            },
            ensure_ascii=False,
        )
        nodes = [
            {"id": 3, "text": "请输入答案", "editable": True},
            {"id": 5, "text": "下一题", "clickable": True},
        ]
        res = exam_overlay_engine.parse_exam_overlay_response(raw, nodes)
        self.assertTrue(res["ok"])
        self.assertEqual(len(res["actions"]), 1)
        self.assertEqual(res["actions"][0]["type"], "fill")
        self.assertEqual(res["actions"][0]["node_id"], 3)
        self.assertFalse(res["manual_required"])

    def test_submit_button_is_always_stripped(self):
        raw = json.dumps(
            {
                "question_type": "单选题",
                "actions": [{"type": "click", "node_id": 9, "text": ""}],
                "next_node_id": 9,
                "is_last_question": False,
                "summary": "交卷",
            },
            ensure_ascii=False,
        )
        nodes = [{"id": 9, "text": "交卷", "clickable": True}]
        res = exam_overlay_engine.parse_exam_overlay_response(raw, nodes)
        self.assertEqual(res["actions"], [])
        self.assertIsNone(res["next_node_id"])
        self.assertTrue(res["is_last_question"])

    def test_batch_start_poll_and_normalize(self):
        def fake_infer(questions, config, on_log=None, on_progress=None, should_stop=None, on_batch_ready=None, cache_meta=None):
            answers = {"1": ["B", "C", "D"], "2": ["CO2"], "3": "简答题纯文本答案"}
            if on_batch_ready:
                on_batch_ready(0, 1, questions, answers)
            if on_progress:
                on_progress(1, 1, len(answers), len(questions))
            return answers

        questions = [
            {"id": "1", "type": "多选题", "text": "鲁迅作品"},
            {"id": "2", "type": "填空题", "text": "二氧化碳化学式"},
            {"id": "3", "type": "简答题", "text": "TCP与UDP区别"},
        ]
        with patch.object(ai_engine, "run_ai_inference", side_effect=fake_infer):
            start_res = exam_overlay_engine.start_exam_overlay_batch(questions, {"ai_provider": "DeepSeek API"})
            self.assertTrue(start_res["ok"])
            job_id = start_res["job_id"]
            deadline = time.time() + 5.0
            status_res = {}
            while time.time() < deadline:
                status_res = exam_overlay_engine.get_exam_overlay_batch_status(job_id)
                if status_res.get("status") in ("done", "error", "cancelled"):
                    break
                time.sleep(0.05)

            self.assertEqual(status_res.get("status"), "done")
            self.assertEqual(status_res["answers"]["1"], ["B", "C", "D"])
            self.assertEqual(status_res["answers"]["2"], ["CO2"])
            self.assertEqual(status_res["answers"]["3"], ["简答题纯文本答案"])

    def test_multi_image_batch_and_multimodal_parts(self):
        captured = {}
        tiny_jpg_b64 = "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCAABAAEBAREA/8QAFAABAAAAAAAAAAAAAAAAAAAACf/EABQQAQAAAAAAAAAAAAAAAAAAAAD/2gAIAQEAAD8AVN//2Q=="
        tiny_png_b64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="

        def fake_infer(questions, config, on_log=None, on_progress=None, should_stop=None, on_batch_ready=None, cache_meta=None):
            captured["questions"] = questions
            captured["parts"] = ai_engine._build_deepseek_multimodal_content(questions)
            captured["prompt"] = ai_engine.build_text_prompt(questions, include_local_images=True)
            return {"20": ["A"], "39": ["A", "ACD", "对", "简答"]}

        questions = [
            {"id": "20", "type": "单选题", "text": "长图题", "images_b64": [tiny_jpg_b64, tiny_png_b64]},
            {"id": "39", "type": "阅读理解", "text": "复合混排题"},
        ]
        with patch.object(ai_engine, "run_ai_inference", side_effect=fake_infer):
            start_res = exam_overlay_engine.start_exam_overlay_batch(questions, {"ai_provider": "DeepSeek API"})
            self.assertTrue(start_res["ok"])
            job_id = start_res["job_id"]
            deadline = time.time() + 5.0
            status_res = {}
            while time.time() < deadline:
                status_res = exam_overlay_engine.get_exam_overlay_batch_status(job_id)
                if status_res.get("status") in ("done", "error", "cancelled"):
                    break
                time.sleep(0.05)

            self.assertEqual(status_res.get("status"), "done")
            self.assertEqual(status_res["answers"]["39"], ["A", "ACD", "对", "简答"])
            q20 = captured["questions"][0]
            self.assertEqual(len(q20["images"]), 2)
            self.assertEqual(len(q20["images_b64"]), 2)
            image_parts = [p for p in captured["parts"] if p.get("type") == "image_url"]
            self.assertEqual(len(image_parts), 2)
            self.assertTrue(image_parts[0]["image_url"]["url"].startswith("data:image/jpeg;base64,"))
            self.assertTrue(image_parts[1]["image_url"]["url"].startswith("data:image/png;base64,"))
            self.assertIn("q_20_2.png", captured["prompt"])


if __name__ == "__main__":
    unittest.main()
