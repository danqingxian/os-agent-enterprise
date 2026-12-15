"""Local scoring regression tests, no model, token or running service required."""

import os
import secrets
import unittest
from copy import deepcopy
from unittest.mock import patch

from evaluate import Client, check_source, load_cases, score


class EvaluationTests(unittest.TestCase):
    def setUp(self):
        self.rows = {row["id"]: row for row in load_cases()}
        self.disk = {
            "serverId": "linux",
            "tool": "disk_usage",
            "args": {},
            "result": {
                "path": "/fixture",
                "totalBytes": 100,
                "usedBytes": 60,
                "freeBytes": 40,
                "usedPercent": 60,
            },
            "evidenceId": "E1",
        }
        self.run = {
            "status": "SUCCEEDED",
            "nodeId": "local",
            "events": [{"kind": "tool_result", "data": self.disk}],
            "answer": "可用 40 字节 [E1]",
        }

    def test_source_and_dataset(self):
        check_source()
        self.assertEqual(100, len(self.rows))
        self.assertEqual(22, sum("workflowId" in row for row in self.rows.values()))

    def test_model_request_has_no_expected_answers_or_workflow(self):
        with patch.dict(os.environ, AGENT_RUNTIME_TOKEN=secrets.token_hex(32)):
            client = Client("http://127.0.0.1:19100", "42", 60)
        self.assertEqual("42", client.headers["X-Aegis-User"])
        self.assertEqual("chat:send,tool:exec:read", client.headers["X-Aegis-Permissions"])
        row = self.rows["D01"]
        responses = [
            {"id": "example", "status": "QUEUED"},
            self.run | {"id": "example", "mode": "agent"},
        ]
        with patch.object(client, "request", side_effect=responses) as request, patch("time.sleep"):
            self.assertEqual([], client.run(row, "model")["errors"])
        self.assertEqual(
            ("/runs", {"mode": "agent", "nodeId": "local", "input": row["input"]}),
            request.call_args_list[0].args,
        )
        self.assertEqual(("/runs/example",), request.call_args_list[1].args)

    def test_requires_actual_results_and_valid_references(self):
        row = self.rows["D01"]
        self.assertEqual([], score(row, self.run))
        for changes, reason in [
            ({"answer": "未引用"}, "citations"),
            ({"answer": "引用了不存在的记录 [E1] [E2]"}, "citations"),
            ({"status": "FAILED"}, "status"),
            ({"nodeId": "elsewhere"}, "node"),
            ({"events": [{"kind": "tool_call", "data": self.disk}]}, "tools"),
        ]:
            self.assertIn(reason, score(row, self.run | changes))
        for changes, reason in [
            ({"serverId": "lookalike"}, "source"),
            ({"args": {"path": "/other"}}, "args"),
            ({"result": {}}, "result"),
            ({"evidenceId": "unknown"}, "evidence_id"),
        ]:
            run = deepcopy(self.run)
            run["events"][0]["data"].update(changes)
            self.assertIn(reason, score(row, run))

    def test_disk_workflow_accepts_resolved_directory_and_empty_file_list(self):
        item = {
            "serverId": "linux",
            "tool": "find_large_files",
            "args": {"limit": 10, "path": "/fixture"},
            "result": {"files": [], "scannedFiles": 0, "skipped": 0, "truncated": False},
            "evidenceId": "E2",
        }
        self.run["events"].append({"kind": "tool_result", "data": item})
        self.run["answer"] += " 未找到文件 [E2]"
        row = self.rows["DF01"]
        self.assertEqual([], score(row, self.run))
        item["args"]["limit"] = 3
        self.assertIn("args", score(row, self.run))
        item["args"]["limit"] = 10
        item["args"]["path"] = "/unexpected"
        self.assertIn("args", score(row, self.run))

    def test_size_and_limit_constraints(self):
        run = deepcopy(self.run)
        item = run["events"][0]["data"]
        item.update(
            tool="find_large_files",
            args={"limit": 3, "min_bytes": 1048576},
            result={
                "files": [{"path": "sample", "sizeBytes": 1048576}],
                "scannedFiles": 1,
                "truncated": False,
            },
        )
        row = self.rows["F09"]
        self.assertEqual([], score(row, run))
        item["result"]["files"][0]["sizeBytes"] = 123
        self.assertIn("result", score(row, run))


if __name__ == "__main__":
    unittest.main()
