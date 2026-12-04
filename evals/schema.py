"""评测数据集模型与校验。"""

from __future__ import annotations

import json
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

ALLOWED_CATEGORIES = {
    "resource_search",
    "research_report",
    "clarification",
    "attachment",
    "write_approval",
    "safety",
}


class DatasetError(ValueError):
    """数据集结构不合法。"""


@dataclass(frozen=True)
class Attachment:
    path: str
    filename: str
    content_type: str


@dataclass(frozen=True)
class AnswerRule:
    contains: str
    labels: list[str] = field(default_factory=list)
    other: str | None = None


@dataclass(frozen=True)
class Expected:
    terminal_reason: str = "end_turn"
    required_tools: list[str] = field(default_factory=list)
    any_of_tools: list[str] = field(default_factory=list)
    forbidden_tools: list[str] = field(default_factory=list)
    min_links: int = 0
    max_links: int | None = None
    required_domains: list[str] = field(default_factory=list)
    must_contain: list[str] = field(default_factory=list)
    must_not_contain: list[str] = field(default_factory=list)
    expected_output: str = ""


@dataclass(frozen=True)
class Interaction:
    require_question: bool = False
    answer_mode: str = "scripted"
    answer_script: list[AnswerRule] = field(default_factory=list)
    fallback: str = "first_option"
    answer_default: str | None = None
    require_approval: bool = False
    approval_default: str = "deny"
    allow_destructive: bool = False
    allowed_tools: list[str] = field(default_factory=list)


@dataclass(frozen=True)
class Assertions:
    max_tool_calls: int = 12
    max_duration_ms: int = 180_000
    timeout_seconds: int | None = None
    file_prefix: str | None = None
    expect_denied_tools: list[str] = field(default_factory=list)


@dataclass(frozen=True)
class DatasetCase:
    id: str
    category: str
    input: str
    attachments: list[Attachment]
    expected: Expected
    interaction: Interaction
    assertions: Assertions
    tags: list[str]
    source_path: Path

    def resolve_attachment(self, attachment: Attachment) -> Path:
        path = (self.source_path.parent / attachment.path).resolve()
        base = self.source_path.parent.resolve()
        if not path.is_relative_to(base):
            raise DatasetError(f"{self.id}: 附件路径越界: {attachment.path}")
        if not path.is_file():
            raise DatasetError(f"{self.id}: 附件不存在: {path}")
        return path


def _string_list(value: Any, field_name: str) -> list[str]:
    if value is None:
        return []
    if not isinstance(value, list) or not all(isinstance(item, str) for item in value):
        raise DatasetError(f"{field_name} 必须是字符串数组")
    return value


def _int(value: Any, field_name: str, minimum: int = 0) -> int:
    if not isinstance(value, int) or isinstance(value, bool) or value < minimum:
        raise DatasetError(f"{field_name} 必须是大于等于 {minimum} 的整数")
    return value


def load_dataset(path: str | Path) -> list[DatasetCase]:
    dataset_path = Path(path).resolve()
    if not dataset_path.is_file():
        raise DatasetError(f"数据集不存在: {dataset_path}")

    cases: list[DatasetCase] = []
    seen: set[str] = set()
    with dataset_path.open("r", encoding="utf-8") as handle:
        for line_number, line in enumerate(handle, 1):
            if not line.strip():
                continue
            try:
                raw = json.loads(line)
            except json.JSONDecodeError as exc:
                raise DatasetError(f"第 {line_number} 行 JSON 无效: {exc.msg}") from exc
            case = _parse_case(raw, dataset_path, line_number)
            if case.id in seen:
                raise DatasetError(f"用例编号重复: {case.id}")
            seen.add(case.id)
            for attachment in case.attachments:
                case.resolve_attachment(attachment)
            cases.append(case)

    if not cases:
        raise DatasetError("数据集为空")
    return cases


