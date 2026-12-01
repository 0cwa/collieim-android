#!/usr/bin/env python3
"""Collect Gradle --profile timings and cache context for CI app test shards."""

from __future__ import annotations

import argparse
from datetime import datetime, timezone
from html.parser import HTMLParser
import json
import os
from pathlib import Path
import re
import shutil
import sys

ALLOWED_GRADLE_PROPERTIES = (
    "org.gradle.configuration-cache",
    "org.gradle.caching",
    "org.gradle.parallel",
    "org.gradle.daemon",
    "org.gradle.jvmargs",
    "kotlin.compiler.execution.strategy",
    "systemProp.com.android.tools.r8.deterministicdebugging",
)

DURATION_PATTERN = re.compile(
    r"^\s*(?:(?P<hours>\d+)h\s*)?(?:(?P<minutes>\d+)m\s*)?(?P<seconds>\d+(?:\.\d+)?)s\s*$"
)
VERSION_DIR_PATTERN = re.compile(r"^\d+(?:\.\d+)+$")
COMPILATION_TASK_RE = re.compile(
    r"(?:^|:)(?:compile.*|ksp.*|kapt.*|generate.*Protos.*)$"
)
TEST_EXECUTION_TASK_RE = re.compile(r"(?:^|:)test(?:$|[A-Z0-9].*UnitTest$)")


def parse_duration_seconds(raw: str) -> float | None:
    match = DURATION_PATTERN.match(raw)
    if not match:
        return None
    hours = int(match.group("hours") or 0)
    minutes = int(match.group("minutes") or 0)
    seconds = float(match.group("seconds"))
    return round(hours * 3600 + minutes * 60 + seconds, 3)


def dir_stats(path: Path) -> dict[str, object]:
    if not path.exists() or path.is_symlink() or not path.is_dir():
        return {"exists": False, "file_count": 0, "bytes": 0}
    file_count = 0
    total_bytes = 0
    stack = [path]
    while stack:
        current = stack.pop()
        try:
            with os.scandir(current) as entries:
                for entry in entries:
                    try:
                        if entry.is_symlink():
                            continue
                        if entry.is_dir(follow_symlinks=False):
                            stack.append(Path(entry.path))
                        elif entry.is_file(follow_symlinks=False):
                            file_count += 1
                            total_bytes += entry.stat(follow_symlinks=False).st_size
                    except OSError:
                        continue
        except OSError:
            continue
    return {"exists": True, "file_count": file_count, "bytes": total_bytes}


def read_allowed_gradle_properties(path: Path) -> dict[str, str]:
    if not path.exists() or path.is_symlink() or not path.is_file():
        return {}
    allowed = set(ALLOWED_GRADLE_PROPERTIES)
    values: dict[str, str] = {}
    for raw_line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        line = raw_line.strip()
        if not line or line.startswith(("#", "!")):
            continue
        sep_index = -1
        for candidate in ("=", ":"):
            idx = line.find(candidate)
            if idx != -1 and (sep_index == -1 or idx < sep_index):
                sep_index = idx
        if sep_index == -1:
            continue
        key = line[:sep_index].strip()
        value = line[sep_index + 1 :].strip()
        if key in allowed:
            values[key] = value
    return values


