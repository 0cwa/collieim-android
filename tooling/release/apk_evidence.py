#!/usr/bin/env python3
"""Select an existing source build and the exact published Collie APK to compare."""

import argparse
import json
from pathlib import Path, PurePosixPath
import re
import sys
from urllib.parse import urlencode

from publication import (
    Failure, GitHub, MAX_APK_BYTES, PACKAGE, Publication, RELEASE_SOURCE_BRANCHES, REPOSITORY,
    SHA1, SHA256, positive, read_json, release_state, require, sha256, unique_object,
    version_properties, write_json,
)


def select_build_artifact(github, source, run_id, *, legacy, approved=None, source_branch="main"):
    require(source_branch in RELEASE_SOURCE_BRANCHES, "Unsupported release source branch")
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
        require(job["id"] == expected_job["id"] and job["started_at"] <= artifact["created_at"] <= job["completed_at"],
                "Build artifact does not belong to the approved CI job")
    require(positive(run["id"]) and positive(job["id"]) and positive(artifact["id"]),
            "Invalid build run, job or artifact ID")
    require(isinstance(artifact.get("digest"), str) and artifact["digest"].startswith("sha256:") and
            SHA256.fullmatch(artifact["digest"][7:]) is not None,
            "Build artifact is missing its SHA-256 digest")
    return run["id"], artifact["id"], job["id"], artifact["digest"]


def build_artifact(github, source, run_id, *, legacy, approved=None, source_branch="main"):
    run_id, artifact_id, _, _ = select_build_artifact(
        github, source, run_id, legacy=legacy, approved=approved, source_branch=source_branch,
    )
    return run_id, artifact_id


