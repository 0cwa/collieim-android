#!/usr/bin/env python3
"""Capture diagnostic provenance for the modules unit-test shard."""

import json
import os
from pathlib import Path
import subprocess
import sys


def command(*args):
    try:
        return subprocess.check_output(args, text=True, stderr=subprocess.STDOUT).strip() or None
    except (OSError, subprocess.CalledProcessError):
        return None


def collect():
    return {
        "schema": 1,
        "checkout": {"commit": command("git", "rev-parse", "HEAD"), "tree": command("git", "rev-parse", "HEAD^{tree}")},
        "actions": {key: os.getenv(env) for key, env in {
            "run_id": "GITHUB_RUN_ID", "run_attempt": "GITHUB_RUN_ATTEMPT",
            "workflow_revision": "GITHUB_WORKFLOW_SHA", "event": "GITHUB_EVENT_NAME",
            "repository": "GITHUB_REPOSITORY", "ref": "GITHUB_REF",
        }.items()},
        "scope": {"shard": os.getenv("SHARD"), "gradle_tasks": ["testDebugUnitTest", ":lib:collie-core:test", ":core:util-jvm:test", ":lib:libsignal-service:test", ":core:network:test", ":lib:network:test", ":fast-lint:test", ":lintchecks:test"]},
        "runner": {key: os.getenv(env) for key, env in {"os": "RUNNER_OS", "arch": "RUNNER_ARCH", "image_os": "ImageOS", "image_version": "ImageVersion"}.items()},
        "tools": {"java": command("java", "-version"), "gradle_wrapper_sha256": command("sha256sum", "gradlew"), "gradle_properties_sha256": command("sha256sum", "tooling/gradle.properties.docker")},
        "unmeasured": ["resolved Gradle dependency graph and artifact bytes", "actual JDK distribution and full build environment", "hosted runner image contents beyond exposed image identifiers", "runtime configuration and external service state"],
        "trust": "PR execution metadata is diagnostic only; it cannot establish equivalence pending trusted independent identity verification.",
    }


def validate(value):
    if not isinstance(value, dict) or value.get("schema") != 1:
        return False
    checkout, actions, scope = (value.get(k) for k in ("checkout", "actions", "scope"))
    if not all(isinstance(x, dict) for x in (checkout, actions, scope)):
        return False
    commit, tree = checkout.get("commit"), checkout.get("tree")
    if not isinstance(commit, str) or len(commit) != 40 or not isinstance(tree, str) or len(tree) != 40:
        return False
    if scope.get("shard") != "modules" or not isinstance(scope.get("gradle_tasks"), list) or not scope["gradle_tasks"]:
        return False
    if not all(actions.get(k) for k in ("run_id", "run_attempt", "workflow_revision", "event", "repository", "ref")):
        return False
    if not isinstance(value.get("trust"), str) or "diagnostic only" not in value["trust"]:
        return False
    return True


if __name__ == "__main__":
    if len(sys.argv) == 2 and sys.argv[1] == "--validate":
        value = json.load(sys.stdin)
        print("valid" if validate(value) else "invalid")
        raise SystemExit(0 if validate(value) else 1)
    print(json.dumps(collect(), sort_keys=True, indent=2))