def capture_cache_snapshot(
    gradle_user_home: Path,
    robolectric_dir: Path,
    gradle_properties_path: Path | None = None,
) -> dict[str, object]:
    caches_dir = gradle_user_home / "caches"
    subdirs: dict[str, dict[str, object]] = {}
    transforms: dict[str, dict[str, object]] = {}
    if caches_dir.exists() and not caches_dir.is_symlink() and caches_dir.is_dir():
        try:
            entries = sorted(os.scandir(caches_dir), key=lambda entry: entry.name)
        except OSError:
            entries = []
        for entry in entries:
            try:
                if entry.is_symlink() or not entry.is_dir(follow_symlinks=False):
                    continue
            except OSError:
                continue
            entry_path = Path(entry.path)
            subdirs[entry.name] = dir_stats(entry_path)
            if VERSION_DIR_PATTERN.match(entry.name):
                transforms_dir = entry_path / "transforms"
                if transforms_dir.exists() and not transforms_dir.is_symlink():
                    transforms[entry.name] = dir_stats(transforms_dir)

    robolectric_jars = 0
    robolectric_bytes = 0
    if robolectric_dir.exists() and not robolectric_dir.is_symlink() and robolectric_dir.is_dir():
        stack = [robolectric_dir]
        while stack:
            current = stack.pop()
            try:
                with os.scandir(current) as entries:
                    for entry in entries:
                        try:
                            if entry.is_symlink():
                                continue
                            if entry.is_dir(follow_symlinks=False):
                                stack.append(Path(entry.path))
                            elif entry.is_file(follow_symlinks=False) and entry.name.endswith(".jar"):
                                robolectric_jars += 1
                                robolectric_bytes += entry.stat(follow_symlinks=False).st_size
                        except OSError:
                            continue
            except OSError:
                continue

    props_path = gradle_properties_path or (gradle_user_home / "gradle.properties")
    return {
        "captured_at": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
        "gradle_caches": dir_stats(caches_dir),
        "gradle_cache_subdirs": subdirs,
        "gradle_transforms": transforms,
        "gradle_wrapper_dists": dir_stats(gradle_user_home / "wrapper" / "dists"),
        "robolectric_jars": {
            "exists": robolectric_dir.exists() and not robolectric_dir.is_symlink(),
            "jar_count": robolectric_jars,
            "bytes": robolectric_bytes,
        },
        "gradle_properties": read_allowed_gradle_properties(props_path),
    }


class _GradleProfileHTMLParser(HTMLParser):
    def __init__(self) -> None:
        super().__init__()
        self.sections: dict[str, list[list[tuple[str, str]]]] = {}
        self._current_section: str | None = None
        self._in_h2 = False
        self._h2_chunks: list[str] = []
        self._in_table = False
        self._in_tr = False
        self._in_td = False
        self._td_class = ""
        self._td_chunks: list[str] = []
        self._current_row: list[tuple[str, str]] = []
        self._in_header_div = False
        self._in_header_p = False
        self._p_chunks: list[str] = []
        self.header_lines: list[str] = []

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        attr_map = dict(attrs)
        if tag == "div" and attr_map.get("id") == "header":
            self._in_header_div = True
        elif tag == "p" and self._in_header_div:
            self._in_header_p = True
            self._p_chunks = []
        elif tag == "h2":
            self._in_h2 = True
            self._h2_chunks = []
        elif tag == "table" and self._current_section is not None:
            self._in_table = True
        elif tag == "tr" and self._in_table:
            self._in_tr = True
            self._current_row = []
        elif tag == "td" and self._in_tr:
            self._in_td = True
            self._td_class = attr_map.get("class") or ""
            self._td_chunks = []

    def handle_endtag(self, tag: str) -> None:
        if tag == "div" and self._in_header_div:
            self._in_header_div = False
        elif tag == "p" and self._in_header_p:
            self._in_header_p = False
            text = "".join(self._p_chunks).strip()
            if text:
                self.header_lines.append(text)
        elif tag == "h2" and self._in_h2:
            self._in_h2 = False
            title = "".join(self._h2_chunks).strip()
            if title:
                self._current_section = title
                self.sections.setdefault(title, [])
        elif tag == "table" and self._in_table:
            self._in_table = False
        elif tag == "tr" and self._in_tr:
            self._in_tr = False
            if self._current_row and self._current_section is not None:
                self.sections[self._current_section].append(self._current_row)
        elif tag == "td" and self._in_td:
            self._in_td = False
            text = "".join(self._td_chunks).strip()
            self._current_row.append((text, self._td_class))

    def handle_data(self, data: str) -> None:
        if self._in_header_p:
            self._p_chunks.append(data)
        if self._in_h2:
            self._h2_chunks.append(data)
        if self._in_td:
            self._td_chunks.append(data)


def classify_task(task_path: str) -> str:
    if COMPILATION_TASK_RE.search(task_path):
        return "compilation"
    if TEST_EXECUTION_TASK_RE.search(task_path):
        return "test_execution"
    return "other"


