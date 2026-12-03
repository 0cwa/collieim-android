import unittest

from ci_queue_report import measure_revision


class QueueReportTest(unittest.TestCase):
    def test_assigned_cancelled_job_counts_and_unassigned_job_does_not(self):
        start = "2026-12-03T00:01:00Z"
        end = "2026-12-03T00:03:00Z"
        cancelled = {"status": "completed", "conclusion": "cancelled",
                     "started_at": start, "completed_at": end}
        row = measure_revision({
            "sha": "head", "pushed_at": "2026-12-03T00:00:00Z",
            "attempts": [{
                "run": {"event": "pull_request", "head_sha": "head",
                        "status": "completed", "updated_at": end},
                "jobs_complete": True,
                "jobs": [dict(cancelled, id=1, runner_id=9), dict(cancelled, id=2)],
            }],
        })
        self.assertEqual(row["completed_assigned_runner_seconds"], 120)
        self.assertEqual(row["cancelled_without_runner"], 1)
        self.assertEqual(row["push_to_first_runner_seconds"], 60)
        self.assertEqual(row["push_to_final_result_seconds"], 180)

    def test_incomplete_run_and_missing_push_are_unavailable(self):
        row = measure_revision({
            "sha": "head",
            "attempts": [{
                "run": {"event": "pull_request", "head_sha": "head",
                        "status": "in_progress", "updated_at": "2026-12-03T00:01:00Z"},
                "jobs_complete": True,
                "jobs": [{"id": 1, "runner_id": 9, "status": "in_progress"}],
            }],
        })
        self.assertIsNone(row["push_to_first_runner_seconds"])
        self.assertIsNone(row["push_to_final_result_seconds"])
        self.assertEqual(row["incomplete_assigned_jobs"], 1)
        self.assertFalse(row["complete"])
