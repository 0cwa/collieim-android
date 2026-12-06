#!/usr/bin/env python3
"""Verify that pr.yml pins modules-producer.yml to the current revision and covers all required module tasks."""

import argparse
import json
from pathlib import Path
import re
import shlex
import subprocess
import sys


ROOT = Path(__file__).resolve().parents[2]
PR_WORKFLOW = ".github/workflows/pr.yml"
PRODUCER_WORKFLOW = ".github/workflows/modules-producer.yml"
REQUIRED_TESTS_POLICY = ".github/ci-required-tests.json"
SETTINGS_GRADLE = "settings.gradle.kts"

PRODUCER_USES_RE = re.compile(
    r"uses:\s*0cwa/collieim-android/\.github/workflows/modules-producer\.yml@([^\s#]+)"
)
FULL_SHA_RE = re.compile(r"^[0-9a-f]{40}$")
PROJECT_DIR_RE = re.compile(r'project\("(:[^"]+)"\)\.projectDir\s*=\s*file\("([^"]+)"\)')


def extract_pinned_producer_sha(pr_text):
    """Return the single full-SHA modules-producer.yml pin from pr.yml."""
    matches = PRODUCER_USES_RE.findall(pr_text)
    if len(matches) != 1:
        raise ValueError(f"Expected exactly 1 modules-producer.yml reference in {PR_WORKFLOW}, found {len(matches)}")
    sha = matches[0]
    if not FULL_SHA_RE.fullmatch(sha):
        raise ValueError(f"modules-producer.yml must be pinned to a 40-char commit SHA, got {sha!r}")
    return sha


def parse_project_dirs(settings_text):
    """Map directory paths to Gradle project paths from settings.gradle.kts."""
    return {directory: project_id for project_id, directory in PROJECT_DIR_RE.findall(settings_text)}


def to_gradle_task(policy_task, project_dirs):
    """Convert a policy task name (e.g. tooling:fast-lint:test) to a Gradle task (e.g. :fast-lint:test)."""
    parts = policy_task.split(":")
    if len(parts) < 2:
        raise ValueError(f"Invalid required task in {REQUIRED_TESTS_POLICY}: {policy_task!r}")
    directory = "/".join(parts[:-1])
    project_id = project_dirs.get(directory, ":" + ":".join(parts[:-1]))
    return f"{project_id}:{parts[-1]}"


def required_modules_gradle_tasks(policy, project_dirs):
    """Partition non-app required tasks into Android debug unit tasks and explicit JVM tasks."""
    debug_unit_tasks = []
    explicit_tasks = []
    for task in policy.get("required_tasks", []):
        if task.startswith("app:"):
            continue
        gradle_task = to_gradle_task(task, project_dirs)
        if gradle_task.endswith(":testDebugUnitTest"):
            debug_unit_tasks.append(gradle_task)
        else:
            explicit_tasks.append(gradle_task)
    return debug_unit_tasks, explicit_tasks


def extract_gradle_tasks(section_text):
    """Extract Gradle task arguments from the first ./gradlew invocation in a workflow section."""
    collapsed = re.sub(r"\\\r?\n", " ", section_text)
    for line in collapsed.splitlines():
        if "./gradlew" not in line:
            continue
        tokens = shlex.split(line)
        try:
            index = tokens.index("./gradlew")
        except ValueError:
            continue
        tasks = set()
        for token in tokens[index + 1:]:
            if token in {"&&", "||", ";", "|"}:
                break
            if not token.startswith("-"):
                tasks.add(token)
        if tasks:
            return tasks
    raise ValueError("Could not find ./gradlew task invocation")


def extract_pr_modules_tasks(pr_text):
    """Extract the Gradle tasks invoked by the modules shard in pr.yml."""
    marker = 'if [ "$SHARD" = modules ]; then'
    if marker not in pr_text:
        raise ValueError(f"Could not locate modules shard block in {PR_WORKFLOW}")
    after = pr_text.split(marker, 1)[1]
    block = after.split("elif ", 1)[0]
    return extract_gradle_tasks(block)


