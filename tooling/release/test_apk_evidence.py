from contextlib import redirect_stderr
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

import apk_evidence
from apk_evidence import build_artifact, select_build_artifact, verify_artifact_dir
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
                    select_build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)

    def test_rejects_mismatched_artifact_workflow_run_and_truncated_pages(self):
        approved = self.approved()
        for bad_wr in (
            {"id": 999, "head_sha": SOURCE, "head_branch": "main"},
            {"id": 123, "head_sha": "c" * 40, "head_branch": "main"},
            {"id": 123, "head_sha": SOURCE, "head_branch": "topic"},
        ):
            with self.subTest(workflow_run=bad_wr):
                self.artifact["workflow_run"] = bad_wr
                with self.assertRaisesRegex(Failure, "workflow_run metadata differs"):
                    select_build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)
        self.artifact["workflow_run"] = {"id": 123, "head_sha": SOURCE, "head_branch": "main"}

        for target, key in (("/runs?", "workflow_runs"), ("/jobs?", "jobs"), ("/artifacts?", "artifacts")):
            with self.subTest(target=target):
                def truncated(path, match=target, field=key):
                    payload = self.api(path)
                    return {**payload, "total_count": len(payload[field]) + 1} if match in path else payload

                self.github.api.side_effect = truncated
                with self.assertRaisesRegex(Failure, "Incomplete"):
                    select_build_artifact(self.github, SOURCE, 123, legacy=False, approved=approved)

    def test_ci_report_binding_writes_bound_build_and_rejects_non_passing_report(self):
        ci_report = {
            **self.approved(), "status": "EXACT_COMMIT_CI_PASSED", "repository": REPOSITORY,
            "source_commit": SOURCE, "trusted_main": None, "run_id": 123,
        }
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            ci_path = root / "ci.json"
            out_path = root / "bound.json"
            gh_out = root / "gh.out"
            ci_path.write_text(json.dumps(ci_report))
            argv = ["apk_evidence.py", "--ci-report", str(ci_path), "--source-branch", "main",
                    "--output", str(out_path), "--github-output", str(gh_out)]
            with patch.object(apk_evidence, "GitHub", return_value=self.github), \
                 patch.object(apk_evidence.sys, "argv", argv):
                self.assertEqual(apk_evidence.main(), 0)
            bound = json.loads(out_path.read_text())
            self.assertEqual(bound, {
                "source_commit": SOURCE, "source_branch": "main", "run_attempt": 1,
                "build_run_id": 123, "job_id": 234, "artifact_id": 456,
                "artifact_digest": "sha256:" + "b" * 64,
            })
            self.assertEqual(json.loads(gh_out.read_text().split("=", 1)[1]), bound)

            for label, changes in (
                ("pending", {"status": "PENDING"}),
                ("trusted-main", {"trusted_main": "e" * 40}),
                ("other-repo", {"repository": "fork/collieim-android"}),
            ):
                with self.subTest(case=label):
                    bad_ci = root / f"{label}.json"
                    bad_out = root / f"{label}-out.json"
                    bad_ci.write_text(json.dumps({**ci_report, **changes}))
                    bad_argv = ["apk_evidence.py", "--ci-report", str(bad_ci), "--output", str(bad_out)]
                    with patch.object(apk_evidence, "GitHub", return_value=self.github), \
                         patch.object(apk_evidence.sys, "argv", bad_argv), redirect_stderr(io.StringIO()):
                        self.assertEqual(apk_evidence.main(), 1)
                    self.assertFalse(bad_out.exists())

    def test_verify_artifact_dir_checks_commit_tree_hash_and_rejects_tampering(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)

            def make_dir(name, *, payload=b"apk-bytes", commit=SOURCE, tree=TREE, sums=None):
                target = root / name
                target.mkdir()
                apk_name = "Collie-prod-website-release-unsigned.apk"
                (target / apk_name).write_bytes(payload)
                (target / "source-commit.txt").write_text(commit + "\n")
                (target / "source-tree.txt").write_text(tree + "\n")
                digest = hashlib.sha256(payload).hexdigest()
                text = f"{digest}  /home/runner/work/_temp/production-build/{apk_name}\n" if sums is None else sums
                (target / "SHA256SUMS").write_text(text)
                return target

            good = make_dir("good")
            apk_path, digest = verify_artifact_dir(good, SOURCE, TREE)
            self.assertEqual(apk_path.name, "Collie-prod-website-release-unsigned.apk")
            self.assertEqual(digest, hashlib.sha256(b"apk-bytes").hexdigest())

            for name, bad_dir, pattern in (
                ("wrong-commit", make_dir("bad-commit", commit="c" * 40), "source-commit.txt"),
                ("wrong-tree", make_dir("bad-tree", tree="c" * 40), "source-tree.txt"),
                ("wrong-hash", make_dir("bad-hash", sums="0" * 64 + "  /tmp/Collie-prod-website-release-unsigned.apk\n"),
                 "differs from SHA256SUMS"),
                ("wrong-name", make_dir("bad-name", sums=digest + "  /tmp/other.apk\n"), "SHA256SUMS filename"),
            ):
                with self.subTest(case=name), self.assertRaisesRegex(Failure, pattern):
                    verify_artifact_dir(bad_dir, SOURCE, TREE)

            extra = make_dir("extra")
            (extra / "extra.txt").write_text("x")
            with self.assertRaisesRegex(Failure, "unexpected files"):
                verify_artifact_dir(extra, SOURCE, TREE)

            sym = make_dir("sym")
            (sym / "source-tree.txt").unlink()
            outside = root / "outside.txt"
            outside.write_text(TREE + "\n")
            (sym / "source-tree.txt").symlink_to(outside)
            with self.assertRaisesRegex(Failure, "symlinks"):
                verify_artifact_dir(sym, SOURCE, TREE)


if __name__ == "__main__":
    unittest.main()
