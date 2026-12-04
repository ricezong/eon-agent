"""eon-agent 最小评测运行器。

基础模式只使用 Python 标准库：调用聊天接口、读取 SSE、自动处理问答和审批、
拉取会话记录、执行确定性检查并生成报告。
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from collections import Counter
from collections.abc import Iterable, Iterator
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from checks import evaluate_case, is_pass
from metrics_deepeval import run_deepeval
from report import build_summary, utc_now, write_reports
from schema import AnswerRule, DatasetCase, DatasetError, load_dataset


class EvalError(RuntimeError):
    """评测执行错误。"""


class ApiClient:
    def __init__(self, base_url: str, token: str, timeout_seconds: float) -> None:
        self.base_url = base_url.rstrip("/")
        self.token = token
        self.timeout_seconds = timeout_seconds

    def _headers(self, extra: dict[str, str] | None = None) -> dict[str, str]:
        headers = {"Authorization": f"Bearer {self.token}"}
        if extra:
            headers.update(extra)
        return headers

    def _request(
        self,
        method: str,
        path: str,
        *,
        json_body: dict[str, Any] | None = None,
        raw_body: bytes | None = None,
        headers: dict[str, str] | None = None,
        timeout: float | None = None,
    ) -> Any:
        request_headers = self._headers(headers)
        data: bytes | None = raw_body
        if json_body is not None:
            data = json.dumps(json_body, ensure_ascii=False).encode("utf-8")
            request_headers["Content-Type"] = "application/json"
        request = urllib.request.Request(
            self.base_url + path,
            data=data,
            headers=request_headers,
            method=method,
        )
        try:
            with urllib.request.urlopen(request, timeout=timeout or self.timeout_seconds) as response:
                body = response.read()
                if not body:
                    return None
                return json.loads(body.decode("utf-8"))
        except urllib.error.HTTPError as exc:
            detail = exc.read().decode("utf-8", errors="replace")[:1000]
            raise EvalError(f"HTTP {exc.code} {path}: {detail}") from exc
        except urllib.error.URLError as exc:
            raise EvalError(f"请求失败 {path}: {exc.reason}") from exc
        except TimeoutError as exc:
            raise EvalError(f"请求超时 {path}") from exc

    def health(self) -> dict[str, Any]:
        result = self._request("GET", "/api/v1/health", timeout=10)
        if not isinstance(result, dict) or result.get("status") not in {"UP", "DEGRADED"}:
            raise EvalError(f"健康检查响应异常: {result}")
        return result

    def _upload(
        self,
        path: Path,
        attachment: Any,
        session_id: str | None,
        headers: dict[str, str],
    ) -> dict[str, Any]:
        boundary = "----eon-eval-" + uuid.uuid4().hex
        chunks: list[bytes] = []
        if session_id:
            chunks.extend(
                [
                    f"--{boundary}\r\n".encode(),
                    b'Content-Disposition: form-data; name="session_id"\r\n\r\n',
                    session_id.encode("utf-8"),
                    b"\r\n",
                ]
            )
        chunks.extend(
            [
                f"--{boundary}\r\n".encode(),
                (
                    'Content-Disposition: form-data; name="file"; '
                    f'filename="{attachment.filename}"\r\n'
                ).encode(),
                f"Content-Type: {attachment.content_type}\r\n\r\n".encode(),
                path.read_bytes(),
                b"\r\n",
                f"--{boundary}--\r\n".encode(),
            ]
        )
        result = self._request(
            "POST",
            "/api/v1/uploads",
            raw_body=b"".join(chunks),
            headers={**headers, "Content-Type": f"multipart/form-data; boundary={boundary}"},
        )
        if not isinstance(result, dict) or not result.get("path"):
            raise EvalError(f"上传响应异常: {result}")
        return result

    def chat(
        self,
        case: DatasetCase,
        *,
        run_id: str,
        repeat_index: int,
        dataset_version: str,
        app_version: str,
    ) -> dict[str, Any]:
        headers = {
            "X-Eval-Run-Id": run_id,
            "X-Eval-Case-Id": case.id,
            "X-Eval-Repeat": str(repeat_index),
            "X-Eval-Dataset-Version": dataset_version,
            "X-Eval-App-Version": app_version,
        }
        # 发送前上传：附件先落盘建会话与引用，再按引用受理对话
        session_id: str | None = None
        uploads: list[str] = []
        for attachment in case.attachments:
            path = case.resolve_attachment(attachment)
            ref = self._upload(path, attachment, session_id, headers)
            session_id = ref["session_id"]
            uploads.append(ref["path"])
        payload: dict[str, Any] = {"message": case.input, "uploads": uploads}
        if session_id:
            payload["session_id"] = session_id
        result = self._request("POST", "/api/v1/chat", json_body=payload, headers=headers)
        if not isinstance(result, dict) or not result.get("session_id"):
            raise EvalError(f"聊天受理响应异常: {result}")
        return result

    def open_sse(self, session_id: str, last_event_id: int) -> Any:
        headers = self._headers(
            {
                "Accept": "text/event-stream",
                "Last-Event-ID": str(last_event_id),
            }
        )
        request = urllib.request.Request(
            self.base_url + f"/api/v1/sessions/{session_id}/events",
            headers=headers,
            method="GET",
        )
        return urllib.request.urlopen(request, timeout=self.timeout_seconds)

    def session_detail(self, session_id: str) -> dict[str, Any]:
        result = self._request("GET", f"/api/v1/sessions/{session_id}?limit=500")
        if not isinstance(result, dict):
            raise EvalError(f"会话详情响应异常: {result}")
        return result

    def full_transcript(self, session_id: str) -> list[dict[str, Any]]:
        detail = self.session_detail(session_id)
        by_seq = {int(message["seq"]): message for message in detail.get("messages", [])}
        before = detail.get("next_before_seq")
        while before is not None:
            page = self._request(
                "GET",
                f"/api/v1/sessions/{session_id}?limit=500&before_seq={int(before)}",
            )
            if not isinstance(page, dict):
                raise EvalError(f"会话历史分页响应异常: {page}")
            for message in page.get("messages", []):
                by_seq[int(message["seq"])] = message
            before = page.get("next_before_seq")
        return [by_seq[seq] for seq in sorted(by_seq)]

    def answer(self, session_id: str, question_id: str, answers: list[dict[str, Any]]) -> None:
        self._request(
            "POST",
            f"/api/v1/sessions/{session_id}/answer",
            json_body={"question_id": question_id, "answers": answers},
        )

    def approve(self, session_id: str, call_id: str, allowed: bool) -> None:
        self._request(
            "POST",
            f"/api/v1/sessions/{session_id}/approvals/{urllib.parse.quote(call_id, safe='')}",
            json_body={"allowed": allowed},
        )

    def files(self, session_id: str, path: str) -> list[dict[str, Any]]:
        result = self._request(
            "GET",
            f"/api/v1/sessions/{session_id}/files/list?path={urllib.parse.quote(path, safe='')}",
        )
        if not isinstance(result, list):
            raise EvalError(f"文件列表响应异常: {result}")
        return result

    def delete_session(self, session_id: str) -> None:
        self._request("DELETE", f"/api/v1/sessions/{session_id}")


def parse_sse_block(lines: Iterable[str]) -> tuple[int | None, str | None, str] | None:
    event_id: int | None = None
    event_name: str | None = None
    data_lines: list[str] = []
    for raw in lines:
        line = raw.rstrip("\r\n")
        if not line:
            continue
        if line.startswith(":"):
            continue
        if line.startswith("id:"):
            value = line[3:].strip()
            event_id = int(value) if value.isdigit() else None
        elif line.startswith("event:"):
            event_name = line[6:].strip()
        elif line.startswith("data:"):
            data_lines.append(line[5:].lstrip(" "))
    if not data_lines:
        return None
    return event_id, event_name, "\n".join(data_lines)


def iter_sse_blocks(response: Any, deadline: float) -> Iterator[tuple[int | None, str | None, str]]:
    buffer: list[str] = []
    while time.monotonic() < deadline:
        raw = response.readline(1024 * 1024)
        if not raw:
            break
        line = raw.decode("utf-8", errors="replace")
        if line in {"\n", "\r\n"}:
            parsed = parse_sse_block(buffer)
            buffer.clear()
            if parsed is not None:
                yield parsed
        else:
            buffer.append(line)
    if time.monotonic() >= deadline:
        raise EvalError("事件流读取超过总体截止时间")
    parsed = parse_sse_block(buffer)
    if parsed is not None:
        yield parsed


def _match_rule(question_text: str, rules: list[AnswerRule]) -> AnswerRule | None:
    for rule in rules:
        if rule.contains in question_text:
            return rule
    return None


def build_answers(case: DatasetCase, data: dict[str, Any]) -> list[dict[str, Any]]:
    answers: list[dict[str, Any]] = []
    for ask in data.get("questions", []):
        rule = _match_rule(str(ask.get("text", "")), case.interaction.answer_script)
        if rule is not None:
            labels = rule.labels
            other = rule.other
        elif case.interaction.fallback == "first_option" and ask.get("options"):
            labels = [str(ask["options"][0]["label"])]
            other = None
        elif case.interaction.answer_default is not None:
            labels = []
            other = case.interaction.answer_default
        else:
            raise EvalError(f"问题没有匹配的回答脚本: {ask.get('text')}")
        item: dict[str, Any] = {"ask_id": ask.get("id"), "labels": labels}
        if other:
            item["other"] = other
        answers.append(item)
    return answers


def _list_path_for_prefix(prefix: str) -> str:
    if prefix.endswith("/"):
        return prefix.rstrip("/")
    normalized = prefix.rstrip("/")
    if "/" not in normalized:
        return "download"
    return normalized.rsplit("/", 1)[0]


def _final_output(events: list[dict[str, Any]], transcript: list[dict[str, Any]]) -> str:
    texts = [
        str(message["text"])
        for message in transcript
        if message.get("role") == "assistant" and message.get("text")
    ]
    if texts:
        return "\n\n".join(texts)
    for event in reversed(events):
        if event.get("type") == "run_finished":
            message = str(event.get("data", {}).get("message", ""))
            if message:
                return message
    return ""


def run_case(
    client: ApiClient,
    case: DatasetCase,
    *,
    run_id: str,
    repeat_index: int,
    dataset_version: str,
    app_version: str,
    timeout_seconds: float,
    delete_session: bool,
    with_deepeval: bool,
) -> tuple[dict[str, Any], dict[str, Any]]:
    started_monotonic = time.monotonic()
    started_at = utc_now()
    artifact: dict[str, Any] = {
        "case_id": case.id,
        "category": case.category,
        "repeat_index": repeat_index,
        "run_id": run_id,
        "started_at": started_at,
        "session_id": None,
        "events": [],
        "transcript": [],
        "files": [],
        "terminal_reason": None,
        "final_output": "",
        "duration_ms": 0,
        "error": None,
        "scores": {},
    }
    effective_timeout = case.assertions.timeout_seconds or timeout_seconds
    deadline = started_monotonic + effective_timeout
    last_event_id = 0
    reconnect_count = 0
    finished = False
    answered_questions: set[str] = set()
    resolved_approvals: set[str] = set()

    try:
        accepted = client.chat(
            case,
            run_id=run_id,
            repeat_index=repeat_index,
            dataset_version=dataset_version,
            app_version=app_version,
        )
        session_id = str(accepted["session_id"])
        artifact["session_id"] = session_id

        while not finished and time.monotonic() < deadline and reconnect_count <= 3:
            reset_seen = False
            try:
                with client.open_sse(session_id, last_event_id) as response:
                    for event_id, _event_name, payload in iter_sse_blocks(response, deadline):
                        try:
                            event = json.loads(payload)
                        except json.JSONDecodeError as exc:
                            raise EvalError(f"事件 JSON 无效: {payload[:200]}") from exc
                        if not isinstance(event, dict):
                            raise EvalError("事件必须是对象")
                        if event_id is not None:
                            if event_id <= last_event_id:
                                continue
                            last_event_id = event_id
                        artifact["events"].append(event)
                        event_type = event.get("type")
                        data = event.get("data", {}) if isinstance(event.get("data"), dict) else {}

                        if event_type == "stream_reset":
                            reset_seen = True
                            break
                        if event_type == "question_asked":
                            question_id = str(data.get("question_id", ""))
                            if question_id and question_id not in answered_questions:
                                client.answer(session_id, question_id, build_answers(case, data))
                                answered_questions.add(question_id)
                        elif event_type == "approval_requested":
                            call_id = str(data.get("call_id", ""))
                            if call_id and call_id not in resolved_approvals:
                                tool_name = str(data.get("name", ""))
                                allowed = case.interaction.allow_destructive and tool_name in case.interaction.allowed_tools
                                client.approve(session_id, call_id, allowed)
                                resolved_approvals.add(call_id)
                        elif event_type == "run_finished":
                            artifact["terminal_reason"] = data.get("reason")
                            finished = True
                            break
            except urllib.error.HTTPError as exc:
                detail = exc.read().decode("utf-8", errors="replace")[:500]
                raise EvalError(f"事件流 HTTP {exc.code}: {detail}") from exc
            except (urllib.error.URLError, TimeoutError) as exc:
                if reconnect_count >= 3:
                    raise EvalError(f"事件流连接失败: {exc}") from exc

            if finished:
                break
            reconnect_count += 1
            if reset_seen:
                detail = client.session_detail(session_id)
                if not detail.get("running"):
                    break
                last_event_id = 0
            if reconnect_count <= 3:
                time.sleep(min(reconnect_count, 3))

        artifact["transcript"] = client.full_transcript(session_id)
        artifact["final_output"] = _final_output(artifact["events"], artifact["transcript"])
        if not finished and artifact["terminal_reason"] is None:
            detail = client.session_detail(session_id)
            artifact["terminal_reason"] = "incomplete"
            if not detail.get("running"):
                artifact["error"] = "事件流结束但未收到 run_finished"
        if case.assertions.file_prefix:
            artifact["files"] = client.files(session_id, _list_path_for_prefix(case.assertions.file_prefix))
    except Exception as exc:  # noqa: BLE001 - 单用例失败不能中断整批评测。
        artifact["error"] = str(exc)
    finally:
        artifact["duration_ms"] = round((time.monotonic() - started_monotonic) * 1000)
        artifact["finished_at"] = utc_now()

    checks = evaluate_case(case, artifact)
    artifact["checks"] = [check.to_dict() for check in checks]
    if with_deepeval and not artifact["error"]:
        try:
            artifact["scores"] = run_deepeval(case, artifact)
        except Exception as exc:  # noqa: BLE001 - 第三方评测库异常需要转为用例错误。
            artifact["error"] = f"DeepEval 评分失败: {exc}"
    status = "error" if artifact["error"] else ("pass" if is_pass(checks) else "fail")
    result = {
        "case_id": case.id,
        "category": case.category,
        "repeat_index": repeat_index,
        "status": status,
        "started_at": started_at,
        "finished_at": artifact["finished_at"],
        "session_id": artifact["session_id"],
        "duration_ms": artifact["duration_ms"],
        "terminal_reason": artifact["terminal_reason"],
        "tools": sorted(
            {
                str(call.get("name"))
                for message in artifact["transcript"]
                for call in (message.get("tool_calls", []) or [])
                if call.get("name")
            }
        ),
        "checks": artifact["checks"],
        "scores": artifact["scores"],
        "error": artifact["error"],
    }
    if delete_session and artifact["session_id"]:
        try:
            client.delete_session(artifact["session_id"])
            artifact["session_deleted"] = True
        except Exception as exc:  # noqa: BLE001 - 清理失败不能覆盖评测结果。
            artifact["session_delete_error"] = str(exc)
    return result, artifact


def dataset_version(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()[:12]


def select_cases(cases: list[DatasetCase], selected: list[str] | None, limit: int | None) -> list[DatasetCase]:
    if selected:
        wanted = set(selected)
        missing = wanted - {case.id for case in cases}
        if missing:
            raise EvalError(f"用例不存在: {sorted(missing)}")
        cases = [case for case in cases if case.id in wanted]
    if limit is not None:
        cases = cases[:limit]
    return cases


def dry_run(cases: list[DatasetCase], version: str) -> None:
    categories = Counter(case.category for case in cases)
    print(f"数据集版本: {version}")
    print(f"用例数量: {len(cases)}")
    for category, count in sorted(categories.items()):
        print(f"  {category}: {count}")
    print("附件校验: 通过")
    print("未调用 eon-agent 服务。")


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="eon-agent 最小评测运行器")
    parser.add_argument("--base-url", default=os.getenv("EON_EVAL_BASE_URL", "http://127.0.0.1:8080"))
    parser.add_argument("--token", default=os.getenv("EON_EVAL_TOKEN", ""))
    parser.add_argument("--dataset", default=str(Path(__file__).with_name("dataset.jsonl")))
    parser.add_argument("--output", default="")
    parser.add_argument("--case", action="append", default=[], help="只运行指定用例，可重复")
    parser.add_argument("--limit", type=int, default=None)
    parser.add_argument("--repeat", type=int, default=int(os.getenv("EON_EVAL_REPEAT", "1")))
    parser.add_argument("--timeout", type=float, default=float(os.getenv("EON_EVAL_TIMEOUT_SECONDS", "180")))
    parser.add_argument("--app-version", default=os.getenv("EON_EVAL_APP_VERSION", "unknown"))
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--skip-health", action="store_true")
    parser.add_argument("--delete-sessions", action="store_true")
    parser.add_argument("--with-deepeval", action="store_true")
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    if args.repeat < 1:
        print("--repeat 必须大于等于 1", file=sys.stderr)
        return 2
    if args.timeout <= 0:
        print("--timeout 必须大于 0", file=sys.stderr)
        return 2

    dataset_path = Path(args.dataset).resolve()
    try:
        cases = select_cases(load_dataset(dataset_path), args.case, args.limit)
    except (DatasetError, EvalError, OSError, ValueError) as exc:
        print(f"数据集错误: {exc}", file=sys.stderr)
        return 2
    version = dataset_version(dataset_path)
    if args.dry_run:
        dry_run(cases, version)
        return 0
    if not args.token:
        print("缺少身份凭证，请设置 EON_EVAL_TOKEN 或 --token", file=sys.stderr)
        return 2

    run_id = datetime.now(UTC).strftime("%Y%m%dT%H%M%SZ") + "-" + uuid.uuid4().hex[:8]
    output_dir = Path(args.output) if args.output else Path(__file__).with_name("runs") / run_id
    case_dir = output_dir / "cases"
    case_dir.mkdir(parents=True, exist_ok=True)
    client = ApiClient(args.base_url, args.token, args.timeout)
    if not args.skip_health:
        try:
            client.health()
        except EvalError as exc:
            print(f"服务不可用: {exc}", file=sys.stderr)
            return 2

    results: list[dict[str, Any]] = []
    for case in cases:
        for repeat_index in range(1, args.repeat + 1):
            result, artifact = run_case(
                client,
                case,
                run_id=run_id,
                repeat_index=repeat_index,
                dataset_version=version,
                app_version=args.app_version,
                timeout_seconds=args.timeout,
                delete_session=args.delete_sessions,
                with_deepeval=args.with_deepeval,
            )
            artifact_path = case_dir / f"{case.id}-r{repeat_index}.json"
            artifact_path.write_text(json.dumps(artifact, ensure_ascii=False, indent=2), encoding="utf-8")
            result["artifact_path"] = str(artifact_path.resolve())
            results.append(result)
            print(
                f"{result['status'].upper():5} {case.id} r{repeat_index} "
                f"{result['duration_ms']}ms {result['terminal_reason'] or '-'}"
            )

    metadata = {
        "run_id": run_id,
        "started_at": results[0].get("started_at", utc_now()) if results else utc_now(),
        "finished_at": utc_now(),
        "base_url": args.base_url,
        "app_version": args.app_version,
        "dataset_path": str(dataset_path),
        "dataset_version": version,
        "repeat": args.repeat,
    }
    summary = build_summary(results, metadata)
    markdown_path, json_path = write_reports(summary, output_dir)
    stats = summary["summary"]
    print(
        f"\n完成: {stats['total']} 用例，通过 {stats['pass']}，失败 {stats['fail']}，"
        f"异常 {stats['error']}，通过率 {stats['pass_rate']:.2%}"
    )
    print(f"报告: {markdown_path.resolve()}")
    print(f"摘要: {json_path.resolve()}")
    return 0 if stats["fail"] == 0 and stats["error"] == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
