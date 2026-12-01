from contextlib import redirect_stderr
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

import apk_evidence
from apk_evidence import build_artifact, resolve_build_artifact
from publication import Failure, REPOSITORY


SOURCE = "a" * 40
TREE = "d" * 40


class BuildArtifactTest(unittest.TestCase):
    def setUp(self):
        self.workflow = {"id": 701, "path": ".github/workflows/pr.yml"}
        self.workflow_run = {
            "id": 123, "head_sha": SOURCE, "head_branch": "main", "run_attempt": 1,
            "head_repository": {"full_name": REPOSITORY}, "path": ".github/workflows/pr.yml",
            "event": "push", "status": "completed", "conclusion": "success", "workflow_id": self.workflow["id"],
        }
        self.job = {"id": 234, "name": "Unsigned production build", "head_sha": SOURCE,
                    "run_id": 123, "conclusion": "success", "run_attempt": 1,
                    "started_at": "2026-11-17T19:07:41Z", "completed_at": "2026-11-17T19:30:49Z"}
        self.artifact = {"id": 456, "name": "production-build-123", "expired": False,
                         "digest": "sha256:" + "b" * 64, "created_at": "2026-11-17T19:30:48Z"}
        self.github = Mock()
        self.github.api.side_effect = self.api

    def api(self, path):
        if path == "actions/workflows/" + self.workflow["path"].rsplit("/", 1)[1]:
            return self.workflow
        if path.startswith(f"actions/workflows/{self.workflow['id']}/runs?"):
            return {"workflow_runs": [self.workflow_run]}
        if "/jobs?" in path:
            return {"jobs": [self.job]}
        if "/artifacts?" in path:
            return {"artifacts": [self.artifact]}
        self.fail(f"Unexpected API request: {path}")

    def approved(self):
        return {"run_attempt": 1, "source_branch": "main", "workflow_path": self.workflow["path"],
                "workflow_event": "push", "workflow_id": self.workflow["id"],
                "jobs": [{"name": self.job["name"], "id": self.job["id"]}]}

    def test_reuses_the_production_artifact_from_the_bound_run(self):
        self.assertEqual(build_artifact(self.github, SOURCE, 123, legacy=False), (123, 456))
        with self.assertRaisesRegex(Failure, "No trusted"):
            build_artifact(self.github, SOURCE, 124, legacy=False)

    def test_rejects_a_build_for_another_commit(self):
        self.job["head_sha"] = "c" * 40
        with self.assertRaisesRegex(Failure, "did not build the exact commit"):
            build_artifact(self.github, SOURCE, 123, legacy=False)

    def test_pins_the_artifact_from_the_approved_attempt(self):
        approved = self.approved()
        self.assertEqual(build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved), (123, 456))
        self.artifact["created_at"] = "2026-11-17T19:40:48Z"
        with self.assertRaisesRegex(Failure, "does not belong to the approved CI job"):
            build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)
        self.workflow_run["run_attempt"] = 2
        with self.assertRaisesRegex(Failure, "Approved CI attempt changed"):
            build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)

    def test_registered_workflow_must_match_both_report_and_run(self):
        approved = self.approved()
        self.workflow["id"] = 702
        with self.assertRaisesRegex(Failure, "different source branch or workflow"):
            build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)
        approved["workflow_id"] = self.workflow["id"]
        with self.assertRaisesRegex(Failure, "differs from the registered workflow"):
            build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)
        self.workflow_run["workflow_id"] = self.workflow["id"]
        self.assertEqual(build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved), (123, 456))

    def test_registered_workflow_must_report_the_expected_path(self):
        self.github.api.side_effect = None
        self.github.api.return_value = {"id": 701, "path": ".github/workflows/other.yml"}
        with self.assertRaisesRegex(Failure, "Cannot resolve the registered workflow"):
            build_artifact(self.github, SOURCE, 123, legacy=False)

    def test_only_the_reported_branch_and_event_can_bind_a_build(self):
        approved = self.approved()
        with self.assertRaisesRegex(Failure, "Unsupported release source branch"):
            build_artifact(self.github, SOURCE, 123, legacy=False, source_branch="release/stable/8.35")
        with self.assertRaisesRegex(Failure, "different source branch"):
            build_artifact(self.github, SOURCE, 123, legacy=False,
                           approved={**approved, "source_branch": "release/stable/8.35"})
        self.workflow_run["event"] = "workflow_dispatch"
        with self.assertRaisesRegex(Failure, "event changed"):
            build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)
        approved["workflow_event"] = "workflow_dispatch"
        self.job["run_attempt"] = 2
        with self.assertRaisesRegex(Failure, "different attempt"):
            build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)
        self.job["run_attempt"] = 1
        self.job["id"] += 1
        with self.assertRaisesRegex(Failure, "does not belong to the approved CI job"):
            build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)

    def test_an_expired_artifact_does_not_trigger_a_rebuild(self):
        self.artifact["expired"] = True
        with self.assertRaisesRegex(Failure, "unexpired"):
            build_artifact(self.github, SOURCE, 123, legacy=False)

    def test_accepts_the_legacy_build_when_its_job_names_the_exact_commit(self):
        self.workflow_run.update(path=".github/workflows/build-release.yml", event="workflow_dispatch")
        self.workflow["path"] = self.workflow_run["path"]
        self.job["name"] = f"Build {SOURCE} (0)"
        self.artifact["name"] = "unsigned-release-apk"
        with self.assertRaisesRegex(Failure, "must be positive"):
            build_artifact(self.github, SOURCE, 0, legacy=True)
        self.assertEqual(build_artifact(self.github, SOURCE, 123, legacy=True), (123, 456))
        self.job["name"] = "Build main (0)"
        with self.assertRaisesRegex(Failure, "did not build the exact commit"):
            build_artifact(self.github, SOURCE, 123, legacy=True)

    def full_ci_report(self, **changes):
        return {
            "schema": 1,
            "status": "EXACT_COMMIT_CI_PASSED",
            "repository": REPOSITORY,
            "source_commit": SOURCE,
            "source_branch": "main",
            "workflow_path": self.workflow["path"],
            "workflow_id": self.workflow["id"],
            "workflow_event": "push",
            "trusted_main": None,
            "run_id": 123,
            "run_attempt": 1,
            "run_url": f"https://github.com/{REPOSITORY}/actions/runs/123",
            "jobs": [
                {"id": 233, "name": "Unit tests", "conclusion": "success"},
                {"id": self.job["id"], "name": self.job["name"], "conclusion": "success"},
                {"id": 235, "name": "Security readiness", "conclusion": "success"},
            ],
            **changes,
        }

    def test_resolve_build_artifact_binds_full_immutable_proof(self):
        self.artifact["workflow_run"] = {"id": 123, "head_sha": SOURCE, "head_branch": "main"}
        bound = resolve_build_artifact(
            self.github, SOURCE, 123, legacy=False, approved=self.approved(), source_tree=TREE,
        )
        self.assertEqual(bound, {
            "schema": 1,
            "repository": REPOSITORY,
            "source_commit": SOURCE,
            "source_tree": TREE,
            "source_branch": "main",
            "workflow_path": ".github/workflows/pr.yml",
            "workflow_id": 701,
            "workflow_event": "push",
            "build_run_id": 123,
            "run_attempt": 1,
            "run_url": f"https://github.com/{REPOSITORY}/actions/runs/123",
            "job_id": 234,
            "job_name": "Unsigned production build",
            "artifact_id": 456,
            "artifact_name": "production-build-123",
            "artifact_digest": "sha256:" + "b" * 64,
            "artifact_url": f"https://github.com/{REPOSITORY}/actions/runs/123/artifacts/456",
        })

    def test_newer_pending_failed_or_succeeded_run_supersedes_approved_run(self):
        approved = self.approved()
        for newer_changes in (
            {"status": "in_progress", "conclusion": None},
            {"status": "completed", "conclusion": "failure"},
            {"status": "completed", "conclusion": "success"},
        ):
            with self.subTest(newer=newer_changes):
                newer = {**self.workflow_run, "id": 124, **newer_changes}

                def api_with_newer(path, extra=newer):
                    if path.startswith(f"actions/workflows/{self.workflow['id']}/runs?"):
                        return {"workflow_runs": [extra, self.workflow_run]}
                    return self.api(path)

                self.github.api.side_effect = api_with_newer
                with self.assertRaisesRegex(Failure, "superseded by newer run 124"):
                    resolve_build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)

    def test_rejects_in_progress_job_and_incomplete_api_pages(self):
        approved = self.approved()
        self.job["status"] = "in_progress"
        with self.assertRaisesRegex(Failure, "did not build the exact commit"):
            resolve_build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)
        self.job["status"] = "completed"

        for target, key in (("/runs?", "workflow_runs"), ("/jobs?", "jobs"), ("/artifacts?", "artifacts")):
            with self.subTest(target=target):
                def truncated_api(path, match=target, field=key):
                    payload = self.api(path)
                    if match in path:
                        return {**payload, "total_count": len(payload[field]) + 1}
                    return payload

                self.github.api.side_effect = truncated_api
                with self.assertRaisesRegex(Failure, "Incomplete"):
                    resolve_build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)

    def test_rejects_mismatched_artifact_workflow_run_repository_and_timestamps(self):
        approved = self.approved()
        for bad_wr in (
            {"id": 999, "head_sha": SOURCE, "head_branch": "main"},
            {"id": 123, "head_sha": "c" * 40, "head_branch": "main"},
            {"id": 123, "head_sha": SOURCE, "head_branch": "topic"},
        ):
            with self.subTest(workflow_run=bad_wr):
                self.artifact["workflow_run"] = bad_wr
                with self.assertRaisesRegex(Failure, "workflow_run metadata differs"):
                    resolve_build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)
        self.artifact["workflow_run"] = {"id": 123, "head_sha": SOURCE, "head_branch": "main"}

        self.workflow_run["repository"] = {"full_name": "fork/collieim-android"}
        with self.assertRaisesRegex(Failure, "No trusted"):
            resolve_build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)
        del self.workflow_run["repository"]

        self.artifact["created_at"] = "2026-11-17T19:30:48+00:00"
        with self.assertRaisesRegex(Failure, "non-UTC"):
            resolve_build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)

    def test_cli_binds_ci_report_and_identity_for_local_release_and_rejects_unsafe_origin(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            ci_path = root / "ci.json"
            identity_path = root / "before.json"
            out_path = root / "bound.json"
            gh_out = root / "github-output"
            ci_path.write_text(json.dumps(self.full_ci_report()))
            identity = {
                "source_commit": SOURCE,
                "source_tree": TREE,
                "publication": {"built_on": "local"},
            }
            identity_path.write_text(json.dumps(identity))

            argv = [
                "apk_evidence.py", "--ci-report", str(ci_path), "--identity", str(identity_path),
                "--source-branch", "main", "--output", str(out_path), "--github-output", str(gh_out),
            ]
            with patch.object(apk_evidence, "GitHub", return_value=self.github), \
                 patch.object(apk_evidence.sys, "argv", argv):
                self.assertEqual(apk_evidence.main(), 0)

            bound = json.loads(out_path.read_text())
            self.assertEqual(bound["source_tree"], TREE)
            self.assertEqual(bound["build_run_id"], 123)
            self.assertEqual(bound["job_id"], 234)
            self.assertEqual(bound["artifact_id"], 456)
            self.assertEqual(bound["artifact_digest"], "sha256:" + "b" * 64)
            outputs = dict(line.split("=", 1) for line in gh_out.read_text().splitlines())
            self.assertEqual(outputs["build_run_id"], "123")
            self.assertEqual(outputs["artifact_id"], "456")
            self.assertEqual(json.loads(outputs["bound_build"]), bound)

            # Reusing an existing output path fails closed.
            with patch.object(apk_evidence, "GitHub", return_value=self.github), \
                 patch.object(apk_evidence.sys, "argv", argv), redirect_stderr(io.StringIO()) as err:
                self.assertEqual(apk_evidence.main(), 1)
            self.assertIn("fresh evidence output path", err.getvalue())

            # Unsafe build origin, wrong source commit, missing source tree, and non-passing CI fail closed.
            cases = [
                ("github-origin", self.full_ci_report(), {**identity, "publication": {"built_on": "github"}},
                 "locally built release"),
                ("wrong-source", self.full_ci_report(), {**identity, "source_commit": "c" * 40},
                 "differs from the signed release identity"),
                ("missing-tree", self.full_ci_report(), {"source_commit": SOURCE, "publication": {"built_on": "local"}},
                 "missing its Git tree hash"),
                ("pending-ci", self.full_ci_report(status="PENDING"), identity, "did not pass"),
                ("trusted-main-override", self.full_ci_report(trusted_main="e" * 40), identity, "trusted_main"),
            ]
            for name, ci_data, id_data, pattern in cases:
                with self.subTest(case=name):
                    ci_case = root / f"{name}-ci.json"
                    id_case = root / f"{name}-id.json"
                    out_case = root / f"{name}-out.json"
                    ci_case.write_text(json.dumps(ci_data))
                    id_case.write_text(json.dumps(id_data))
                    bad_argv = [
                        "apk_evidence.py", "--ci-report", str(ci_case), "--identity", str(id_case),
                        "--source-branch", "main", "--output", str(out_case),
                    ]
                    with patch.object(apk_evidence, "GitHub", return_value=self.github), \
                         patch.object(apk_evidence.sys, "argv", bad_argv), redirect_stderr(io.StringIO()) as err:
                        self.assertEqual(apk_evidence.main(), 1)
                    self.assertIn(pattern, err.getvalue())
                    self.assertFalse(out_case.exists())


if __name__ == "__main__":
    unittest.main()
