#!/usr/bin/env python3
"""Select an existing source build and the exact published Collie APK to compare."""

import argparse
from datetime import datetime
import json
from pathlib import Path
import sys
from urllib.parse import urlencode

from publication import (
    Failure, GitHub, PACKAGE, Publication, RELEASE_SOURCE_BRANCHES, REPOSITORY, SHA1, SHA256,
    positive, read_json, release_state, require, unique_object, validate_ci_report,
    version_properties, write_json,
)


def parse_timestamp(value, label):
    require(isinstance(value, str) and value.endswith("Z"), f"Missing or non-UTC {label}")
    try:
        parsed = datetime.fromisoformat(value)
    except ValueError as exc:
        raise Failure(f"Malformed {label}") from exc
    require(parsed.tzinfo is not None, f"Missing timezone on {label}")
    return parsed


def resolve_build_artifact(
    github, source, run_id, *, legacy, approved=None, source_branch="main", source_tree=None
):
    require(source_branch in RELEASE_SOURCE_BRANCHES, "Unsupported release source branch")
    require(isinstance(source, str) and SHA1.fullmatch(source) is not None, "Invalid source commit SHA")
    require(source_tree is None or (isinstance(source_tree, str) and SHA1.fullmatch(source_tree) is not None),
            "Invalid source tree SHA")
    require(run_id is None or positive(run_id), "Build run ID must be positive")
    workflow = "build-release.yml" if legacy else "pr.yml"
    workflow_path = f".github/workflows/{workflow}"
    registered = github.api(f"actions/workflows/{workflow}")
    workflow_id = registered.get("id")
    require(positive(workflow_id) and registered.get("path") == workflow_path,
            f"Cannot resolve the registered workflow for {workflow_path}")
    if approved is not None:
        require(not legacy and approved["source_branch"] == source_branch and
                approved["workflow_path"] == workflow_path and
                positive(approved["workflow_id"]) and approved["workflow_id"] == workflow_id,
                "Approved CI has a different source branch or workflow")
    query = urlencode({"head_sha": source, "branch": source_branch, "per_page": 100})
    runs_page = github.api(f"actions/workflows/{workflow_id}/runs?{query}")
    runs = runs_page["workflow_runs"]
    if "total_count" in runs_page:
        require(runs_page["total_count"] == len(runs), "Incomplete workflow run listing; retry")
    allowed_events = {"workflow_dispatch"} if legacy else {"push", "workflow_dispatch"}
    eligible = [
        run for run in runs
        if run["path"] == workflow_path
        and run["head_sha"] == source and run["head_branch"] == source_branch
        and run["head_repository"]["full_name"] == REPOSITORY
        and ("repository" not in run or run["repository"]["full_name"] == REPOSITORY)
        and run["event"] in allowed_events
    ]
    if legacy:
        candidates = [run for run in eligible if run_id is None or run["id"] == run_id]
        require(candidates, f"No trusted {workflow} run for {source}")
        require(all(positive(candidate.get("id")) for candidate in candidates), "Invalid workflow run ID")
        run = max(candidates, key=lambda candidate: candidate["id"])
    else:
        require(eligible, f"No trusted {workflow} run for {source}")
        require(all(positive(candidate.get("id")) for candidate in eligible), "Invalid workflow run ID")
        if run_id is not None:
            require(any(candidate["id"] == run_id for candidate in eligible),
                    f"No trusted {workflow} run for {source}")
        run = max(eligible, key=lambda candidate: candidate["id"])
        if run_id is not None:
            require(run["id"] == run_id,
                    f"Approved CI run {run_id} is superseded by newer run {run['id']}")
    require(positive(run["workflow_id"]) and run["workflow_id"] == workflow_id,
            "Build run workflow differs from the registered workflow")
    require(run["status"] == "completed" and run["conclusion"] == "success",
            f"Source build run {run['id']} has not passed")
    require(positive(run.get("run_attempt")), "Missing workflow run attempt")
    if approved is not None:
        require(run["run_attempt"] == approved["run_attempt"], "Approved CI attempt changed before artifact selection")
        require(run["event"] == approved["workflow_event"], "Approved CI event changed before artifact selection")

    job_name = f"Build {source} (0)" if legacy else "Unsigned production build"
    jobs_page = github.api(f"actions/runs/{run['id']}/attempts/{run['run_attempt']}/jobs?per_page=100")
    all_jobs = jobs_page["jobs"]
    if "total_count" in jobs_page:
        require(jobs_page["total_count"] == len(all_jobs), "Incomplete workflow job listing; retry")
    jobs = [job for job in all_jobs if job["name"] == job_name and job["head_sha"] == source
            and job["run_id"] == run["id"] and job.get("status", "completed") == "completed"
            and job["conclusion"] == "success"]
    require(len(jobs) == 1, f"Run {run['id']} did not build the exact commit")
    job = jobs[0]
    if "run_attempt" in job:
        require(job["run_attempt"] == run["run_attempt"], "Build job belongs to a different attempt")

    artifact_name = "unsigned-release-apk" if legacy else f"production-build-{run['id']}"
    artifacts_page = github.api(f"actions/runs/{run['id']}/artifacts?name={artifact_name}&per_page=100")
    all_artifacts = artifacts_page["artifacts"]
    if "total_count" in artifacts_page:
        require(artifacts_page["total_count"] == len(all_artifacts), "Incomplete workflow artifact listing; retry")
    artifacts = [asset for asset in all_artifacts if asset["name"] == artifact_name and not asset["expired"]]
    require(len(artifacts) == 1, f"Run {run['id']} needs one unexpired {artifact_name} artifact")
    artifact = artifacts[0]
    if artifact.get("workflow_run") is not None:
        workflow_run = artifact["workflow_run"]
        require(isinstance(workflow_run, dict) and workflow_run.get("id") == run["id"] and
                workflow_run.get("head_sha") == source and workflow_run.get("head_branch") == source_branch,
                "Build artifact workflow_run metadata differs from the approved build run")
    if approved is not None:
        require(job.get("run_attempt") == run["run_attempt"], "Build job belongs to a different attempt")
        expected_job = next(entry for entry in approved["jobs"] if entry["name"] == job_name)
        started_at = parse_timestamp(job.get("started_at"), "job started_at")
        created_at = parse_timestamp(artifact.get("created_at"), "artifact created_at")
        completed_at = parse_timestamp(job.get("completed_at"), "job completed_at")
        require(job["id"] == expected_job["id"] and started_at <= created_at <= completed_at,
                "Build artifact does not belong to the approved CI job")
    require(positive(run["id"]) and positive(job["id"]) and positive(artifact["id"]),
            "Invalid build run, job or artifact ID")
    require(isinstance(artifact.get("digest"), str) and artifact["digest"].startswith("sha256:") and
            SHA256.fullmatch(artifact["digest"][7:]) is not None,
            "Build artifact is missing its SHA-256 digest")
    bound = {
        "schema": 1,
        "repository": REPOSITORY,
        "source_commit": source,
        "source_branch": source_branch,
        "workflow_path": workflow_path,
        "workflow_id": workflow_id,
        "workflow_event": run["event"],
        "build_run_id": run["id"],
        "run_attempt": run["run_attempt"],
        "run_url": f"https://github.com/{REPOSITORY}/actions/runs/{run['id']}",
        "job_id": job["id"],
        "job_name": job["name"],
        "artifact_id": artifact["id"],
        "artifact_name": artifact["name"],
        "artifact_digest": artifact["digest"],
        "artifact_url": f"https://github.com/{REPOSITORY}/actions/runs/{run['id']}/artifacts/{artifact['id']}",
    }
    if source_tree is not None:
        bound["source_tree"] = source_tree
    return bound