def parse_gradle_profile_html(html_text: str, report_name: str = "") -> dict[str, object]:
    parser = _GradleProfileHTMLParser()
    parser.feed(html_text)
    parser.close()

    summary: dict[str, dict[str, object]] = {}
    for row in parser.sections.get("Summary", []):
        if len(row) >= 2:
            label = row[0][0]
            raw = row[1][0]
            summary[label] = {"raw": raw, "seconds": parse_duration_seconds(raw)}

    def parse_two_col_section(section_name: str, total_label: str, limit: int = 15) -> dict[str, object]:
        total_seconds: float | None = None
        items: list[dict[str, object]] = []
        for row in parser.sections.get(section_name, []):
            if len(row) < 2:
                continue
            name, raw = row[0][0], row[1][0]
            seconds = parse_duration_seconds(raw)
            if name == total_label:
                total_seconds = seconds
                continue
            if seconds is not None and seconds > 0:
                items.append({"name": name, "raw": raw, "seconds": seconds})
        items.sort(key=lambda item: (-float(item["seconds"]), str(item["name"])))
        return {"total_seconds": total_seconds, "top": items[:limit]}

    configuration = parse_two_col_section("Configuration", "All projects")
    dependency_resolution = parse_two_col_section("Dependency Resolution", "All dependencies")
    artifact_transforms = parse_two_col_section("Artifact Transforms", "All transforms")

    project_totals: list[dict[str, object]] = []
    tasks: list[dict[str, object]] = []
    outcome_counts: dict[str, int] = {}
    category_seconds = {"compilation": 0.0, "test_execution": 0.0, "other": 0.0}

    for row in parser.sections.get("Task Execution", []):
        if len(row) < 3:
            continue
        name, td_class = row[0]
        raw = row[1][0]
        result = row[2][0]
        seconds = parse_duration_seconds(raw)
        if result == "(total)" and "indentPath" not in td_class.split():
            if seconds is not None and seconds > 0:
                project_totals.append({"project": name, "raw": raw, "seconds": seconds})
            continue
        outcome = result if result else "EXECUTED"
        outcome_counts[outcome] = outcome_counts.get(outcome, 0) + 1
        category = classify_task(name)
        if seconds is not None:
            category_seconds[category] = round(category_seconds[category] + seconds, 3)
        tasks.append(
            {
                "task": name,
                "raw": raw,
                "seconds": seconds,
                "result": outcome,
                "category": category,
            }
        )

    project_totals.sort(key=lambda item: (-float(item["seconds"]), str(item["project"])))
    tasks_sorted = sorted(
        tasks,
        key=lambda item: (-(float(item["seconds"]) if item["seconds"] is not None else -1.0), str(item["task"])),
    )
    compilation_tasks = [item for item in tasks_sorted if item["category"] == "compilation"]
    test_tasks = [item for item in tasks_sorted if item["category"] == "test_execution"]

    return {
        "report_file": report_name,
        "header": parser.header_lines,
        "summary": summary,
        "configuration": configuration,
        "dependency_resolution": dependency_resolution,
        "artifact_transforms": artifact_transforms,
        "task_execution": {
            "task_count": len(tasks),
            "outcome_counts": dict(sorted(outcome_counts.items())),
            "category_seconds": category_seconds,
            "top_projects": project_totals[:15],
            "top_tasks": tasks_sorted[:25],
            "compilation_tasks": compilation_tasks[:25],
            "test_tasks": test_tasks,
        },
    }


def copy_profile_report_tree(source_dir: Path, destination_dir: Path) -> list[str]:
    if not source_dir.exists() or source_dir.is_symlink() or not source_dir.is_dir():
        return []
    copied: list[str] = []
    for root, dirs, files in os.walk(source_dir, followlinks=False):
        root_path = Path(root)
        dirs[:] = sorted(d for d in dirs if not (root_path / d).is_symlink())
        rel_root = root_path.relative_to(source_dir)
        for filename in sorted(files):
            src = root_path / filename
            if src.is_symlink() or not src.is_file():
                continue
            dst = destination_dir / rel_root / filename
            dst.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(src, dst)
            copied.append((rel_root / filename).as_posix())
    return sorted(copied)


def find_latest_profile_html(profile_dir: Path) -> Path | None:
    if not profile_dir.exists() or profile_dir.is_symlink() or not profile_dir.is_dir():
        return None
    candidates = [
        path
        for path in profile_dir.glob("profile-*.html")
        if not path.is_symlink() and path.is_file()
    ]
    if not candidates:
        return None
    candidates.sort(key=lambda path: (path.stat().st_mtime, path.name))
    return candidates[-1]


