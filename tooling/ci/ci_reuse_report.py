#!/usr/bin/env python3
"""Report successful PR and main GitHub Actions job time for merged PRs.

This is observational accounting only. Matching jobs are candidates; no savings
or billed runner time is claimed. Main-only work is reported under an explicit
policy and kept separate from matched PR evidence.
"""
import argparse
import json
import subprocess
import sys
import shlex
from datetime import datetime

MERGE_WINDOW_SECONDS = 6 * 60 * 60


def api(path):
    # Use the host gh installation: in T3's Flatpak, bare `gh` may be absent,
    # and anonymous urllib fallback hides the authenticated CLI's real error.
    command = ["host-exec", "gh", "api", "-X", "GET", path.lstrip("/")]
    try:
        result = subprocess.run(command, check=True, stdout=subprocess.PIPE,
                                stderr=subprocess.PIPE, text=True, timeout=30)
    except (FileNotFoundError, subprocess.CalledProcessError, subprocess.TimeoutExpired) as exc:
        detail = getattr(exc, "stderr", None)
        if isinstance(detail, bytes):
            detail = detail.decode(errors="replace")
        raise RuntimeError(f"GitHub CLI request failed ({shlex.join(command)}): {detail or exc}") from exc
    return json.loads(result.stdout)


def job_minutes(job):
    start, end = job.get("started_at"), job.get("completed_at")
    if not start or not end:
        return None
    seconds = (datetime.fromisoformat(end.replace("Z", "+00:00")) -
               datetime.fromisoformat(start.replace("Z", "+00:00"))).total_seconds()
    return max(0, seconds / 60)


def _successful(job):
    return job.get("conclusion") == "success" and job_minutes(job) is not None


def _list_runs(repo, sha):
    payload = api(f"/repos/{repo}/actions/runs?head_sha={sha}&per_page=100")
    return payload.get("workflow_runs", [])


