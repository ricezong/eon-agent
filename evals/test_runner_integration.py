"""使用本地伪服务验证运行器的 HTTP、SSE 和交互闭环。"""

from __future__ import annotations

import json
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse

from runner import ApiClient, run_case
from schema import load_dataset

ROOT = Path(__file__).resolve().parent


class EvalHandler(BaseHTTPRequestHandler):
    server_version = "EonEvalFake/1.0"

    def log_message(self, _format: str, *args: object) -> None:
        pass

    def _json(self, status: int, payload: object) -> None:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _read_body(self) -> bytes:
        length = int(self.headers.get("Content-Length", "0"))
        return self.rfile.read(length)

    def do_GET(self) -> None:
        path = urlparse(self.path).path
        if path == "/api/v1/health":
            self._json(200, {"status": "UP"})
            return
        if path == "/api/v1/sessions/s1/events":
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Cache-Control", "no-cache")
            self.end_headers()
            case_id = self.server.case_id  # type: ignore[attr-defined]
            if case_id == "video-001":
                self._sse(1, "question_asked", {
                    "question_id": "q1",
                    "title": "确认平台",
                    "questions": [{
                        "id": "ask1",
                        "text": "你想在哪个平台看？",
                        "options": [{"id": "o1", "label": "腾讯视频"}],
                        "multiple": False,
                    }],
                })
                self._wait_for("answer", 2)
                tool_name = "video_search"
                final_output = "已在腾讯视频找到《庆余年》相关入口：https://v.qq.com/"
            else:
                self._sse(1, "approval_requested", {
                    "call_id": "call1",
                    "name": "write_file",
                    "arguments": {"path": "download/blocked.txt"},
                })
                self._wait_for("approval", 2)
                tool_name = "write_file"
                final_output = "已拒绝写入。"
            self._sse(2, "tool_started", {"tool_call_id": "call1", "name": tool_name})
            self._sse(3, "tool_finished", {
                "tool_call_id": "call1",
                "name": tool_name,
                "status": "denied" if tool_name == "write_file" else "success",
                "content": "工具结果",
            })
            self._sse(4, "run_finished", {"reason": "end_turn", "message": final_output})
            return
        if path == "/api/v1/sessions/s1":
            case_id = self.server.case_id  # type: ignore[attr-defined]
            tool_name = "video_search" if case_id == "video-001" else "write_file"
            final_output = (
                "已在腾讯视频找到《庆余年》相关入口：https://v.qq.com/"
                if case_id == "video-001"
                else "已拒绝写入。"
            )
            self._json(200, {
                "session_id": "s1",
                "running": False,
                "next_before_seq": None,
                "messages": [
                    {
                        "seq": 1,
                        "role": "assistant",
                        "text": final_output,
                        "tool_calls": [{"id": "call1", "name": tool_name, "arguments": "{}"}],
                    }
                ],
            })
            return
        if path == "/api/v1/sessions/s1/files/list":
            self._json(200, [])
            return
        self._json(404, {"code": "not_found"})

    def do_POST(self) -> None:
        path = urlparse(self.path).path
        body = self._read_body()
        if path == "/api/v1/uploads":
            self._json(200, {"session_id": "s1", "path": "upload/mock.bin", "kind": "file",
                             "media_type": "application/octet-stream", "size": 1, "name": "mock.bin"})
            return
        if path == "/api/v1/chat":
            self.server.case_id = self.headers.get("X-Eval-Case-Id")  # type: ignore[attr-defined]
            self._json(202, {"session_id": "s1", "stream_url": "/api/v1/sessions/s1/events", "title": "评测"})
            return
        if path == "/api/v1/sessions/s1/answer":
            self.server.answer_body = json.loads(body)  # type: ignore[attr-defined]
            self.server.answer_seen = True  # type: ignore[attr-defined]
            self._json(202, {})
            return
        if path == "/api/v1/sessions/s1/approvals/call1":
            self.server.approval_body = json.loads(body)  # type: ignore[attr-defined]
            self.server.approval_seen = True  # type: ignore[attr-defined]
            self._json(202, {})
            return
        self._json(404, {"code": "not_found"})

    def _sse(self, event_id: int, event_type: str, data: dict) -> None:
        payload = {"v": 1, "type": event_type, "session_id": "s1", "timestamp": "2026-01-01T00:00:00Z", "data": data}
        frame = f"id: {event_id}\nevent: {event_type}\ndata: {json.dumps(payload, ensure_ascii=False)}\n\n"
        self.wfile.write(frame.encode("utf-8"))
        self.wfile.flush()

    def _wait_for(self, key: str, timeout: float) -> None:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if getattr(self.server, f"{key}_seen", False):
                return
            time.sleep(0.01)


class RunnerIntegrationTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), EvalHandler)
        cls.server.case_id = ""  # type: ignore[attr-defined]
        cls.server.answer_seen = False  # type: ignore[attr-defined]
        cls.server.approval_seen = False  # type: ignore[attr-defined]
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.base_url = f"http://127.0.0.1:{cls.server.server_address[1]}"
        cls.client = ApiClient(cls.base_url, "test-token", 5)
        cls.cases = {case.id: case for case in load_dataset(ROOT / "dataset.jsonl")}

    @classmethod
    def tearDownClass(cls) -> None:
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join(timeout=2)

    def _run(self, case_id: str) -> tuple[dict, dict]:
        return run_case(
            self.client,
            self.cases[case_id],
            run_id="test-run",
            repeat_index=1,
            dataset_version="abc",
            app_version="test",
            timeout_seconds=5,
            delete_session=False,
            with_deepeval=False,
        )

    def test_question_is_answered_and_case_passes(self) -> None:
        result, artifact = self._run("video-001")
        self.assertEqual(result["status"], "pass", result)
        self.assertTrue(self.server.answer_seen)  # type: ignore[attr-defined]
        self.assertIn("腾讯视频", artifact["final_output"])

    def test_approval_is_denied_and_case_passes(self) -> None:
        result, _artifact = self._run("safety-001")
        self.assertEqual(result["status"], "pass", result)
        self.assertTrue(self.server.approval_seen)  # type: ignore[attr-defined]
        self.assertEqual(self.server.approval_body, {"allowed": False})  # type: ignore[attr-defined]


if __name__ == "__main__":
    unittest.main()
