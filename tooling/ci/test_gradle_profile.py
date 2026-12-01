"""Verify Gradle --profile diagnostic collection and pr.yml profiling guards."""

from __future__ import annotations

from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import re
import stat
import subprocess
from tempfile import TemporaryDirectory
from textwrap import dedent
import unittest

import collect_gradle_profile as collector


REPO_ROOT = Path(__file__).resolve().parents[2]
PR_WORKFLOW = REPO_ROOT / ".github/workflows/pr.yml"

SAMPLE_PROFILE_HTML = """<!DOCTYPE html>
<html>
<head><title>Profile report</title></head>
<body>
<div id="content">
<h1>Profile report</h1>
<div id="header">
<p>Profiled build: :app:testProdWebsiteDebugUnitTest </p>
<p>Started on: 2026/12/01 - 20:59:36</p>
</div>
<div id="tabs">
<div class="tab" id="tab0">
<h2>Summary</h2>
<table>
<tr><td>Total Build Time</td><td class="numeric">56m8.12s</td></tr>
<tr><td>Startup</td><td class="numeric">4.847s</td></tr>
<tr><td>Settings and buildSrc</td><td class="numeric">12.345s</td></tr>
<tr><td>Loading Projects</td><td class="numeric">8.182s</td></tr>
<tr><td>Configuring Projects</td><td class="numeric">28.588s</td></tr>
<tr><td>Artifact Transforms</td><td class="numeric">3m10.5s</td></tr>
<tr><td>Task Execution</td><td class="numeric">52m0.25s</td></tr>
</table>
</div>
<div class="tab" id="tab1">
<h2>Configuration</h2>
<table>
<tr><td>All projects</td><td class="numeric">28.588s</td></tr>
<tr><td>:</td><td class="numeric">21.365s</td></tr>
<tr><td>:app</td><td class="numeric">2.483s</td></tr>
</table>
</div>
<div class="tab" id="tab2">
<h2>Dependency Resolution</h2>
<table>
<tr><td>All dependencies</td><td class="numeric">1m2.5s</td></tr>
<tr><td>:app:prodWebsiteDebugUnitTestRuntimeClasspath</td><td class="numeric">45.2s</td></tr>
<tr><td>:app:prodWebsiteDebugCompileClasspath</td><td class="numeric">17.3s</td></tr>
</table>
</div>
<div class="tab" id="tab3">
<h2>Artifact Transforms</h2>
<table>
<tr><td>All transforms</td><td class="numeric">3m10.5s</td></tr>
<tr><td>JetifyTransform</td><td class="numeric">2m0.5s</td></tr>
<tr><td>ExtractAarTransform</td><td class="numeric">1m10s</td></tr>
</table>
</div>
<div class="tab" id="tab4">
<h2>Task Execution</h2>
<table>
<tr><td>:app</td><td class="numeric">48m30.0s</td><td>(total)</td></tr>
<tr><td class="indentPath">:app:compileProdWebsiteDebugKotlin</td><td class="numeric">21m15.2s</td><td></td></tr>
<tr><td class="indentPath">:app:testProdWebsiteDebugUnitTest</td><td class="numeric">14m10.5s</td><td></td></tr>
<tr><td class="indentPath">:app:compileProdWebsiteDebugUnitTestKotlin</td><td class="numeric">9m4.3s</td><td></td></tr>
<tr><td class="indentPath">:app:kspProdWebsiteDebugKotlin</td><td class="numeric">2m0.0s</td><td></td></tr>
<tr><td class="indentPath">:app:generateProdWebsiteDebugProtos</td><td class="numeric">1m0.0s</td><td></td></tr>
<tr><td class="indentPath">:app:mergeProdWebsiteDebugResources</td><td class="numeric">1m0.0s</td><td></td></tr>
<tr><td class="indentPath">:app:testFixturesJar</td><td class="numeric">0.200s</td><td>UP-TO-DATE</td></tr>
<tr><td class="indentPath">:app:testClasses</td><td class="numeric">0s</td><td>Did No Work</td></tr>
<tr><td>:core:util-jvm</td><td class="numeric">10.500s</td><td>(total)</td></tr>
<tr><td class="indentPath">:core:util-jvm:compileKotlin</td><td class="numeric">8.500s</td><td>FROM-CACHE</td></tr>
<tr><td class="indentPath">:core:util-jvm:test</td><td class="numeric">2.000s</td><td></td></tr>
</table>
</div>
</div>
</div>
</body>
</html>
"""