def verify_artifact_dir(directory, expected_commit, expected_tree):
    require(isinstance(expected_commit, str) and SHA1.fullmatch(expected_commit) is not None,
            "Invalid expected source commit")
    require(isinstance(expected_tree, str) and SHA1.fullmatch(expected_tree) is not None,
            "Invalid expected source tree")
    raw_root = Path(directory)
    require(raw_root.exists() and not raw_root.is_symlink() and raw_root.is_dir(),
            "Expected a directory containing the CI production artifact")
    root = raw_root.absolute()
    entries = list(root.iterdir())
    require(all(not entry.is_symlink() and entry.is_file() for entry in entries),
            "CI production artifact contains symlinks or unexpected subdirectories")
    apks = [entry for entry in entries if entry.name.endswith(".apk")]
    require(len(apks) == 1, "Expected exactly one unsigned APK in the CI production artifact")
    apk_path = apks[0]
    require({entry.name for entry in entries} == {apk_path.name, "source-commit.txt", "source-tree.txt", "SHA256SUMS"},
            "CI production artifact is missing provenance files or contains unexpected files")
    for filename, expected, label in (
        ("source-commit.txt", expected_commit, "source-commit.txt"),
        ("source-tree.txt", expected_tree, "source-tree.txt"),
    ):
        path = root / filename
        require(0 < path.stat().st_size <= 128, f"Invalid {label} size")
        require(path.read_text(encoding="utf-8").rstrip("\r\n") == expected,
                f"CI production artifact {label} differs from the signed tag")
    sums_path = root / "SHA256SUMS"
    require(0 < sums_path.stat().st_size <= 4096, "Invalid SHA256SUMS size")
    lines = [line for line in sums_path.read_text(encoding="utf-8").splitlines() if line.strip()]
    require(len(lines) == 1, "CI production artifact SHA256SUMS must list exactly one APK")
    match = re.fullmatch(r"([0-9a-f]{64}) [ *](.+)", lines[0])
    require(match is not None, "Malformed SHA256SUMS entry in CI production artifact")
    recorded_digest, recorded_path = match.groups()
    require("\\" not in recorded_path and ".." not in PurePosixPath(recorded_path).parts and
            PurePosixPath(recorded_path).name == apk_path.name,
            "CI production artifact SHA256SUMS filename differs from the unsigned APK")
    require(0 < apk_path.stat().st_size <= MAX_APK_BYTES, "Invalid unsigned APK size")
    actual_digest = sha256(apk_path)
    require(actual_digest == recorded_digest, "CI production artifact APK digest differs from SHA256SUMS")
    return apk_path, actual_digest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tag")
    parser.add_argument("--scratch", type=Path)
    parser.add_argument("--build-tools", type=Path)
    parser.add_argument("--github-output", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--ci-report", type=Path)
    parser.add_argument("--source-branch", choices=RELEASE_SOURCE_BRANCHES)
    parser.add_argument("--bound-build")
    parser.add_argument("--legacy-build-run", type=int)
    parser.add_argument("--published-sha256")
    parser.add_argument("--allow-draft", action="store_true")
    parser.add_argument("--verify-artifact-dir", type=Path)
    parser.add_argument("--expected-commit")
    parser.add_argument("--expected-tree")
    args = parser.parse_args()

    try:
        if args.verify_artifact_dir:
            verify_artifact_dir(args.verify_artifact_dir, args.expected_commit, args.expected_tree)
            return 0

        github = GitHub()
        if args.ci_report:
            require(args.github_output is not None or args.output is not None,
                    "Artifact binding requires --github-output or --output")
            approved = read_json(args.ci_report)
            require(approved.get("status") == "EXACT_COMMIT_CI_PASSED" and
                    approved.get("repository", REPOSITORY) == REPOSITORY and
                    approved.get("trusted_main") is None,
                    "Approved CI report did not pass for this repository")
            source = approved["source_commit"]
            source_branch = approved["source_branch"]
            require(args.source_branch is None or args.source_branch == source_branch,
                    "Requested branch differs from the approved CI report")
            run_id, artifact_id, job_id, artifact_digest = select_build_artifact(
                github, source, approved["run_id"], legacy=False, approved=approved, source_branch=source_branch,
            )
            build = {"source_commit": source, "source_branch": source_branch, "run_attempt": approved["run_attempt"],
                     "build_run_id": run_id, "job_id": job_id, "artifact_id": artifact_id,
                     "artifact_digest": artifact_digest}
            if args.output:
                require(not args.output.exists() and not args.output.is_symlink(), "Use a fresh evidence output path")
                write_json(args.output, build)
            if args.github_output:
                with args.github_output.open("a", encoding="utf-8") as output:
                    print(f"bound_build={json.dumps(build, sort_keys=True, separators=(',', ':'))}", file=output)
            return 0

        require(args.tag and args.scratch and args.build_tools and args.github_output,
                "Verification requires a tag and paths")
        release = Publication(Path(__file__).resolve().parents[2], args.scratch, args.build_tools, github)
        state = release_state(github.release(args.tag))
        require(not args.allow_draft or (args.bound_build and args.published_sha256),
                "Draft APK proof requires the bound build and expected APK digest")
        require(state["tag_name"] == args.tag and (not state["draft"] or args.allow_draft),
                "Expected an eligible release for this tag")
        tag_identity = release.signed_tag_identity(args.tag)
        source = tag_identity["source_commit"]
        source_tree = tag_identity["source_tree"]
        require(isinstance(source_tree, str) and SHA1.fullmatch(source_tree) is not None,
                "Signed tag identity is missing its Git tree hash")
        source_branch = args.source_branch or "main"
        if args.bound_build:
            build = json.loads(args.bound_build, object_pairs_hook=unique_object)
            require(build["source_branch"] == source_branch, "Approved CI differs from the requested source branch")
            require(positive(build["run_attempt"]), "Invalid approved build run attempt")
            require(build["source_commit"] == source, "Approved CI source differs from the signed tag")
            run_id, artifact_id = build["build_run_id"], build["artifact_id"]
            require(positive(run_id) and positive(artifact_id), "Invalid approved build run or artifact ID")
            if "job_id" in build:
                require(positive(build["job_id"]), "Invalid approved build job ID")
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
                "source_commit": source, "source_tree": source_tree,
                "build_run_id": run_id, "artifact_id": artifact_id, "published_apk": apk,
            }.items():
                print(f"{key}={value}", file=output)
    except (Failure, OSError, KeyError, StopIteration, TypeError, ValueError) as exc:
        print(f"APK evidence failed: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
