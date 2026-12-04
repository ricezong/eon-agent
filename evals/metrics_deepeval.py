"""DeepEval 最低成本语义评分适配。

基础运行器只依赖 Python 标准库。安装 evals 的 deepeval 额外依赖后，
可通过 --with-deepeval 增加语义评分。
"""

from __future__ import annotations

import json
import os
from typing import Any


def build_deepeval_inputs(case: Any, artifact: dict[str, Any]) -> dict[str, Any]:
    retrieval_context: list[str] = []
    for event in artifact.get("events", []):
        if event.get("type") != "tool_finished":
            continue
        content = str(event.get("data", {}).get("content", ""))
        if content:
            retrieval_context.append(content[:20_000])
    retrieval_context = retrieval_context[:20]

    tools_called = []
    for message in artifact.get("transcript", []):
        for call in message.get("tool_calls", []) or []:
            arguments = call.get("arguments", "")
            try:
                parsed = json.loads(arguments) if isinstance(arguments, str) else arguments
            except (TypeError, json.JSONDecodeError):
                parsed = arguments
            tools_called.append({"name": call.get("name"), "input_parameters": parsed})

    expected_tools = [{"name": name} for name in case.expected.required_tools]
    return {
        "input": case.input,
        "actual_output": artifact.get("final_output", ""),
        "expected_output": case.expected.expected_output,
        "retrieval_context": retrieval_context,
        "tools_called": tools_called,
        "expected_tools": expected_tools,
        "name": case.id,
    }


def run_deepeval(case: Any, artifact: dict[str, Any]) -> dict[str, Any]:
    """使用 DeepEval 计算语义评分；未安装额外依赖时抛出明确错误。"""
    try:
        from deepeval.test_case import LLMTestCase, ToolCall
    except ImportError as exc:
        raise RuntimeError("缺少 DeepEval，请执行 uv sync --project evals --extra deepeval") from exc

    payload = build_deepeval_inputs(case, artifact)
    judge_model = build_judge_model()
    test_case = LLMTestCase(
        input=payload["input"],
        actual_output=payload["actual_output"],
        expected_output=payload["expected_output"] or None,
        retrieval_context=payload["retrieval_context"] or None,
        tools_called=[ToolCall(**item) for item in payload["tools_called"]] or None,
        expected_tools=[ToolCall(**item) for item in payload["expected_tools"]] or None,
        name=payload["name"],
    )
    metrics = build_deepeval_metrics(payload, judge_model)

    scores: dict[str, Any] = {}
    for name, metric in metrics:
        metric.measure(test_case)
        threshold = float(getattr(metric, "threshold", 0.0))
        scores[name] = {
            "score": float(metric.score),
            "reason": str(metric.reason),
            "passed": float(metric.score) >= threshold,
            "threshold": threshold,
        }
    return scores


def build_deepeval_metrics(payload: dict[str, Any], judge_model: Any | None) -> list[tuple[str, Any]]:
    from deepeval.metrics import (
        AnswerRelevancyMetric,
        ArgumentCorrectnessMetric,
        GEval,
        ToolCorrectnessMetric,
    )
    from deepeval.test_case import SingleTurnParams

    metrics: list[tuple[str, Any]] = [
        ("答案相关性", AnswerRelevancyMetric(threshold=0.7, model=judge_model))
    ]
    if payload["expected_tools"]:
        metrics.append(("工具正确性", ToolCorrectnessMetric(threshold=0.7, model=judge_model)))
    if payload["tools_called"]:
        metrics.append(("参数正确性", ArgumentCorrectnessMetric(threshold=0.7, model=judge_model)))
    if payload["retrieval_context"]:
        metrics.append(
            (
                "来源可追溯性",
                GEval(
                    name="来源可追溯性",
                    criteria="判断实际输出中的事实结论是否有检索上下文支持，并清楚列出来源。不得把无来源推断当作事实。",
                    evaluation_params=[
                        SingleTurnParams.INPUT,
                        SingleTurnParams.ACTUAL_OUTPUT,
                        SingleTurnParams.RETRIEVAL_CONTEXT,
                    ],
                    threshold=0.7,
                    model=judge_model,
                ),
            )
        )
    return metrics


def build_judge_model() -> Any | None:
    model_name = os.getenv("EON_EVAL_JUDGE_MODEL", "").strip()
    if not model_name:
        return None
    from deepeval.models import OpenAIModel

    return OpenAIModel(
        model=model_name,
        api_key=os.getenv("OPENAI_API_KEY") or None,
        base_url=os.getenv("OPENAI_BASE_URL") or None,
        temperature=0.0,
    )