def build_artifact(github, source, run_id, *, legacy, approved=None, source_branch="main"):
    bound = resolve_build_artifact(
        github, source, run_id, legacy=legacy, approved=approved, source_branch=source_branch,
    )
    return bound["build_run_id"], bound["artifact_id"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tag")
    parser.add_argument("--scratch", type=Path)
    parser.add_argument("--build-tools", type=Path)
    parser.add_argument("--github-output", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--identity", type=Path)
    parser.add_argument("--ci-report", type=Path)
    parser.add_argument("--source-branch", choices=RELEASE_SOURCE_BRANCHES)
    parser.add_argument("--bound-build")
    parser.add_argument("--legacy-build-run", type=int)
    parser.add_argument("--published-sha256")
    parser.add_argument("--allow-draft", action="store_true")
    args = parser.parse_args()

    try:
        github = GitHub()
        if args.ci_report:
            require(args.github_output is not None or args.output is not None,
                    "Artifact binding requires --github-output or --output")
            approved = read_json(args.ci_report)
            source = approved["source_commit"]
            source_branch = approved["source_branch"]
            require(args.source_branch is None or args.source_branch == source_branch,
                    "Requested branch differs from the approved CI report")
            validate_ci_report(approved, source, source_branch)
            source_tree = None
            if args.identity:
                identity = read_json(args.identity)
                require(identity.get("source_commit") == source,
                        "Approved CI source differs from the signed release identity")
                source_tree = identity.get("source_tree")
                require(isinstance(source_tree, str) and SHA1.fullmatch(source_tree) is not None,
                        "Signed release identity is missing its Git tree hash")
                publication_record = identity.get("publication")
                require(isinstance(publication_record, dict) and publication_record.get("built_on") == "local",
                        "Reusing a GitHub CI artifact requires a locally built release")
            bound = resolve_build_artifact(
                github, source, approved["run_id"], legacy=False, approved=approved,
                source_branch=source_branch, source_tree=source_tree,
            )
            if args.output:
                require(not args.output.exists() and not args.output.is_symlink(), "Use a fresh evidence output path")
                write_json(args.output, bound)
            if args.github_output:
                with args.github_output.open("a", encoding="utf-8") as output:
                    print(f"bound_build={json.dumps(bound, sort_keys=True, separators=(',', ':'))}", file=output)
                    print(f"build_run_id={bound['build_run_id']}", file=output)
                    print(f"artifact_id={bound['artifact_id']}", file=output)
            return 0

        require(args.tag and args.scratch and args.build_tools and args.github_output,
                "Verification requires a tag, paths and --github-output")
        release = Publication(Path(__file__).resolve().parents[2], args.scratch, args.build_tools, github)
        state = release_state(github.release(args.tag))
        require(not args.allow_draft or (args.bound_build and args.published_sha256),
                "Draft APK proof requires the bound build and expected APK digest")
        require(state["tag_name"] == args.tag and (not state["draft"] or args.allow_draft),
                "Expected an eligible release for this tag")
        source = release.signed_tag_identity(args.tag)["source_commit"]
        source_branch = args.source_branch or "main"
        if args.bound_build:
            build = json.loads(args.bound_build, object_pairs_hook=unique_object)
            require(build["source_branch"] == source_branch, "Approved CI differs from the requested source branch")
            require(positive(build["run_attempt"]), "Invalid approved build run attempt")
            require(build["source_commit"] == source, "Approved CI source differs from the signed tag")
            run_id, artifact_id = build["build_run_id"], build["artifact_id"]
            require(positive(run_id) and positive(artifact_id), "Invalid approved build run or artifact ID")
            if "artifact_digest" in build:
                digest = build["artifact_digest"]
                require(isinstance(digest, str) and digest.startswith("sha256:") and
                        SHA256.fullmatch(digest[7:]) is not None,
                        "Invalid approved build artifact digest")
        else:
            run_id, artifact_id = build_artifact(
                github, source, args.legacy_build_run, legacy=args.legacy_build_run is not None, source_branch=source_branch,
            )
        canonical = [asset for asset in release.asset_list(state["id"]) if asset["name"] == "collie.apk"]
        require(len(canonical) == 1, "Expected one published collie.apk")
        asset = canonical[0]
        require(not args.published_sha256 or asset["sha256"] == args.published_sha256,
                "Published APK differs from the APK recorded by the release workflow")
        apk = release.downloaded(asset)
        version = version_properties(release.run(["git", "show", f"{source}:gradle.properties"]), args.tag)
        require(release.apk_metadata(apk) == {"package": PACKAGE, **version},
                "Published APK identity differs from the signed source tag")

        with args.github_output.open("a", encoding="utf-8") as output:
            for key, value in {
                "source_commit": source, "build_run_id": run_id, "artifact_id": artifact_id,
                "published_apk": apk,
            }.items():
                print(f"{key}={value}", file=output)
    except (Failure, OSError, KeyError, StopIteration, TypeError, ValueError) as exc:
        print(f"APK evidence failed: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
