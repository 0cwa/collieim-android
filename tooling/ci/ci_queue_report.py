#!/usr/bin/env python3
"""Measure PR turnaround from stored revision, Actions run and job metadata."""

import argparse
import json
from datetime import datetime
from pathlib import Path


def seconds_between(start, end):
    if not start or not end:
        return None
    elapsed = (datetime.fromisoformat(end) - datetime.fromisoformat(start)).total_seconds()
    return elapsed if elapsed >= 0 else None


def measure_revision(revision):
    push = revision.get("pushed_at")
    attempts = revision["attempts"]
    seen = set()
    starts, ends, creations = [], [], []
    runner_seconds = cancelled_unassigned = incomplete_jobs = unknown_assignment = 0
    complete = bool(attempts)
    for attempt in attempts:
        run = attempt["run"]
        if run["event"] != "pull_request" or run["head_sha"] != revision["sha"]:
            raise ValueError("attempt does not belong to this PR revision")
        complete &= run["status"] == "completed" and attempt["jobs_complete"]
        if run.get("created_at"):
            creations.append(run["created_at"])
        end = run.get("completed_at") or run.get("updated_at")
        complete &= bool(end)
        if end:
            ends.append(end)
        for job in attempt["jobs"]:
            if job["id"] in seen:
                continue
            seen.add(job["id"])
            assigned = bool(job.get("runner_id") or job.get("runner_name"))
            if not assigned:
                if job.get("conclusion") == "cancelled" and not job.get("steps"):
                    cancelled_unassigned += 1
                elif job.get("status") != "queued" and job.get("conclusion") != "skipped":
                    unknown_assignment += 1
                continue
            if job.get("started_at"):
                starts.append(job["started_at"])
            elapsed = seconds_between(job.get("started_at"), job.get("completed_at"))
            if job.get("status") != "completed" or elapsed is None:
                incomplete_jobs += 1
                continue
            runner_seconds += elapsed

    # Without a complete job listing, an earlier runner may be missing.
    jobs_complete = bool(attempts) and all(a["jobs_complete"] for a in attempts)
    first_runner = min(starts, default=None)
    complete = complete and not incomplete_jobs
    final_result = max(ends, default=None) if complete else None
    created = min(creations, default=None) if len(creations) == len(attempts) else None
    return {
        "sha": revision["sha"],
        "pushed_at": push,
        "first_runner_at": first_runner,
        "final_result_at": final_result,
        "push_to_first_runner_seconds": (
            seconds_between(push, first_runner) if jobs_complete and not unknown_assignment else None
        ),
        "push_to_final_result_seconds": seconds_between(push, final_result),
        "workflow_creation_to_first_runner_seconds": (
            seconds_between(created, first_runner) if jobs_complete and not unknown_assignment else None
        ),
        "workflow_creation_to_final_result_seconds": seconds_between(created, final_result),
        "completed_assigned_runner_seconds": runner_seconds,
        "cancelled_without_runner": cancelled_unassigned,
        "incomplete_assigned_jobs": incomplete_jobs,
        "jobs_without_assignment_evidence": unknown_assignment,
        "complete": complete,
    }


def report(snapshot):
    rows = []
    for pr in snapshot["pull_requests"]:
        revisions = [measure_revision(revision) for revision in pr["revisions"]]
        latest = [row for row in revisions if row["sha"] == pr["latest_sha"]]
        if len(latest) != 1 or len({row["sha"] for row in revisions}) != len(revisions):
            raise ValueError("expected unique revisions and one explicit latest head")
        superseded = [row for row in revisions if row["sha"] != pr["latest_sha"]]
        rows.append({
            "pr": pr["number"],
            "latest": latest[0],
            "superseded": superseded,
            "superseded_completed_runner_minutes": round(
                sum(row["completed_assigned_runner_seconds"] for row in superseded) / 60, 2
            ),
        })
    return {"cohort": snapshot["cohort"], "pull_requests": rows}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("snapshot", type=Path)
    args = parser.parse_args()
    print(json.dumps(report(json.loads(args.snapshot.read_text())), indent=2))
