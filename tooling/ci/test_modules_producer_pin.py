"""Verify modules-producer.yml pin integrity and required non-app task coverage."""

import importlib.util
import io
import json
from contextlib import redirect_stdout
from pathlib import Path
import subprocess
import tempfile
import unittest


SCRIPT = Path(__file__).with_name("check_modules_producer_pin.py")
SPEC = importlib.util.spec_from_file_location("check_modules_producer_pin", SCRIPT)
pin_check = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(pin_check)

ROOT = Path(__file__).resolve().parents[2]


class ModulesProducerPinTests(unittest.TestCase):
    def _git(self, repo, *args):
        return subprocess.run(
            ["git", *args],
            cwd=repo,
            check=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
        ).stdout.strip()

    def _create_fixture_repo(self, directory):
        repo = Path(directory) / "repo"
        repo.mkdir()
        self._git(repo, "init", "-q", "-b", "main")
        self._git(repo, "config", "user.email", "test@example.invalid")
        self._git(repo, "config", "user.name", "Test")
        self._git(repo, "config", "commit.gpgsign", "false")

        (repo / ".github/workflows").mkdir(parents=True)
        (repo / ".github/ci-required-tests.json").write_text(json.dumps({
            "schema": 1,
            "required_tasks": [
                "app:testProdWebsiteDebugUnitTest",
                "core:util:testDebugUnitTest",
                "lib:collie-core:test",
                "tooling:fast-lint:test",
            ],
            "security_suites": [],
        }), encoding="utf-8")
        (repo / "settings.gradle.kts").write_text(
            'project(":fast-lint").projectDir = file("tooling/fast-lint")\n',
            encoding="utf-8",
        )
        producer_v1 = (
            "jobs:\n"
            "  modules-tests:\n"
            "    steps:\n"
            "      - name: Run modules shard\n"
            "        run: |\n"
            "          ./gradlew --no-daemon testDebugUnitTest :lib:collie-core:test :fast-lint:test\n"
        )
        (repo / ".github/workflows/modules-producer.yml").write_text(producer_v1, encoding="utf-8")
        self._git(repo, "add", ".")
        self._git(repo, "commit", "-qm", "initial producer")
        sha1 = self._git(repo, "rev-parse", "HEAD")

        pr_template = (
            "jobs:\n"
            "  unit-test-shards:\n"
            "    steps:\n"
            "      - name: Run unit test shard\n"
            "        run: |\n"
            '          if [ "$SHARD" = modules ]; then\n'
            "            ./gradlew --no-daemon testDebugUnitTest :lib:collie-core:test :fast-lint:test\n"
            "          elif [ \"$PROFILE_GRADLE\" = true ]; then\n"
            "            ./gradlew :app:testProdWebsiteDebugUnitTest\n"
            "          fi\n"
            "  modules-pr-producer:\n"
            "    uses: 0cwa/collieim-android/.github/workflows/modules-producer.yml@{sha}\n"
        )
        (repo / ".github/workflows/pr.yml").write_text(pr_template.format(sha=sha1), encoding="utf-8")
        self._git(repo, "add", ".")
        self._git(repo, "commit", "-qm", "pin producer")
        return repo, sha1, pr_template

    def test_repository_pin_and_task_coverage_pass(self):
        output = io.StringIO()
        with redirect_stdout(output):
            pinned = pin_check.check_modules_producer_pin(ROOT)
        self.assertRegex(pinned, r"^[0-9a-f]{40}$")
        self.assertIn(f"PASS: modules-producer.yml@{pinned}", output.getvalue())

    def test_rejects_stale_pin_when_producer_workflow_changes(self):
        with tempfile.TemporaryDirectory() as directory:
            repo, sha1, pr_template = self._create_fixture_repo(directory)
            producer = repo / ".github/workflows/modules-producer.yml"
            producer.write_text(producer.read_text(encoding="utf-8") + "# updated\n", encoding="utf-8")
            self._git(repo, "add", ".")
            self._git(repo, "commit", "-qm", "update producer without updating pin")
            sha2 = self._git(repo, "rev-parse", "HEAD")

            with self.assertRaisesRegex(ValueError, "does not match current"):
                pin_check.check_modules_producer_pin(repo)

            (repo / ".github/workflows/pr.yml").write_text(pr_template.format(sha=sha2), encoding="utf-8")
            with redirect_stdout(io.StringIO()):
                self.assertEqual(pin_check.check_modules_producer_pin(repo), sha2)
            self.assertNotEqual(sha1, sha2)

    def test_rejects_missing_required_jvm_task_in_pr_or_producer(self):
        with tempfile.TemporaryDirectory() as directory:
            repo, _, pr_template = self._create_fixture_repo(directory)
            producer = repo / ".github/workflows/modules-producer.yml"
            producer.write_text(
                producer.read_text(encoding="utf-8").replace(":lib:collie-core:test ", ""),
                encoding="utf-8",
            )
            self._git(repo, "add", ".")
            self._git(repo, "commit", "-qm", "drop task from producer")
            sha2 = self._git(repo, "rev-parse", "HEAD")
            (repo / ".github/workflows/pr.yml").write_text(pr_template.format(sha=sha2), encoding="utf-8")

            with self.assertRaisesRegex(ValueError, ":lib:collie-core:test"):
                pin_check.check_modules_producer_pin(repo)

            policy_path = repo / ".github/ci-required-tests.json"
            policy = json.loads(policy_path.read_text(encoding="utf-8"))
            policy["required_tasks"].append("lib:new-jvm:test")
            policy_path.write_text(json.dumps(policy), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, ":lib:new-jvm:test"):
                pin_check.check_modules_producer_pin(repo)

    def test_rejects_non_sha_or_unknown_commit_pin(self):
        with tempfile.TemporaryDirectory() as directory:
            repo, _, pr_template = self._create_fixture_repo(directory)
            pr_path = repo / ".github/workflows/pr.yml"
            pr_path.write_text(pr_template.format(sha="main"), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "40-char commit SHA"):
                pin_check.check_modules_producer_pin(repo)

            pr_path.write_text(pr_template.format(sha="0" * 40), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "unknown modules-producer.yml commit"):
                pin_check.check_modules_producer_pin(repo)

    def test_shallow_clone_checks_task_coverage_and_respects_require_git_pin(self):
        with tempfile.TemporaryDirectory() as directory:
            repo, _, _ = self._create_fixture_repo(directory)
            shallow = Path(directory) / "shallow"
            subprocess.run(
                ["git", "clone", "--quiet", "--depth=1", f"file://{repo}", str(shallow)],
                check=True,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
            )
            output = io.StringIO()
            with redirect_stdout(output):
                pin_check.check_modules_producer_pin(shallow)
            self.assertIn("shallow clone skipped Git history check", output.getvalue())

            with self.assertRaisesRegex(ValueError, "unknown modules-producer.yml commit"):
                pin_check.check_modules_producer_pin(shallow, require_git_pin=True)

            pr_path = shallow / ".github/workflows/pr.yml"
            pr_path.write_text(
                pr_path.read_text(encoding="utf-8").replace(":lib:collie-core:test ", ""),
                encoding="utf-8",
            )
            with self.assertRaisesRegex(ValueError, ":lib:collie-core:test"):
                pin_check.check_modules_producer_pin(shallow)


if __name__ == "__main__":
    unittest.main()
