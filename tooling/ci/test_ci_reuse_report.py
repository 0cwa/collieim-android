import importlib.util
import unittest
from pathlib import Path
from unittest.mock import patch

PATH = Path(__file__).with_name("ci_reuse_report.py")
spec = importlib.util.spec_from_file_location("ci_reuse_report", PATH)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


def run(run_id, sha, event, workflow_id=7, name="CI"):
    return {"id": run_id, "head_sha": sha, "event": event,
            "workflow_id": workflow_id, "name": name, "run_attempt": 1,
            "status": "completed", "conclusion": "success",
            "created_at": "2026-01-01T00:00:00Z", "completed_at": "2026-01-01T00:30:00Z",
            "head_branch": "main"}


def job(job_id, name="unit", start="2026-01-01T00:00:00Z", end="2026-01-01T00:02:00Z",
        conclusion="success"):
    return {"id": job_id, "name": name, "started_at": start,
            "completed_at": end, "conclusion": conclusion}


class ReportTests(unittest.TestCase):
    def test_missing_merge_fails_closed(self):
        with patch.object(module, "api", return_value={"head": {"sha": "abc"}}):
            result = module.report("o/r", [1])
        self.assertEqual(result["rows"][0]["status"], "excluded")

    def test_job_duration_and_each_main_job_counted_once(self):
        pr = {"merged": True, "merged_at": "2026-01-01T01:00:00Z",
              "base": {"ref": "main"}, "merge_commit_sha": "merge", "head": {"sha": "head"}}
        pr_run, main_run = run(10, "head", "pull_request"), run(20, "merge", "push")
        main_run["created_at"] = "2026-01-01T01:05:00Z"
        pr_jobs, main_jobs = [job(101)], [job(201, end="2026-01-01T00:03:00Z"), job(202, "package")]

        def fake(path, token=None):
            if "/pulls/" in path:
                return pr
            if "head_sha=head" in path:
                return {"workflow_runs": [pr_run]}
            if "head_sha=merge" in path:
                return {"workflow_runs": [main_run]}
            if "/runs/10/attempts/1/jobs" in path:
                return {"jobs": pr_jobs}
            if "/runs/20/attempts/1/jobs" in path:
                return {"jobs": main_jobs}
            raise AssertionError(path)

        with patch.object(module, "api", side_effect=fake):
            result = module.report("o/r", [1], main_only_policy="eligible_for_reuse")
        row = result["rows"][0]
        self.assertEqual(row["matched_pr_job_minutes"], 2)
        self.assertEqual(row["main_successful_job_minutes"], 5)
        self.assertEqual(row["matched_main_candidate_job_minutes"], 3)
        self.assertEqual(result["matched_main_candidate_job_minutes"], 3)
        self.assertEqual(row["main_only_successful_job_minutes"], 2)
        self.assertIn("eligible for reuse review", row["main_only_policy_treatment"])
        self.assertEqual(row["proven_savings_minutes"], 0)
        self.assertEqual(len(row["candidates"]), 1)

    def test_ignores_wrong_event_sha_workflow_and_unsuccessful_jobs(self):
        pr = {"merged": True, "merged_at": "2026-01-01T01:00:00Z",
              "base": {"ref": "main"}, "merge_commit_sha": "merge", "head": {"sha": "head"}}
        good_pr, wrong_event = run(10, "head", "pull_request"), run(11, "head", "push")
        late_pr = run(13, "head", "pull_request")
        late_pr["created_at"] = "2026-01-01T01:00:00Z"
        good_main, other_workflow = run(20, "merge", "push"), run(22, "merge", "push", workflow_id=99)
        good_main["created_at"] = other_workflow["created_at"] = "2026-01-01T01:05:00Z"
        def fake(path, token=None):
            if "/pulls/" in path: return pr
            if "head_sha=head" in path: return {"workflow_runs": [good_pr, wrong_event, run(12, "other", "pull_request"), late_pr]}
            if "head_sha=merge" in path: return {"workflow_runs": [good_main, run(21, "merge", "pull_request"), other_workflow]}
            if "/runs/10/attempts/1/jobs" in path: return {"jobs": [job(1), job(2, "lint")]}
            if "/runs/20/attempts/1/jobs" in path: return {"jobs": [job(3), job(4, "lint", conclusion="failure"), job(5, "other")]}
            if "/runs/22/attempts/1/jobs" in path: return {"jobs": [job(6)]}
            raise AssertionError(path)
        # Workflow identity belongs to the run; same job labels under another workflow do not match.
        with patch.object(module, "api", side_effect=fake):
            row = module.report("o/r", [1])["rows"][0]
        self.assertEqual(len(row["candidates"]), 1)
        self.assertEqual(row["pr_successful_job_minutes"], 4)
        self.assertEqual(row["main_successful_job_minutes"], 6)
        self.assertEqual(row["main_only_successful_job_minutes"], 4)
        self.assertEqual(len(row["unmatched_evidence"]["incomplete_jobs"]), 1)
        self.assertEqual(len(row["unmatched_evidence"]["pr_runs_rejected"]), 3)
        self.assertEqual(len(row["unmatched_evidence"]["main_runs_rejected"]), 1)

    def test_only_merged_main_prs_are_included_and_policy_is_explicit(self):
        pr = {"merged": False, "base": {"ref": "main"}, "head": {"sha": "h"}}
        with patch.object(module, "api", return_value=pr):
            result = module.report("o/r", [1], main_only_policy="eligible_for_reuse")
        self.assertEqual(result["rows"][0]["status"], "excluded")
        self.assertEqual(result["main_only_policy"], "eligible_for_reuse")

    def test_rejects_bad_attempt_branch_and_pr_metadata(self):
        pr = {"merged": True, "merged_at": "2026-01-01T01:00:00Z",
              "base": {"ref": "main"}, "merge_commit_sha": "merge", "head": {"sha": "head"}}
        bad_pr = run(10, "head", "pull_request")
        bad_pr["run_attempt"] = 0
        bad_pr["pull_requests"] = [{"number": 999}]
        bad_main = run(20, "merge", "push")
        bad_main["head_branch"] = "release"
        bad_main["created_at"] = "2026-01-01T01:05:00Z"

        def fake(path, token=None):
            if "/pulls/" in path: return pr
            if "head_sha=head" in path: return {"workflow_runs": [bad_pr]}
            if "head_sha=merge" in path: return {"workflow_runs": [bad_main]}
            raise AssertionError(path)

        with patch.object(module, "api", side_effect=fake):
            row = module.report("o/r", [1])["rows"][0]
        self.assertEqual(row["candidates"], [])
        self.assertTrue(any("pull request metadata" in reason for rejected in row["unmatched_evidence"]["pr_runs_rejected"] for reason in rejected["reasons"]))
        self.assertTrue(any("positive attempt" in reason for rejected in row["unmatched_evidence"]["pr_runs_rejected"] for reason in rejected["reasons"]))
        self.assertTrue(any("head branch" in reason for rejected in row["unmatched_evidence"]["main_runs_rejected"] for reason in rejected["reasons"]))

    def test_ambiguous_repeated_main_jobs_are_not_matched(self):
        pr = {"merged": True, "merged_at": "2026-01-01T01:00:00Z",
              "base": {"ref": "main"}, "merge_commit_sha": "merge", "head": {"sha": "head"}}
        pr_run = run(10, "head", "pull_request")
        main_a, main_b = run(20, "merge", "push"), run(21, "merge", "push")
        main_a["created_at"] = main_b["created_at"] = "2026-01-01T01:05:00Z"

        def fake(path, token=None):
            if "/pulls/" in path: return pr
            if "head_sha=head" in path: return {"workflow_runs": [pr_run]}
            if "head_sha=merge" in path: return {"workflow_runs": [main_a, main_b]}
            if "/runs/10/attempts/1/jobs" in path: return {"jobs": [job(1)]}
            if "/runs/20/attempts/1/jobs" in path: return {"jobs": [job(2)]}
            if "/runs/21/attempts/1/jobs" in path: return {"jobs": [job(3)]}
            raise AssertionError(path)

        with patch.object(module, "api", side_effect=fake):
            row = module.report("o/r", [1])["rows"][0]
        self.assertEqual(row["candidates"], [])
        self.assertEqual(row["matched_main_candidate_job_minutes"], 0)
        self.assertEqual(row["main_only_successful_job_minutes"], 4)
        self.assertTrue(all(j["classification"] == "main_only_unmatched"
                            for j in row["unmatched_evidence"]["main_jobs_unmatched"]))


if __name__ == "__main__":
    unittest.main()
