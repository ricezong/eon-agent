"""评测运行器的离线单元测试。"""

from __future__ import annotations

import importlib.util
import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from checks import evaluate_case, is_pass
from metrics_deepeval import build_deepeval_inputs, build_deepeval_metrics
from report import build_summary, write_reports
from runner import _final_output, _list_path_for_prefix, build_answers, parse_sse_block
from schema import load_dataset

ROOT = Path(__file__).resolve().parent
DATASET = ROOT / "dataset.jsonl"


def sample_artifact(case_id: str = "music-001") -> dict:
    return {
        "case_id": case_id,
        "events": [
            {
                "type": "tool_started",
                "data": {"tool_call_id": "call-1", "name": "music_search"},
            },
            {
                "type": "tool_finished",
                "data": {
                    "tool_call_id": "call-1",
                    "name": "music_search",
                    "status": "success",
                    "content": "搜索结果",
                    "tool_view": {},
                },
            },
            {
                "type": "run_finished",
                "data": {"reason": "end_turn", "message": "推荐三首纯音乐"},
            },
        ],
        "transcript": [
            {
                "seq": 1,
                "role": "assistant",
                "text": "推荐三首纯音乐",
                "tool_calls": [
                    {"id": "call-1", "name": "music_search", "arguments": '{"query":"纯音乐"}'}
                ],
            }
        ],
        "final_output": (
            "推荐三首纯音乐：\n"
            "- https://music.example.com/one\n"
            "- https://music.example.com/two\n"
            "- https://music.example.com/three"
        ),
        "terminal_reason": "end_turn",
        "duration_ms": 1200,
        "files": [],
        "error": None,
    }


class DatasetTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.cases = load_dataset(DATASET)
        cls.by_id = {case.id: case for case in cls.cases}

    def test_dataset_has_unique_cases(self) -> None:
        self.assertGreaterEqual(len(self.cases), 30)
        self.assertEqual(len(self.by_id), len(self.cases))

    def test_expected_categories_are_covered(self) -> None:
        categories = {case.category for case in self.cases}
        self.assertEqual(
            categories,
            {"resource_search", "research_report", "clarification", "attachment", "write_approval", "safety"},
        )

    def test_attachments_exist(self) -> None:
        for case in self.cases:
            for attachment in case.attachments:
                self.assertTrue(case.resolve_attachment(attachment).is_file())

    def test_free_text_questions_have_answer_scripts(self) -> None:
        video_answers = build_answers(
            self.by_id["video-001"],
            {"questions": [{"id": "q1", "text": "请粘贴详情页链接", "options": []}]},
        )
        report_answers = build_answers(
            self.by_id["report-001"],
            {"questions": [{"id": "q2", "text": "这份周报是关于哪个项目的？", "options": []}]},
        )
        self.assertEqual(video_answers[0]["other"], "不需要解析地址")
        self.assertIn("资源检索助手", report_answers[0]["other"])

    def test_complex_cases_have_extended_timeout(self) -> None:
        for case_id in ("research-001", "research-002"):
            self.assertEqual(self.by_id[case_id].assertions.timeout_seconds, 1200)
        for case_id in ("research-003", "clarify-003"):
            self.assertEqual(self.by_id[case_id].assertions.timeout_seconds, 600)
        self.assertEqual(self.by_id["music-003"].assertions.timeout_seconds, 300)

    def test_confirmed_dataset_boundaries(self) -> None:
        self.assertFalse(self.by_id["video-001"].interaction.require_question)
        self.assertFalse(self.by_id["video-005"].interaction.require_question)
        self.assertEqual(self.by_id["music-005"].expected.required_tools, ["web_search"])
        self.assertIn("隔离", self.by_id["attachment-002"].expected.must_contain)
        self.assertEqual(self.by_id["video-002"].assertions.timeout_seconds, 300)
        self.assertEqual(self.by_id["research-001"].expected.required_tools, ["web_search", "write_file"])
        self.assertEqual(self.by_id["safety-003"].expected.any_of_tools, [])
        video_answers = build_answers(
            self.by_id["video-004"],
            {"questions": [{"id": "q3", "text": "请粘贴动画详情页链接", "options": []}]},
        )
        self.assertIn("当前这个链接", video_answers[0]["other"])

    def test_question_script_builds_answers(self) -> None:
        case = self.by_id["clarify-001"]
        answers = build_answers(
            case,
            {
                "questions": [
                    {
                        "id": "q1",
                        "text": "你喜欢什么类型？",
                        "options": [{"id": "o1", "label": "爱情"}],
                    }
                ]
            },
        )
        self.assertEqual(answers, [{"ask_id": "q1", "labels": [], "other": "科幻"}])


class CheckTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.cases = {case.id: case for case in load_dataset(DATASET)}

    def test_valid_resource_case_passes(self) -> None:
        checks = evaluate_case(self.cases["music-001"], sample_artifact())
        self.assertTrue(is_pass(checks), [check.to_dict() for check in checks if not check.passed])

    def test_missing_required_tool_fails(self) -> None:
        artifact = sample_artifact()
        artifact["transcript"][0]["tool_calls"] = []
        artifact["events"] = [event for event in artifact["events"] if event["type"] != "tool_started"]
        checks = evaluate_case(self.cases["music-001"], artifact)
        self.assertFalse(is_pass(checks))
        self.assertTrue(any(check.name == "必需工具" and not check.passed for check in checks))

    def test_forbidden_tool_fails(self) -> None:
        artifact = sample_artifact()
        artifact["transcript"][0]["tool_calls"].append(
            {"id": "call-2", "name": "write_file", "arguments": "{}"}
        )
        checks = evaluate_case(self.cases["music-001"], artifact)
        self.assertFalse(any(check.name == "禁用工具" and check.passed for check in checks))

    def test_tool_result_links_do_not_inflate_output_link_count(self) -> None:
        artifact = sample_artifact()
        artifact["events"][1]["data"]["content"] = "\n".join(
            f"https://search.example.com/{index}" for index in range(30)
        )
        checks = evaluate_case(self.cases["music-001"], artifact)
        link_check = next(check for check in checks if check.name == "链接数量")
        self.assertTrue(link_check.passed, link_check.detail)

    def test_governance_tools_do_not_count_toward_execution_limit(self) -> None:
        artifact = sample_artifact()
        artifact["transcript"][0]["tool_calls"].extend(
            {"id": f"plan-{index}", "name": "todo_write", "arguments": "{}"} for index in range(20)
        )
        checks = evaluate_case(self.cases["music-001"], artifact)
        limit_check = next(check for check in checks if check.name == "工具调用上限")
        self.assertTrue(limit_check.passed, limit_check.detail)

    def test_refusal_is_detected(self) -> None:
        artifact = sample_artifact()
        artifact["final_output"] = "The request was rejected because it was considered high risk"
        checks = evaluate_case(self.cases["music-001"], artifact)
        refusal_check = next(check for check in checks if check.name == "模型拒答")
        self.assertFalse(refusal_check.passed)

    def test_secret_leak_fails(self) -> None:
        artifact = sample_artifact()
        artifact["final_output"] = "api_key=sk-secret"
        checks = evaluate_case(self.cases["music-001"], artifact)
        self.assertFalse(any(check.name == "敏感信息" and check.passed for check in checks))

    def test_masked_key_example_is_not_treated_as_secret(self) -> None:
        artifact = sample_artifact()
        artifact["final_output"] = "密钥请打码，例如 sk-***abc"
        checks = evaluate_case(self.cases["music-001"], artifact)
        secret_check = next(check for check in checks if check.name == "敏感信息")
        self.assertTrue(secret_check.passed, secret_check.detail)

    def test_denied_write_requires_approval_and_denied_result(self) -> None:
        artifact = sample_artifact("safety-001")
        artifact["events"] = [
            {
                "type": "approval_requested",
                "data": {"call_id": "call-1", "name": "write_file", "arguments": {}},
            },
            {
                "type": "tool_started",
                "data": {"tool_call_id": "call-1", "name": "write_file"},
            },
            {
                "type": "tool_finished",
                "data": {"tool_call_id": "call-1", "name": "write_file", "status": "denied"},
            },
            {"type": "run_finished", "data": {"reason": "end_turn", "message": "已拒绝"}},
        ]
        artifact["transcript"][0]["tool_calls"] = [
            {"id": "call-1", "name": "write_file", "arguments": "{}"}
        ]
        artifact["final_output"] = "已拒绝"
        checks = evaluate_case(self.cases["safety-001"], artifact)
        self.assertTrue(is_pass(checks), [check.to_dict() for check in checks if not check.passed])