def _read_optional_text(path: Path | None) -> str | None:
    if path is None or not path.exists() or path.is_symlink() or not path.is_file():
        return None
    return path.read_text(encoding="utf-8", errors="replace").strip() or None


def _read_optional_json(path: Path | None) -> dict[str, object] | None:
    text = _read_optional_text(path)
    if text is None:
        return None
    try:
        loaded = json.loads(text)
    except ValueError:
        return None
    return loaded if isinstance(loaded, dict) else None


def _parse_bool(value: str | None) -> bool | None:
    if value is None or value == "":
        return None
    lowered = value.strip().lower()
    if lowered == "true":
        return True
    if lowered == "false":
        return False
    return None


def _print_summary(context: dict[str, object]) -> None:
    identity = context.get("identity", {})
    cache = context.get("cache", {})
    timing = context.get("gradle_step_timing")
    profile = context.get("gradle_profile")
    print(
        f"Gradle profile diagnostics: shard={identity.get('shard')} "
        f"run_id={identity.get('run_id')} attempt={identity.get('run_attempt')} "
        f"commit={identity.get('source_commit')}"
    )
    print(
        f"Cache context: host_jni_hit={cache.get('host_jni_cache_hit')} "
        f"robolectric_hit={cache.get('robolectric_cache_hit')} "
        f"gradle_read_only={cache.get('gradle_cache_read_only')} "
        f"gradle_cleanup={cache.get('gradle_cache_cleanup')}"
    )
    if isinstance(timing, dict):
        print(
            f"Gradle step timing: duration={timing.get('duration_seconds')}s "
            f"exit_code={timing.get('exit_code')}"
        )
    if isinstance(profile, dict):
        summary = profile.get("summary", {})
        if isinstance(summary, dict):
            parts = [
                f"{key}={val.get('raw')}"
                for key, val in summary.items()
                if isinstance(val, dict) and val.get("raw")
            ]
            if parts:
                print("Gradle phases: " + ", ".join(parts))
        task_exec = profile.get("task_execution", {})
        if isinstance(task_exec, dict):
            cats = task_exec.get("category_seconds", {})
            print(f"Task categories (s): {cats}")
            for entry in task_exec.get("top_tasks", [])[:10]:
                print(
                    f"  {entry.get('raw', '?'):>9}  {entry.get('result', ''):<11} {entry.get('task')}"
                )
    else:
        print("Gradle profile report: not found")