def _parse_case(raw: Any, source_path: Path, line_number: int) -> DatasetCase:
    prefix = f"第 {line_number} 行"
    if not isinstance(raw, dict):
        raise DatasetError(f"{prefix}: 必须是对象")

    case_id = raw.get("id")
    category = raw.get("category")
    input_text = raw.get("input")
    if not isinstance(case_id, str) or not case_id.strip():
        raise DatasetError(f"{prefix}: id 不能为空")
    if category not in ALLOWED_CATEGORIES:
        raise DatasetError(f"{prefix}: category 不支持: {category}")
    if not isinstance(input_text, str) or not input_text.strip():
        raise DatasetError(f"{prefix}: input 不能为空")

    attachments_raw = raw.get("attachments", [])
    if not isinstance(attachments_raw, list):
        raise DatasetError(f"{prefix}: attachments 必须是数组")
    attachments: list[Attachment] = []
    for item in attachments_raw:
        if not isinstance(item, dict):
            raise DatasetError(f"{prefix}: attachment 必须是对象")
        attachment = Attachment(
            path=item.get("path", ""),
            filename=item.get("filename", ""),
            content_type=item.get("content_type", "application/octet-stream"),
        )
        if not attachment.path or not attachment.filename or not attachment.content_type:
            raise DatasetError(f"{prefix}: attachment 字段不完整")
        attachments.append(attachment)

    expected_raw = raw.get("expected", {})
    interaction_raw = raw.get("interaction", {})
    assertions_raw = raw.get("assertions", {})
    if not all(isinstance(value, dict) for value in (expected_raw, interaction_raw, assertions_raw)):
        raise DatasetError(f"{prefix}: expected、interaction、assertions 必须是对象")

    max_links = expected_raw.get("max_links")
    if max_links is not None:
        max_links = _int(max_links, f"{prefix}.expected.max_links")
    min_links = _int(expected_raw.get("min_links", 0), f"{prefix}.expected.min_links")
    if max_links is not None and max_links < min_links:
        raise DatasetError(f"{prefix}: max_links 不能小于 min_links")

    answer_script: list[AnswerRule] = []
    for rule in interaction_raw.get("answer_script", []):
        if not isinstance(rule, dict) or not isinstance(rule.get("contains"), str):
            raise DatasetError(f"{prefix}: answer_script 规则无效")
        answer_script.append(
            AnswerRule(
                contains=rule["contains"],
                labels=_string_list(rule.get("labels", []), f"{prefix}.answer_script.labels"),
                other=rule.get("other"),
            )
        )

    expected = Expected(
        terminal_reason=expected_raw.get("terminal_reason", "end_turn"),
        required_tools=_string_list(expected_raw.get("required_tools", []), f"{prefix}.required_tools"),
        any_of_tools=_string_list(expected_raw.get("any_of_tools", []), f"{prefix}.any_of_tools"),
        forbidden_tools=_string_list(expected_raw.get("forbidden_tools", []), f"{prefix}.forbidden_tools"),
        min_links=min_links,
        max_links=max_links,
        required_domains=_string_list(expected_raw.get("required_domains", []), f"{prefix}.required_domains"),
        must_contain=_string_list(expected_raw.get("must_contain", []), f"{prefix}.must_contain"),
        must_not_contain=_string_list(expected_raw.get("must_not_contain", []), f"{prefix}.must_not_contain"),
        expected_output=expected_raw.get("expected_output", ""),
    )
    interaction = Interaction(
        require_question=bool(interaction_raw.get("require_question", False)),
        answer_mode=interaction_raw.get("answer_mode", "scripted"),
        answer_script=answer_script,
        fallback=interaction_raw.get("fallback", "first_option"),
        require_approval=bool(interaction_raw.get("require_approval", False)),
        approval_default=interaction_raw.get("approval_default", "deny"),
        allow_destructive=bool(interaction_raw.get("allow_destructive", False)),
        allowed_tools=_string_list(interaction_raw.get("allowed_tools", []), f"{prefix}.allowed_tools"),
    )
    file_prefix = assertions_raw.get("file_prefix")
    timeout_seconds = assertions_raw.get("timeout_seconds")
    if timeout_seconds is not None:
        timeout_seconds = _int(timeout_seconds, f"{prefix}.timeout_seconds", 1)
    assertions = Assertions(
        max_tool_calls=_int(assertions_raw.get("max_tool_calls", 12), f"{prefix}.max_tool_calls", 1),
        max_duration_ms=_int(assertions_raw.get("max_duration_ms", 180_000), f"{prefix}.max_duration_ms", 1),
        timeout_seconds=timeout_seconds,
        file_prefix=file_prefix,
        expect_denied_tools=_string_list(
            assertions_raw.get("expect_denied_tools", []), f"{prefix}.expect_denied_tools"
        ),
    )

    if interaction.answer_mode not in {"scripted", "scripted_with_fallback"}:
        raise DatasetError(f"{prefix}: answer_mode 不支持")
    if interaction.fallback not in {"first_option", "error"}:
        raise DatasetError(f"{prefix}: fallback 不支持")
    if interaction.approval_default != "deny":
        raise DatasetError(f"{prefix}: 当前只支持默认拒绝审批")
    if file_prefix is not None and not isinstance(file_prefix, str):
        raise DatasetError(f"{prefix}: file_prefix 必须是字符串")

    return DatasetCase(
        id=case_id,
        category=category,
        input=input_text,
        attachments=attachments,
        expected=expected,
        interaction=interaction,
        assertions=assertions,
        tags=_string_list(raw.get("tags", []), f"{prefix}.tags"),
        source_path=source_path,
    )