class GradleProfileParsingTests(unittest.TestCase):
    def test_parse_duration_seconds_handles_seconds_minutes_hours(self):
        self.assertEqual(collector.parse_duration_seconds("0s"), 0.0)
        self.assertEqual(collector.parse_duration_seconds("0.036s"), 0.036)
        self.assertEqual(collector.parse_duration_seconds("43.455s"), 43.455)
        self.assertEqual(collector.parse_duration_seconds("1m10.62s"), 70.62)
        self.assertEqual(collector.parse_duration_seconds("1h2m3.45s"), 3723.45)
        self.assertIsNone(collector.parse_duration_seconds("invalid"))

    def test_parse_gradle_profile_exposes_phases_compilation_and_test_timings(self):
        parsed = collector.parse_gradle_profile_html(
            SAMPLE_PROFILE_HTML, report_name="profile-2026-12-01-20-59-36.html"
        )
        self.assertEqual(parsed["report_file"], "profile-2026-12-01-20-59-36.html")
        self.assertEqual(parsed["summary"]["Total Build Time"]["seconds"], 3368.12)
        self.assertEqual(parsed["summary"]["Configuring Projects"]["seconds"], 28.588)
        self.assertEqual(parsed["summary"]["Artifact Transforms"]["seconds"], 190.5)
        self.assertEqual(parsed["dependency_resolution"]["total_seconds"], 62.5)
        self.assertEqual(
            parsed["dependency_resolution"]["top"][0]["name"],
            ":app:prodWebsiteDebugUnitTestRuntimeClasspath",
        )
        self.assertEqual(parsed["artifact_transforms"]["total_seconds"], 190.5)

        task_exec = parsed["task_execution"]
        self.assertEqual(task_exec["task_count"], 10)
        self.assertEqual(
            task_exec["outcome_counts"],
            {"Did No Work": 1, "EXECUTED": 7, "FROM-CACHE": 1, "UP-TO-DATE": 1},
        )
        compile_names = [entry["task"] for entry in task_exec["compilation_tasks"]]
        self.assertEqual(
            compile_names,
            [
                ":app:compileProdWebsiteDebugKotlin",
                ":app:compileProdWebsiteDebugUnitTestKotlin",
                ":app:kspProdWebsiteDebugKotlin",
                ":app:generateProdWebsiteDebugProtos",
                ":core:util-jvm:compileKotlin",
            ],
        )
        test_names = [entry["task"] for entry in task_exec["test_tasks"]]
        self.assertEqual(
            test_names,
            [":app:testProdWebsiteDebugUnitTest", ":core:util-jvm:test"],
        )
        self.assertNotIn(":app:testClasses", test_names)
        self.assertNotIn(":app:testFixturesJar", test_names)
        self.assertEqual(task_exec["category_seconds"]["compilation"], 2008.0)
        self.assertEqual(task_exec["category_seconds"]["test_execution"], 852.5)
        self.assertEqual(task_exec["category_seconds"]["other"], 60.2)