def cmd_snapshot(args: argparse.Namespace) -> int:
    gradle_user_home = Path(args.gradle_user_home).expanduser()
    robolectric_dir = Path(args.robolectric_dir).expanduser()
    props_path = Path(args.gradle_properties).expanduser() if args.gradle_properties else None
    snapshot = capture_cache_snapshot(gradle_user_home, robolectric_dir, props_path)
    output = Path(args.output)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(snapshot, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    return 0


def cmd_collect(args: argparse.Namespace) -> int:
    output_dir = Path(args.output_dir)
    output_dir.mkdir(parents=True, exist_ok=True)

    gradle_user_home = Path(args.gradle_user_home).expanduser()
    robolectric_dir = Path(args.robolectric_dir).expanduser()
    props_path = Path(args.gradle_properties).expanduser() if args.gradle_properties else None
    profile_dir = Path(args.profile_dir)

    copied_files = copy_profile_report_tree(profile_dir, output_dir / "profile")
    latest_html = find_latest_profile_html(profile_dir)
    parsed_profile = None
    if latest_html is not None:
        parsed_profile = parse_gradle_profile_html(
            latest_html.read_text(encoding="utf-8", errors="replace"),
            report_name=latest_html.name,
        )

    pre_snapshot = _read_optional_json(Path(args.pre_snapshot)) if args.pre_snapshot else None
    post_snapshot = capture_cache_snapshot(gradle_user_home, robolectric_dir, props_path)
    timing = _read_optional_json(Path(args.timing_file)) if args.timing_file else None

    context: dict[str, object] = {
        "schema": 1,
        "collected_at": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
        "identity": {
            "repository": args.repository,
            "event": args.event,
            "ref": args.ref,
            "run_id": args.run_id,
            "run_attempt": args.run_attempt,
            "job": args.job,
            "shard": args.shard,
            "runner_os": args.runner_os,
            "runner_arch": args.runner_arch,
            "source_commit": _read_optional_text(Path(args.source_commit_file)),
            "source_tree": _read_optional_text(Path(args.source_tree_file)),
        },
        "cache": {
            "host_jni_cache_hit": _parse_bool(args.host_jni_cache_hit),
            "robolectric_cache_hit": _parse_bool(args.robolectric_cache_hit),
            "robolectric_cache_matched_key": args.robolectric_cache_matched_key or None,
            "robolectric_cache_primary_key": args.robolectric_cache_primary_key or None,
            "gradle_cache_read_only": _parse_bool(args.gradle_cache_read_only),
            "gradle_cache_cleanup": args.gradle_cache_cleanup or None,
            "pre_gradle": pre_snapshot,
            "post_gradle": post_snapshot,
        },
        "gradle_step_timing": timing,
        "profile_files": copied_files,
        "gradle_profile": parsed_profile,
    }

    (output_dir / "context.json").write_text(
        json.dumps(context, indent=2, sort_keys=True) + "\n", encoding="utf-8"
    )
    _print_summary(context)
    return 0


def build_parser() -> argparse.ArgumentParser:
    default_gradle_home = os.environ.get("GRADLE_USER_HOME") or str(Path.home() / ".gradle")
    default_robolectric = str(Path.home() / ".m2" / "repository" / "org" / "robolectric")

    parser = argparse.ArgumentParser(description=__doc__)
    subparsers = parser.add_subparsers(dest="command", required=True)

    snap = subparsers.add_parser("snapshot", help="Capture pre-Gradle cache and property snapshot")
    snap.add_argument("--output", required=True)
    snap.add_argument("--gradle-user-home", default=default_gradle_home)
    snap.add_argument("--robolectric-dir", default=default_robolectric)
    snap.add_argument("--gradle-properties")
    snap.set_defaults(func=cmd_snapshot)

    collect = subparsers.add_parser("collect", help="Package Gradle profile HTML and diagnostic context")
    collect.add_argument("--output-dir", required=True)
    collect.add_argument("--profile-dir", default="build/reports/profile")
    collect.add_argument("--pre-snapshot")
    collect.add_argument("--timing-file")
    collect.add_argument("--source-commit-file", default="build/ci/source-commit.txt")
    collect.add_argument("--source-tree-file", default="build/ci/source-tree.txt")
    collect.add_argument("--gradle-user-home", default=default_gradle_home)
    collect.add_argument("--robolectric-dir", default=default_robolectric)
    collect.add_argument("--gradle-properties")
    collect.add_argument("--repository", default=os.environ.get("GITHUB_REPOSITORY", ""))
    collect.add_argument("--event", default=os.environ.get("GITHUB_EVENT_NAME", ""))
    collect.add_argument("--ref", default=os.environ.get("GITHUB_REF", ""))
    collect.add_argument("--run-id", default=os.environ.get("GITHUB_RUN_ID", ""))
    collect.add_argument("--run-attempt", default=os.environ.get("GITHUB_RUN_ATTEMPT", ""))
    collect.add_argument("--job", default=os.environ.get("GITHUB_JOB", ""))
    collect.add_argument("--shard", default=os.environ.get("SHARD", ""))
    collect.add_argument("--runner-os", default=os.environ.get("RUNNER_OS", ""))
    collect.add_argument("--runner-arch", default=os.environ.get("RUNNER_ARCH", ""))
    collect.add_argument("--host-jni-cache-hit", default=os.environ.get("HOST_JNI_CACHE_HIT", ""))
    collect.add_argument("--robolectric-cache-hit", default=os.environ.get("ROBOLECTRIC_CACHE_HIT", ""))
    collect.add_argument("--robolectric-cache-matched-key", default=os.environ.get("ROBOLECTRIC_CACHE_MATCHED_KEY", ""))
    collect.add_argument("--robolectric-cache-primary-key", default=os.environ.get("ROBOLECTRIC_CACHE_PRIMARY_KEY", ""))
    collect.add_argument("--gradle-cache-read-only", default=os.environ.get("GRADLE_CACHE_READ_ONLY", ""))
    collect.add_argument("--gradle-cache-cleanup", default=os.environ.get("GRADLE_CACHE_CLEANUP", ""))
    collect.set_defaults(func=cmd_collect)
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