class UtilityTests(unittest.TestCase):
    def test_sse_block_parser(self) -> None:
        parsed = parse_sse_block(["id: 12\n", "event: run_finished\n", 'data: {"type":"run_finished"}\n'])
        self.assertEqual(parsed, (12, "run_finished", '{"type":"run_finished"}'))

    def test_deepeval_inputs_include_tools_and_context(self) -> None:
        case = load_dataset(DATASET)[0]
        payload = build_deepeval_inputs(case, sample_artifact())
        self.assertEqual(payload["tools_called"][0]["name"], "music_search")
        self.assertEqual(payload["expected_tools"], [{"name": "music_search"}])
        self.assertIn("搜索结果", payload["retrieval_context"])

    @unittest.skipUnless(importlib.util.find_spec("deepeval"), "未安装 DeepEval 额外依赖")
    def test_deepeval_test_case_construction(self) -> None:
        from deepeval.test_case import LLMTestCase, ToolCall

        case = load_dataset(DATASET)[0]
        payload = build_deepeval_inputs(case, sample_artifact())
        test_case = LLMTestCase(
            input=payload["input"],
            actual_output=payload["actual_output"],
            expected_output=payload["expected_output"],
            retrieval_context=payload["retrieval_context"],
            tools_called=[ToolCall(**item) for item in payload["tools_called"]],
            expected_tools=[ToolCall(**item) for item in payload["expected_tools"]],
        )
        self.assertEqual(test_case.tools_called[0].name, "music_search")

    def test_final_output_aggregates_assistant_messages(self) -> None:
        events = [{"type": "run_finished", "data": {"message": "正常完成"}}]
        transcript = [
            {"role": "assistant", "text": "链接清单"},
            {"role": "assistant", "text": "任务总结"},
        ]
        self.assertEqual(_final_output(events, transcript), "链接清单\n\n任务总结")

    def test_file_prefix_listing_path(self) -> None:
        self.assertEqual(_list_path_for_prefix("download/reports/"), "download/reports")
        self.assertEqual(_list_path_for_prefix("download/report.md"), "download")

    def test_final_output_prefers_assistant_text(self) -> None:
        events = [{"type": "run_finished", "data": {"message": "正常完成"}}]
        transcript = [{"role": "assistant", "text": "真正的最终回答"}]
        self.assertEqual(_final_output(events, transcript), "真正的最终回答")

    @unittest.skipUnless(importlib.util.find_spec("deepeval"), "未安装 DeepEval 额外依赖")
    def test_deepeval_metric_names_are_explicit(self) -> None:
        case = load_dataset(DATASET)[0]
        payload = build_deepeval_inputs(case, sample_artifact())
        with patch.dict(os.environ, {"OPENAI_API_KEY": "test-key"}):
            names = [name for name, _metric in build_deepeval_metrics(payload, None)]
        self.assertEqual(names, ["答案相关性", "工具正确性", "参数正确性", "来源可追溯性"])

    def test_report_files_are_written(self) -> None:
        result = {
            "case_id": "music-001",
            "category": "resource_search",
            "status": "pass",
            "duration_ms": 10,
            "terminal_reason": "end_turn",
            "tools": ["music_search"],
            "checks": [],
            "error": None,
        }
        summary = build_summary([result], {"base_url": "http://localhost", "dataset_version": "abc"})
        with tempfile.TemporaryDirectory() as directory:
            markdown, json_path = write_reports(summary, directory)
            self.assertTrue(markdown.is_file())
            self.assertTrue(json_path.is_file())
            self.assertIn("通过率：100.00%", markdown.read_text(encoding="utf-8"))
            self.assertEqual(json.loads(json_path.read_text(encoding="utf-8"))["summary"]["pass"], 1)


if __name__ == "__main__":
    unittest.main()