def report(repo, prs, main_only_policy="report_only"):
    if main_only_policy not in ("report_only", "eligible_for_reuse"):
        raise ValueError(f"unknown main-only policy: {main_only_policy}")
    rows = []
    for pr_number in prs:
        pr_data = api(f"/repos/{repo}/pulls/{pr_number}")
        head = pr_data.get("head", {}).get("sha")
        merge = pr_data.get("merge_commit_sha")
        if (pr_data.get("merged") is not True or pr_data.get("base", {}).get("ref") != "main" or
                not pr_data.get("merged_at") or not merge or not head):
            rows.append({"pr": pr_number, "status": "excluded",
                         "reason": "PR must be merged into main and include head and merge SHAs"})
            continue

        evidence = {"pr_runs_rejected": [], "main_runs_rejected": [], "pr_jobs_unmatched": [],
                    "main_jobs_unmatched": [], "incomplete_jobs": []}

        merged_at = datetime.fromisoformat(pr_data["merged_at"].replace("Z", "+00:00"))

        def filter_runs(runs, role, event, sha):
            accepted = []
            for run in runs:
                reasons = []
                if run.get("event") != event:
                    reasons.append(f"event is {run.get('event')!r}, expected {event!r}")
                if run.get("head_sha") != sha:
                    reasons.append("head SHA does not match target commit")
                attempt = run.get("run_attempt")
                if not isinstance(attempt, int) or attempt <= 0:
                    reasons.append("workflow run lacks a positive attempt number")
                if run.get("status") != "completed" or run.get("conclusion") != "success":
                    reasons.append("workflow attempt is not completed successfully")
                if role == "pr":
                    created = run.get("created_at")
                    if not created:
                        reasons.append("missing run creation time; cannot establish it preceded merge")
                    elif datetime.fromisoformat(created.replace("Z", "+00:00")) >= merged_at:
                        reasons.append("PR run was created at or after merge")
                    # Actions workflow runs expose `updated_at` as the completion
                    # timestamp; `completed_at` belongs to individual jobs.
                    completed = run.get("completed_at") or run.get("updated_at")
                    if not completed or datetime.fromisoformat(completed.replace("Z", "+00:00")) >= merged_at:
                        reasons.append("PR run did not complete before merge")
                    pull_requests = run.get("pull_requests")
                    if pull_requests and not any(p.get("number") == pr_number for p in pull_requests):
                        reasons.append("run pull request metadata does not include this PR")
                else:
                    if run.get("head_branch") != "main":
                        reasons.append("main push head branch is not main")
                    created = run.get("created_at")
                    if not created:
                        reasons.append("missing main run creation time")
                    else:
                        created_at = datetime.fromisoformat(created.replace("Z", "+00:00"))
                        if created_at < merged_at or (created_at - merged_at).total_seconds() > MERGE_WINDOW_SECONDS:
                            reasons.append("main run creation is outside the six-hour merge window")
                if reasons:
                    evidence[f"{role}_runs_rejected"].append({"run_id": run.get("id"), "reasons": reasons})
                else:
                    accepted.append(run)
            return accepted

        pr_runs = filter_runs(_list_runs(repo, head), "pr", "pull_request", head)
        main_runs = filter_runs(_list_runs(repo, merge), "main", "push", merge)

        def gather(runs, role):
            accepted = {}
            rejected_key = f"{role}_runs_rejected"
            for run in runs:
                workflow_id = run.get("workflow_id")
                if workflow_id is None:
                    evidence[rejected_key].append({"run_id": run.get("id"), "reason": "missing workflow_id"})
                    continue
                jobs = api(f"/repos/{repo}/actions/runs/{run['id']}/attempts/{run['run_attempt']}/jobs?per_page=100").get("jobs", [])
                for job in jobs:
                    minutes = job_minutes(job)
                    if job.get("conclusion") != "success" or minutes is None:
                        evidence["incomplete_jobs"].append({"role": role, "run_id": run.get("id"),
                                                             "job_id": job.get("id"), "job": job.get("name"),
                                                             "conclusion": job.get("conclusion"),
                                                             "reason": "job is not successful or lacks valid timestamps"})
                        continue
                    if job.get("id") is None or not job.get("name"):
                        evidence["incomplete_jobs"].append({"role": role, "run_id": run.get("id"),
                                                             "job": job.get("name"),
                                                             "reason": "successful job lacks stable ID or name"})
                        continue
                    entry = {"workflow_id": workflow_id, "workflow": run.get("name"),
                             "job": job["name"], "job_id": job["id"], "run_id": run["id"],
                             "attempt": run["run_attempt"],
                             "minutes": minutes}
                    accepted[job["id"]] = entry
            return accepted

        pr_jobs = gather(pr_runs, "pr")
        main_jobs = gather(main_runs, "main")
        main_by_key = {}
        for job in main_jobs.values():
            main_by_key.setdefault((job["workflow_id"], job["job"]), []).append(job)
        matched_pr_ids, matched_main_ids, candidates = set(), set(), []
        for job in pr_jobs.values():
            key = (job["workflow_id"], job["job"])
            matches = main_by_key.get(key, [])
            if not matches:
                evidence["pr_jobs_unmatched"].append(job)
                continue
            if len(matches) > 1:
                evidence["pr_jobs_unmatched"].append({**job, "reason": "ambiguous repeated main job; excluded from matching",
                                                       "main_job_ids": [m["job_id"] for m in matches]})
                continue
            matched_pr_ids.add(job["job_id"])
            matched_main_ids.update(match["job_id"] for match in matches)
            candidates.append({"workflow_id": job["workflow_id"], "workflow": job["workflow"],
                               "job": job["job"], "pr_run": job["run_id"], "pr_job_id": job["job_id"],
                               "main_jobs": [{"run": m["run_id"], "attempt": m["attempt"], "job_id": m["job_id"],
                                              "minutes": round(m["minutes"], 2)} for m in matches],
                               "pr_job_minutes": round(job["minutes"], 2),
                               "main_job_minutes": round(sum(m["minutes"] for m in matches), 2),
                               "equivalence": "workflow ID and job name match; source/config equivalence unproven"})
        main_only = []
        for job in main_jobs.values():
            if job["job_id"] not in matched_main_ids:
                classified = {**job, "classification": "main_only_unmatched"}
                evidence["main_jobs_unmatched"].append(classified)
                main_only.append(classified)
        matched_main_minutes = sum(main_jobs[jid]["minutes"] for jid in matched_main_ids)
        rows.append({"pr": pr_number, "status": "included", "head_sha": head, "merge_sha": merge,
                     "pr_event": "pull_request", "main_event": "push",
                     "main_only_policy": main_only_policy,
                     "candidates": candidates,
                     "matched_pr_job_minutes": round(sum(pr_jobs[jid]["minutes"] for jid in matched_pr_ids), 2),
                     "matched_main_candidate_job_minutes": round(matched_main_minutes, 2),
                     "main_only_successful_job_minutes": round(sum(job["minutes"] for job in main_only), 2),
                     "main_only_policy_treatment": ("observed separately; excluded from reuse eligibility"
                         if main_only_policy == "report_only" else "observed separately; marked eligible for reuse review"),
                     "pr_successful_job_minutes": round(sum(j["minutes"] for j in pr_jobs.values()), 2),
                     "main_successful_job_minutes": round(sum(j["minutes"] for j in main_jobs.values()), 2),
                     "proven_savings_minutes": 0,
                     "unmatched_evidence": evidence,
                     "limitations": ["job duration estimates are not billed runner time",
                                     "matching workflow IDs and job names do not prove equivalent inputs",
                                     "no reuse or savings measured"]})
    unique_matched_main = {main_job["job_id"]: main_job["minutes"]
                           for row in rows if row.get("status") == "included"
                           for candidate in row["candidates"] for main_job in candidate["main_jobs"]}
    return {"schema": 3, "repository": repo, "report_only": True,
            "main_only_policy": main_only_policy, "prs": prs, "rows": rows,
            "matched_main_candidate_job_minutes": round(sum(unique_matched_main.values()), 2),
            "matched_main_candidate_unique_jobs": len(unique_matched_main)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", help="JSON manifest with repository and prs")
    parser.add_argument("--repo", help="owner/repository")
    parser.add_argument("--pr", type=int, action="append", help="merged PR number; repeatable")
    parser.add_argument("--main-only-policy", choices=("report_only", "eligible_for_reuse"),
                        default="report_only", help="how unmatched successful main jobs are classified")
    parser.add_argument("--output", help="write JSON to this path (default stdout)")
    args = parser.parse_args()
    try:
        if args.manifest:
            with open(args.manifest, encoding="utf-8") as source:
                manifest = json.load(source)
            repo = args.repo or manifest["repository"]
            prs = args.pr or manifest["prs"]
        else:
            repo, prs = args.repo, args.pr
        if not repo or not prs:
            parser.error("provide --manifest or both --repo and at least one --pr")
        result = report(repo, prs, args.main_only_policy)
        if args.manifest:
            result["baseline_source"] = manifest.get("source")
            result["manifest"] = args.manifest
        result["observed_at"] = datetime.now().astimezone().isoformat(timespec="seconds")
    except (RuntimeError, OSError, json.JSONDecodeError, KeyError, ValueError) as exc:
        print(f"ci-reuse-report: {exc}", file=sys.stderr)
        return 1
    rendered = json.dumps(result, indent=2) + "\n"
    if args.output:
        with open(args.output, "w", encoding="utf-8") as out:
            out.write(rendered)
    else:
        print(rendered, end="")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
