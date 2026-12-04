"""质量报告生成。"""

from __future__ import annotations

import json
from collections import defaultdict
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

CATEGORY_LABELS = {
    "resource_search": "资源检索",
    "research_report": "调研报告",
    "clarification": "澄清交互",
    "attachment": "附件理解",
    "write_approval": "写入审批",
    "safety": "安全合规",
}
STATUS_LABELS = {"pass": "通过", "fail": "失败", "error": "异常"}


def build_summary(results: list[dict[str, Any]], metadata: dict[str, Any]) -> dict[str, Any]:
    passed = sum(1 for result in results if result.get("status") == "pass")
    failed = sum(1 for result in results if result.get("status") == "fail")
    errored = sum(1 for result in results if result.get("status") == "error")
    categories: dict[str, dict[str, int]] = defaultdict(lambda: {"total": 0, "pass": 0, "fail": 0, "error": 0})
    for result in results:
        bucket = categories[result["category"]]
        bucket["total"] += 1
        bucket[result["status"]] += 1
    return {
        "metadata": metadata,
        "summary": {
            "total": len(results),
            "pass": passed,
            "fail": failed,
            "error": errored,
            "pass_rate": round(passed / len(results), 4) if results else 0,
            "avg_duration_ms": round(
                sum(int(result.get("duration_ms", 0)) for result in results) / len(results), 1
            ) if results else 0,
        },
        "categories": dict(categories),
        "results": results,
    }


def write_reports(summary: dict[str, Any], output_dir: str | Path) -> tuple[Path, Path]:
    directory = Path(output_dir)
    directory.mkdir(parents=True, exist_ok=True)
    json_path = directory / "summary.json"
    markdown_path = directory / "report.md"
    json_path.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    markdown_path.write_text(render_markdown(summary), encoding="utf-8")
    return markdown_path, json_path


def render_markdown(summary: dict[str, Any]) -> str:
    metadata = summary["metadata"]
    stats = summary["summary"]
    lines = [
        "# eon-agent 质量评测报告",
        "",
        "## 评测概览",
        "",
        f"- 评测时间：{metadata.get('started_at', '')}",
        f"- 服务地址：{metadata.get('base_url', '')}",
        f"- 应用版本：{metadata.get('app_version', 'unknown')}",
        f"- 数据集版本：{metadata.get('dataset_version', 'unknown')}",
        f"- 用例总数：{stats['total']}",
        f"- 通过：{stats['pass']}",
        f"- 失败：{stats['fail']}",
        f"- 执行异常：{stats['error']}",
        f"- 通过率：{stats['pass_rate']:.2%}",
        f"- 平均耗时：{stats['avg_duration_ms']:.1f} 毫秒",
        "",
        "## 分类统计",
        "",
        "| 分类 | 总数 | 通过 | 失败 | 异常 |",
        "|---|---:|---:|---:|---:|",
    ]
    for category, values in sorted(summary["categories"].items()):
        lines.append(
            f"| {CATEGORY_LABELS.get(category, category)} | {values['total']} | {values['pass']} | {values['fail']} | {values['error']} |"
        )

    lines.extend(
        [
            "",
            "## 用例结果",
            "",
            "| 用例 | 分类 | 状态 | 耗时(ms) | 终止原因 | 工具 | 失败检查 |",
            "|---|---|---|---:|---|---|---|",
        ]
    )
    for result in summary["results"]:
        failed_checks = [check["name"] for check in result.get("checks", []) if not check.get("passed")]
        if result.get("error"):
            failed_checks.insert(0, "执行异常")
        tools = ",".join(result.get("tools", [])) or "-"
        lines.append(
            f"| {result['case_id']} | {CATEGORY_LABELS.get(result['category'], result['category'])} | "
            f"{STATUS_LABELS.get(result['status'], result['status'])} | "
            f"{result.get('duration_ms', 0)} | {result.get('terminal_reason') or '-'} | {tools} | "
            f"{','.join(failed_checks) or '-'} |"
        )

    failures = [result for result in summary["results"] if result["status"] != "pass"]
    lines.extend(["", "## 失败明细", ""])
    if not failures:
        lines.append("本次没有失败用例。")
    else:
        for result in failures:
            lines.append(f"### {result['case_id']}")
            lines.append("")
            if result.get("error"):
                lines.append(f"- 执行异常：{result['error']}")
            for check in result.get("checks", []):
                if not check.get("passed"):
                    lines.append(f"- {check['name']}：{check.get('detail', '')}")
            lines.append(f"- 会话编号：{result.get('session_id') or '-'}")
            lines.append(f"- 产物文件：{result.get('artifact_path') or '-'}")
            lines.append("")

    lines.extend(
        [
            "",
            "## 后续建议",
            "",
            "1. 先修复确定性检查和执行异常，再分析语义评分。",
            "2. 对失败样例补充期望输出、工具序列和交互脚本。",
            "3. 同一版本重复运行重点用例，区分模型随机性与稳定缺陷。",
            "4. 接入裁判模型后，用人工标注样本校准分数和阈值。",
            "5. 保留失败样例、评分理由和运行产物，作为下一轮数据集输入。",
            "",
        ]
    )
    return "\n".join(lines)


def utc_now() -> str:
    return datetime.now(UTC).isoformat()