def extract_producer_modules_tasks(producer_text):
    """Extract the Gradle tasks invoked by modules-producer.yml."""
    marker = "Run modules shard"
    section = producer_text.split(marker, 1)[1] if marker in producer_text else producer_text
    return extract_gradle_tasks(section)


def check_task_coverage(label, invoked, debug_unit_tasks, explicit_tasks):
    """Ensure every required non-app task is invoked by the given Gradle task set."""
    if debug_unit_tasks and "testDebugUnitTest" not in invoked:
        missing_debug = [task for task in debug_unit_tasks if task not in invoked]
        if missing_debug:
            raise ValueError(f"{label} is missing Android module unit tasks: {', '.join(missing_debug)}")
    missing_explicit = [task for task in explicit_tasks if task not in invoked]
    if missing_explicit:
        raise ValueError(f"{label} is missing required Gradle task(s): {', '.join(missing_explicit)}")


def _git(root, *args):
    return subprocess.run(
        ["git", *args],
        cwd=root,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )


def is_shallow_repo(root):
    result = _git(root, "rev-parse", "--is-shallow-repository")
    return result.returncode == 0 and result.stdout.decode("utf-8", errors="replace").strip() == "true"


def check_modules_producer_pin(root=ROOT, require_git_pin=None):
    """Verify pr.yml pin, modules-producer.yml parity, and required non-app module task coverage."""
    root = Path(root)
    pr_text = (root / PR_WORKFLOW).read_text(encoding="utf-8")
    producer_bytes = (root / PRODUCER_WORKFLOW).read_bytes()
    producer_text = producer_bytes.decode("utf-8")
    policy = json.loads((root / REQUIRED_TESTS_POLICY).read_text(encoding="utf-8"))
    project_dirs = parse_project_dirs((root / SETTINGS_GRADLE).read_text(encoding="utf-8"))

    pinned_sha = extract_pinned_producer_sha(pr_text)
    debug_unit_tasks, explicit_tasks = required_modules_gradle_tasks(policy, project_dirs)

    check_task_coverage(
        f"{PR_WORKFLOW} (modules shard)",
        extract_pr_modules_tasks(pr_text),
        debug_unit_tasks,
        explicit_tasks,
    )
    check_task_coverage(
        PRODUCER_WORKFLOW,
        extract_producer_modules_tasks(producer_text),
        debug_unit_tasks,
        explicit_tasks,
    )

    shallow = is_shallow_repo(root)
    must_verify_git = (not shallow) if require_git_pin is None else require_git_pin
    commit_exists = _git(root, "cat-file", "-e", f"{pinned_sha}^{{commit}}").returncode == 0

    if commit_exists:
        blob = _git(root, "cat-file", "blob", f"{pinned_sha}:{PRODUCER_WORKFLOW}")
        if blob.returncode != 0:
            raise ValueError(f"Pinned commit {pinned_sha} is missing {PRODUCER_WORKFLOW}")
        if blob.stdout != producer_bytes:
            raise ValueError(
                f"{PR_WORKFLOW} pins modules-producer.yml@{pinned_sha}, "
                f"which does not match current {PRODUCER_WORKFLOW}"
            )
        git_note = "matches Git blob"
    elif must_verify_git:
        raise ValueError(f"{PR_WORKFLOW} pins unknown modules-producer.yml commit {pinned_sha}")
    else:
        git_note = "shallow clone skipped Git history check"

    print(
        f"PASS: modules-producer.yml@{pinned_sha} ({git_note}); "
        f"{len(explicit_tasks)} explicit JVM tasks covered"
    )
    return pinned_sha


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=ROOT)
    parser.add_argument(
        "--require-git-pin",
        action="store_true",
        default=None,
        help="fail even in a shallow repository if the pinned commit is absent from Git",
    )
    args = parser.parse_args(argv)
    try:
        check_modules_producer_pin(args.root, require_git_pin=args.require_git_pin)
    except (OSError, UnicodeError, ValueError, json.JSONDecodeError) as error:
        print(f"FAIL: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
