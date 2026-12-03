from pathlib import Path
import unittest
from unittest.mock import patch

import release_reporting_only as report


class ReportingOnlyTests(unittest.TestCase):
    def setUp(self):
        self.before = (Path(__file__).parents[2] / report.WORKFLOW).read_bytes()
        self.after = self.before.replace(
            b'          out = Path(os.environ["RUNNER_TEMP"]) / "gradle-profile"',
            b'          # Explain the profile directory.\n'
            b'          out = Path(os.environ["RUNNER_TEMP"]) / "gradle-profile"',
        )
        self.assertNotEqual(self.before, self.after)

    def test_existing_main_profile_script_can_change(self):
        with patch.object(report, "git", side_effect=[
            report.WORKFLOW.encode() + b"\0",
            b"100644 blob base\tpath\n", self.before,
            b"100644 blob head\tpath\n", self.after,
        ]):
            self.assertTrue(report.reporting_only("base", "head"))

    def test_other_workflow_changes_are_visible_to_comparison(self):
        baseline = report.without_profile_script(self.before)
        self.assertIsNotNone(baseline)
        for before, after in (
            (b"continue-on-error: true", b"continue-on-error: false"),
            (b"retention-days: 7", b"retention-days: 14"),
            (b"github.event_name == 'push'", b"github.event_name == 'pull_request'"),
            (b"  production-build:", b"  production-build-renamed:"),
            (b"Keep Gradle profile diagnostics", b"Upload different diagnostic evidence"),
            (b"        run: |", b"        run: >"),
        ):
            with self.subTest(field=before):
                self.assertNotEqual(baseline, report.without_profile_script(self.after.replace(before, after)))

    def test_other_paths_and_classifier_changes_fail_closed(self):
        for other in (b"tooling/ci/release_reporting_only.py", b"app/build.gradle.kts"):
            with self.subTest(path=other), patch.object(
                report, "git", return_value=report.WORKFLOW.encode() + b"\0" + other + b"\0"
            ) as git:
                self.assertFalse(report.reporting_only("base", "head"))
                git.assert_called_once()
                self.assertIn("--ignore-submodules=none", git.call_args.args)

    def test_other_yaml_line_separators_fail_closed(self):
        for separator in (b"\r", b"\xc2\x85", b"\xe2\x80\xa8", b"\xe2\x80\xa9"):
            with self.subTest(separator=separator):
                injected = self.after.replace(b"          # Explain", b"          #" + separator + b"      # Explain")
                self.assertIsNone(report.without_profile_script(injected))

    def test_duplicate_profile_step_and_non_regular_workflow_fail_closed(self):
        self.assertIsNone(report.without_profile_script(self.before + report.PROFILE_STEP))
        with patch.object(report, "git", side_effect=[
            report.WORKFLOW.encode() + b"\0", b"120000 blob base\tpath\n",
        ]):
            self.assertFalse(report.reporting_only("base", "head"))