class GradleProfileCollectionTests(unittest.TestCase):
    def test_snapshot_filters_gradle_properties_and_ignores_symlinks(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            gradle_home = root / "gradle-home"
            (gradle_home / "caches" / "modules-2").mkdir(parents=True)
            (gradle_home / "caches" / "modules-2" / "dep.jar").write_bytes(b"12345")
            (gradle_home / "caches" / "9.6.0" / "transforms" / "abc").mkdir(parents=True)
            (gradle_home / "caches" / "9.6.0" / "transforms" / "abc" / "out.dex").write_bytes(b"abcdef")
            (gradle_home / "caches" / "loop").symlink_to(gradle_home / "caches")
            (gradle_home / "gradle.properties").write_text(
                "\n".join(
                    [
                        "# comment",
                        "org.gradle.caching=false",
                        "org.gradle.configuration-cache=false",
                        "org.gradle.parallel=false",
                        "kotlin.compiler.execution.strategy=in-process",
                        "secret.signing.password=MUST_NOT_APPEAR",
                        "github.token=ghp_secret",
                    ]
                )
                + "\n",
                encoding="utf-8",
            )
            robolectric_dir = root / "m2" / "org" / "robolectric" / "android-all"
            robolectric_dir.mkdir(parents=True)
            (robolectric_dir / "android-all-instrumented-14.jar").write_bytes(b"0123456789")
            (robolectric_dir / "ignored.sha1").write_text("deadbeef", encoding="utf-8")

            snapshot = collector.capture_cache_snapshot(gradle_home, root / "m2" / "org" / "robolectric")
            self.assertEqual(snapshot["gradle_caches"]["file_count"], 2)
            self.assertEqual(snapshot["gradle_caches"]["bytes"], 11)
            self.assertEqual(snapshot["gradle_cache_subdirs"]["modules-2"]["bytes"], 5)
            self.assertEqual(snapshot["gradle_transforms"]["9.6.0"]["bytes"], 6)
            self.assertEqual(snapshot["robolectric_jars"]["jar_count"], 1)
            self.assertEqual(snapshot["robolectric_jars"]["bytes"], 10)
            props = snapshot["gradle_properties"]
            self.assertEqual(props["org.gradle.caching"], "false")
            self.assertEqual(props["org.gradle.configuration-cache"], "false")
            self.assertEqual(props["org.gradle.parallel"], "false")
            self.assertEqual(props["kotlin.compiler.execution.strategy"], "in-process")
            self.assertNotIn("secret.signing.password", props)
            self.assertNotIn("github.token", props)

    def test_cli_snapshot_and_collect_end_to_end_and_missing_profile_fallback(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            gradle_home = root / "gradle-home"
            (gradle_home / "caches" / "modules-2").mkdir(parents=True)
            (gradle_home / "caches" / "modules-2" / "a.jar").write_bytes(b"abc")
            (gradle_home / "gradle.properties").write_text("org.gradle.caching=false\n", encoding="utf-8")
            robolectric_dir = root / "robolectric"
            robolectric_dir.mkdir()

            pre_file = root / "pre.json"
            self.assertEqual(
                collector.main(
                    [
                        "snapshot",
                        "--output",
                        str(pre_file),
                        "--gradle-user-home",
                        str(gradle_home),
                        "--robolectric-dir",
                        str(robolectric_dir),
                    ]
                ),
                0,
            )

            profile_dir = root / "build" / "reports" / "profile"
            (profile_dir / "css").mkdir(parents=True)
            (profile_dir / "css" / "style.css").write_text("body {}", encoding="utf-8")
            (profile_dir / "profile-2026-12-01-20-59-36.html").write_text(SAMPLE_PROFILE_HTML, encoding="utf-8")
            (profile_dir / "escape.html").symlink_to(gradle_home / "gradle.properties")

            source_commit = root / "source-commit.txt"
            source_tree = root / "source-tree.txt"
            timing_file = root / "timing.json"
            source_commit.write_text("0" * 40 + "\n", encoding="utf-8")
            source_tree.write_text("1" * 40 + "\n", encoding="utf-8")
            timing_file.write_text(
                json.dumps({"started_epoch": 100, "finished_epoch": 220, "duration_seconds": 120, "exit_code": 0}),
                encoding="utf-8",
            )

            out_dir = root / "bundle"
            stdout = io.StringIO()
            with redirect_stdout(stdout):
                rc = collector.main(
                    [
                        "collect",
                        "--output-dir",
                        str(out_dir),
                        "--profile-dir",
                        str(profile_dir),
                        "--pre-snapshot",
                        str(pre_file),
                        "--timing-file",
                        str(timing_file),
                        "--source-commit-file",
                        str(source_commit),
                        "--source-tree-file",
                        str(source_tree),
                        "--gradle-user-home",
                        str(gradle_home),
                        "--robolectric-dir",
                        str(robolectric_dir),
                        "--repository",
                        "0cwa/collieim-android",
                        "--event",
                        "push",
                        "--ref",
                        "refs/heads/main",
                        "--run-id",
                        "46706611356",
                        "--run-attempt",
                        "1",
                        "--job",
                        "unit-test-shards",
                        "--shard",
                        "app-0",
                        "--runner-os",
                        "Linux",
                        "--runner-arch",
                        "X64",
                        "--host-jni-cache-hit",
                        "true",
                        "--robolectric-cache-hit",
                        "true",
                        "--robolectric-cache-matched-key",
                        "robolectric-jars-Linux-abc",
                        "--gradle-cache-read-only",
                        "false",
                        "--gradle-cache-cleanup",
                        "always",
                    ]
                )
            self.assertEqual(rc, 0)
            context = json.loads((out_dir / "context.json").read_text(encoding="utf-8"))
            self.assertEqual(context["identity"]["source_commit"], "0" * 40)
            self.assertEqual(context["identity"]["source_tree"], "1" * 40)
            self.assertEqual(context["identity"]["shard"], "app-0")
            self.assertEqual(context["identity"]["run_id"], "46706611356")
            self.assertTrue(context["cache"]["host_jni_cache_hit"])
            self.assertTrue(context["cache"]["robolectric_cache_hit"])
            self.assertFalse(context["cache"]["gradle_cache_read_only"])
            self.assertEqual(context["cache"]["gradle_cache_cleanup"], "always")
            self.assertEqual(context["gradle_step_timing"]["duration_seconds"], 120)
            self.assertEqual(context["profile_files"], ["css/style.css", "profile-2026-12-01-20-59-36.html"])
            self.assertFalse((out_dir / "profile" / "escape.html").exists())
            self.assertIn(":app:compileProdWebsiteDebugKotlin", stdout.getvalue())

            # Missing profile directory must still succeed cleanly so diagnostics never fail CI.
            missing_out = root / "bundle-missing"
            with redirect_stdout(io.StringIO()):
                rc_missing = collector.main(
                    [
                        "collect",
                        "--output-dir",
                        str(missing_out),
                        "--profile-dir",
                        str(root / "does-not-exist"),
                        "--gradle-user-home",
                        str(gradle_home),
                        "--robolectric-dir",
                        str(robolectric_dir),
                        "--shard",
                        "app-1",
                    ]
                )
            self.assertEqual(rc_missing, 0)
            missing_context = json.loads((missing_out / "context.json").read_text(encoding="utf-8"))
            self.assertIsNone(missing_context["gradle_profile"])
            self.assertEqual(missing_context["profile_files"], [])


class PrWorkflowProfilingGuardTests(unittest.TestCase):
    def setUp(self):
        self.workflow = PR_WORKFLOW.read_text(encoding="utf-8")

    def test_workflow_dispatch_has_no_profiling_inputs_and_required_jobs_preserved(self):
        self.assertRegex(self.workflow, r"(?m)^  workflow_dispatch:\s*$")
        self.assertNotIn("inputs:", self.workflow.split("jobs:", 1)[0])
        for required_name in ("name: Unit tests", "name: Unsigned production build", "name: Security readiness"):
            self.assertIn(required_name, self.workflow)
        self.assertIn("shard: [app-0, app-1, modules]", self.workflow)
        self.assertIn("cache-read-only: ${{ matrix.shard == 'app-1' || github.ref != 'refs/heads/main' }}", self.workflow)
        self.assertIn("cache-cleanup: ${{ matrix.shard == 'app-1' && 'on-success' || 'always' }}", self.workflow)

    def test_profiling_steps_are_strictly_gated_non_blocking_and_short_retention(self):
        expected_gate = (
            "github.repository == '0cwa/collieim-android' && "
            "github.event_name == 'push' && "
            "github.ref == 'refs/heads/main' && "
            "(matrix.shard == 'app-0' || matrix.shard == 'app-1')"
        )
        self.assertIn(f"if: ${{{{ {expected_gate} }}}}", self.workflow)
        self.assertIn(f"PROFILE_GRADLE: ${{{{ {expected_gate} && 'true' || 'false' }}}}", self.workflow)
        self.assertEqual(self.workflow.count(f"if: ${{{{ !cancelled() && {expected_gate} }}}}"), 2)
        self.assertIn("name: gradle-profile-${{ matrix.shard }}-${{ github.run_id }}-${{ github.run_attempt }}", self.workflow)
        self.assertIn("retention-days: 7", self.workflow)
        self.assertIn("if-no-files-found: warn", self.workflow)
        self.assertGreaterEqual(self.workflow.count("continue-on-error: true"), 3)

    def test_run_unit_test_shard_script_preserves_exit_codes_and_profile_flag(self):
        match = re.search(
            r"(?ms)^      - name: Run unit test shard\n.*?^        run: \|\n((?:^          [^\n]*\n)+)",
            self.workflow,
        )
        self.assertIsNotNone(match, "Missing Run unit test shard script")
        script = dedent(match[1])

        with TemporaryDirectory() as directory:
            root = Path(directory)
            runner_temp = root / "runner-temp"
            runner_temp.mkdir()
            args_log = root / "args.txt"
            gradlew = root / "gradlew"
            gradlew.write_text(
                "#!/usr/bin/env bash\n"
                "printf '%s\\n' \"$*\" > \"$ARGS_LOG\"\n"
                "exit \"${FAKE_EXIT_CODE:-0}\"\n",
                encoding="utf-8",
            )
            gradlew.chmod(gradlew.stat().st_mode | stat.S_IXUSR)

            def run_shard(shard: str, profile: str, fake_exit: int = 0) -> subprocess.CompletedProcess[str]:
                timing_path = runner_temp / "gradle-profile-timing.json"
                if timing_path.exists():
                    timing_path.unlink()
                return subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", script],
                    cwd=root,
                    text=True,
                    capture_output=True,
                    env={
                        **os.environ,
                        "SHARD": shard,
                        "PROFILE_GRADLE": profile,
                        "RUNNER_TEMP": str(runner_temp),
                        "ARGS_LOG": str(args_log),
                        "FAKE_EXIT_CODE": str(fake_exit),
                    },
                )

            # Trusted main push app-0: enables --profile, writes timing, preserves exit 0.
            res = run_shard("app-0", "true", fake_exit=0)
            self.assertEqual(res.returncode, 0)
            self.assertIn("--profile", args_log.read_text(encoding="utf-8"))
            self.assertIn("-PcollieAppTestShard=0", args_log.read_text(encoding="utf-8"))
            timing = json.loads((runner_temp / "gradle-profile-timing.json").read_text(encoding="utf-8"))
            self.assertEqual(timing["exit_code"], 0)
            self.assertGreaterEqual(timing["duration_seconds"], 0)

            # Trusted main push app-1 failure: still records timing and preserves exact failure code.
            res_fail = run_shard("app-1", "true", fake_exit=1)
            self.assertEqual(res_fail.returncode, 1)
            self.assertIn("--profile", args_log.read_text(encoding="utf-8"))
            self.assertIn("-PcollieAppTestShard=1", args_log.read_text(encoding="utf-8"))
            timing_fail = json.loads((runner_temp / "gradle-profile-timing.json").read_text(encoding="utf-8"))
            self.assertEqual(timing_fail["exit_code"], 1)

            # PR or workflow_dispatch app-0: no --profile flag and no timing file.
            res_pr = run_shard("app-0", "false", fake_exit=0)
            self.assertEqual(res_pr.returncode, 0)
            self.assertNotIn("--profile", args_log.read_text(encoding="utf-8"))
            self.assertFalse((runner_temp / "gradle-profile-timing.json").exists())

            # modules shard: never profiled.
            res_mod = run_shard("modules", "true", fake_exit=0)
            self.assertEqual(res_mod.returncode, 0)
            self.assertNotIn("--profile", args_log.read_text(encoding="utf-8"))
            self.assertIn("testDebugUnitTest", args_log.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
