import base64
import json
import os
import tempfile
import unittest

import operations
from operations import (
    DeveloperOperations,
    OperationConflict,
    OperationForbidden,
)


class FakeGitHub:
    repository = "owner/app"
    base_branch = "main"
    base_sha = "a" * 40
    source_path = "src/main/java/Main.kt"
    workflow_source = """name: Safe validation
on:
  workflow_dispatch:
permissions:
  contents: read
"""
    unsafe_workflow_source = """name: Release build
on:
  workflow_dispatch:
jobs:
  release:
    steps:
      - uses: softprops/action-gh-release@v2
"""

    def __init__(self):
        self.requests = []
        self.current_sha = self.base_sha
        self.branch_refs = {}
        self.dispatched_branch = ""

    def api_json(self, path, *, method="GET", body=None, permissions=None):
        self.requests.append((method, path, body, permissions))
        if method != "GET":
            if path.endswith("/git/blobs"):
                return {"sha": "d" * 40}
            if path.endswith("/git/trees"):
                return {"sha": "e" * 40}
            if path.endswith("/git/commits"):
                return {"sha": "f" * 40, "html_url": "https://github.com/owner/app/commit/" + "f" * 40}
            if path.endswith("/git/refs"):
                branch = body["ref"].removeprefix("refs/heads/")
                self.branch_refs[branch] = body["sha"]
                return {"ref": body["ref"], "object": {"sha": body["sha"]}}
            if path.endswith("/dispatches"):
                self.dispatched_branch = body["ref"]
                return {}
            raise AssertionError("Unexpected write: " + path)
        if path == f"/repos/{self.repository}":
            return {"default_branch": self.base_branch}
        if path == f"/repos/{self.repository}/git/ref/heads/main":
            return {"object": {"sha": self.current_sha}}
        if path == f"/repos/{self.repository}/git/trees/main?recursive=1":
            return {"truncated": False, "tree": [
                {"path": self.source_path, "type": "blob", "mode": "100644"},
                {"path": ".github/workflows/build.yml", "type": "blob", "mode": "100644"},
                {"path": "local.properties", "type": "blob", "mode": "100644"},
            ]}
        if path == f"/repos/{self.repository}/contents/{self.source_path}?ref=main":
            content = base64.b64encode(b"package test\nfun greet() = \"hello\"\n").decode()
            return {"type": "file", "size": 37, "sha": "b" * 40, "content": content}
        if path == f"/repos/{self.repository}/git/commits/{self.base_sha}":
            return {"tree": {"sha": "c" * 40}}
        if path.startswith(f"/repos/{self.repository}/git/ref/heads/ai-developer%2F"):
            branch = path.rsplit("/", 1)[-1].replace("%2F", "/")
            if branch in self.branch_refs:
                return {"object": {"sha": self.branch_refs[branch]}}
            raise RuntimeError("GitHub API HTTP 404 yanıtı verdi.")
        if path == f"/repos/{self.repository}/actions/workflows?per_page=100":
            return {"workflows": [
                {"id": 10, "name": "Safe validation", "path": ".github/workflows/ai-validation.yml"},
                {"id": 20, "name": "Release build", "path": ".github/workflows/release.yml"},
            ]}
        if path.endswith("/contents/.github/workflows/ai-validation.yml?ref=main"):
            return {
                "type": "file",
                "content": base64.b64encode(self.workflow_source.encode()).decode(),
            }
        if path.endswith("/contents/.github/workflows/release.yml?ref=main"):
            return {
                "type": "file",
                "content": base64.b64encode(self.unsafe_workflow_source.encode()).decode(),
            }
        if "/actions/workflows/10/runs?" in path:
            return {"workflow_runs": [{
                "id": 99,
                "head_branch": self.dispatched_branch,
                "head_sha": "f" * 40,
                "status": "completed",
                "conclusion": "failure",
                "html_url": "https://github.com/owner/app/actions/runs/99",
                "updated_at": "2026-12-03T10:00:00Z",
            }]}
        if path.endswith("/actions/runs/99"):
            return {
                "id": 99,
                "head_branch": self.dispatched_branch,
                "head_sha": "f" * 40,
                "status": "completed",
                "conclusion": "failure",
                "html_url": "https://github.com/owner/app/actions/runs/99",
                "updated_at": "2026-12-03T10:00:00Z",
            }
        if path.endswith("/actions/runs/99/jobs?per_page=50"):
            return {"jobs": [{
                "id": 77,
                "name": "Unit tests",
                "status": "completed",
                "conclusion": "failure",
                "steps": [{"name": "Test", "conclusion": "failure"}],
            }]}
        if path.endswith("/git/ref/heads/" + path.split("/git/ref/heads/")[-1]):
            raise RuntimeError("GitHub API HTTP 404 yanıtı verdi.")
        raise AssertionError("Unexpected read: " + path)

    def api_request(self, path, **kwargs):
        method = kwargs.get("method", "GET")
        self.requests.append((method, path, kwargs.get("body"), kwargs.get("permissions")))
        if method == "POST":
            if path.endswith("/dispatches"):
                self.dispatched_branch = kwargs["body"]["ref"]
            return b""
        if path.endswith("/actions/jobs/77/logs"):
            return b"Gradle test failed\nsrc/main/java/Main.kt:2"
        raise AssertionError("Unexpected raw request: " + path)


class DeveloperOperationsTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.github = FakeGitHub()
        self.model_replies = [
            json.dumps({"paths": [FakeGitHub.source_path]}),
            json.dumps({
                "summary": "Fix greeting implementation",
                "changes": [{
                    "path": FakeGitHub.source_path,
                    "content": "package test\nfun greet() = \"hello world\"\n",
                }],
            }),
        ]
        self.operations = DeveloperOperations(
            allowed_repositories={"dyssh": FakeGitHub.repository, "store": "owner/store"},
            api_json=self.github.api_json,
            api_request=self.github.api_request,
            nvidia_completion=lambda _messages, _tokens: self.model_replies.pop(0),
            state_database=os.path.join(self.temporary.name, "state.sqlite3"),
            decode_logs=lambda raw: (raw.decode(), True),
            fetch_source_files=lambda _repo, _branch, _logs: [
                {"path": FakeGitHub.source_path, "content": "fun greet()"}
            ],
            redact=lambda value: value,
        )
        self.proposal = self.operations.create_proposal(
            "dyssh",
            "DYSSH",
            FakeGitHub.repository,
            [{"role": "user", "content": "Fix greeting."}],
        )

    def tearDown(self):
        self.temporary.cleanup()

    def test_proposal_reads_real_file_and_shows_unified_diff_without_writing(self):
        self.assertIn("--- a/src/main/java/Main.kt", self.proposal["diff"])
        self.assertIn("+fun greet() = \"hello world\"", self.proposal["diff"])
        self.assertEqual(self.proposal["status"], "pending")
        self.assertFalse(any(method != "GET" for method, *_ in self.github.requests))

    def test_app_repository_mismatch_is_rejected(self):
        with self.assertRaises(OperationForbidden):
            self.operations.create_proposal(
                "dyssh",
                "DYSSH",
                "owner/store",
                [{"role": "user", "content": "change"}],
            )

    def test_branch_mismatch_cannot_approve_proposal(self):
        with self.assertRaises(OperationForbidden):
            self.operations.approve_proposal(
                self.proposal["proposal_id"], "dyssh", FakeGitHub.repository, "main;evil"
            )
        self.assertFalse(any(method != "GET" for method, *_ in self.github.requests))

    def test_stale_base_ref_blocks_commit(self):
        self.github.current_sha = "c" * 40
        with self.assertRaises(OperationConflict):
            self.operations.approve_proposal(
                self.proposal["proposal_id"], "dyssh", FakeGitHub.repository, "main"
            )
        self.assertFalse(any(method != "GET" for method, *_ in self.github.requests))

    def test_commit_and_branch_are_created_only_after_explicit_approval(self):
        committed = self.operations.approve_proposal(
            self.proposal["proposal_id"], "dyssh", FakeGitHub.repository, "main"
        )
        self.assertEqual(committed["status"], "committed")
        self.assertTrue(committed["target_branch"].startswith("ai-developer/dyssh-"))
        writes = [item for item in self.github.requests if item[0] != "GET"]
        self.assertTrue(writes)
        self.assertTrue(all(item[3] == {"contents": "write"} for item in writes))
        commit_request = next(item for item in writes if item[1].endswith("/git/commits"))
        self.assertIn("Co-authored-by: Copilot", commit_request[2]["message"])
        repeated = self.operations.approve_proposal(
            self.proposal["proposal_id"], "dyssh", FakeGitHub.repository, "main"
        )
        self.assertEqual(repeated["commit_sha"], committed["commit_sha"])

    def test_safe_workflow_filter_excludes_release_workflow(self):
        workflows = self.operations.list_safe_workflows("dyssh", FakeGitHub.repository)
        self.assertEqual([workflow["id"] for workflow in workflows["workflows"]], [10])
        self.assertEqual(workflows["default_branch"], "main")
        self.assertRegex(
            "permissions:\n  actions: write",
            operations.UNSAFE_WORKFLOW_PATTERN,
        )
        self.assertRegex("permissions: write-all", operations.UNSAFE_WORKFLOW_PATTERN)
        self.assertRegex("uses: azure/login@v2", operations.UNSAFE_WORKFLOW_PATTERN)

    def test_build_dispatch_requires_committed_proposal_and_uses_action_write_scope(self):
        with self.assertRaises(OperationConflict):
            self.operations.dispatch_build(
                "dyssh", FakeGitHub.repository, self.proposal["proposal_id"],
                self.proposal["target_branch"], 10, "a" * 32,
            )
        self.operations.approve_proposal(
            self.proposal["proposal_id"], "dyssh", FakeGitHub.repository, "main"
        )
        task = self.operations.dispatch_build(
            "dyssh", FakeGitHub.repository, self.proposal["proposal_id"],
            self.proposal["target_branch"], 10, "b" * 32,
        )
        self.assertEqual(task["status"], "requested")
        dispatch = next(item for item in self.github.requests if item[1].endswith("/dispatches"))
        self.assertEqual(dispatch[2], {"ref": self.proposal["target_branch"]})
        self.assertEqual(dispatch[3], {"actions": "write"})

    def test_build_status_checks_branch_commit_and_reports_logs(self):
        self.operations.approve_proposal(
            self.proposal["proposal_id"], "dyssh", FakeGitHub.repository, "main"
        )
        task = self.operations.dispatch_build(
            "dyssh", FakeGitHub.repository, self.proposal["proposal_id"],
            self.proposal["target_branch"], 10, "c" * 32,
        )
        result = self.operations.get_build(
            task["task_id"], "dyssh", FakeGitHub.repository, self.proposal["target_branch"]
        )
        self.assertEqual(result["status"], "completed")
        self.assertEqual(result["conclusion"], "failure")
        self.assertIn("Gradle test failed", result["jobs"][0]["log_excerpt"])
        self.assertTrue(result["jobs"][0]["logs_complete"])
        self.assertEqual(result["source_files"][0]["path"], FakeGitHub.source_path)

    def test_cross_app_task_lookup_is_rejected(self):
        with self.assertRaises(OperationForbidden):
            self.operations.get_proposal(
                self.proposal["proposal_id"], "store", "owner/store", "main"
            )

    def test_proposal_and_build_history_is_scoped_to_selected_app(self):
        proposals = self.operations.list_proposals("dyssh", FakeGitHub.repository)
        self.assertEqual([item["proposal_id"] for item in proposals], [self.proposal["proposal_id"]])
        with self.assertRaises(OperationForbidden):
            self.operations.list_proposals("store", FakeGitHub.repository)

        self.operations.approve_proposal(
            self.proposal["proposal_id"], "dyssh", FakeGitHub.repository, "main"
        )
        task = self.operations.dispatch_build(
            "dyssh", FakeGitHub.repository, self.proposal["proposal_id"],
            self.proposal["target_branch"], 10, "d" * 32,
        )
        builds = self.operations.list_builds("dyssh", FakeGitHub.repository)
        self.assertEqual([item["task_id"] for item in builds], [task["task_id"]])
        with self.assertRaises(OperationForbidden):
            self.operations.list_builds("store", FakeGitHub.repository)

    def test_ai_cannot_propose_paths_outside_the_selected_file_list(self):
        self.model_replies = [
            json.dumps({"paths": [FakeGitHub.source_path]}),
            json.dumps({
                "summary": "Unsafe",
                "changes": [{"path": ".github/workflows/build.yml", "content": "run: echo unsafe"}],
            }),
        ]
        with self.assertRaises(OperationForbidden):
            self.operations.create_proposal(
                "dyssh",
                "DYSSH",
                FakeGitHub.repository,
                [{"role": "user", "content": "Change the workflow"}],
            )


if __name__ == "__main__":
    unittest.main()
