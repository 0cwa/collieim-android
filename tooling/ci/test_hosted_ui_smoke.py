"""Focused tests for artifact provenance checks used by hosted API 35 runs."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest import mock

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location('hosted_ui_smoke', HERE / 'hosted_ui_smoke.py')
hosted = importlib.util.module_from_spec(spec)
spec.loader.exec_module(hosted)


class HostedSmokeTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.app = self.root / 'app.apk'
        self.test = self.root / 'test.apk'
        self.app.write_bytes(b'app bytes')
        self.test.write_bytes(b'test bytes')
        self.resolved = {
            'repository': 'owner/repo', 'run_id': '42', 'run_attempt': '1',
            'head_sha': 'b' * 40, 'event': 'pull_request', 'status': 'in_progress',
            'conclusion': None, 'app_artifact_id': '10', 'test_artifact_id': '11',
            'app_artifact_name': 'collie-debug-' + 'b' * 40,
            'test_artifact_name': 'ui-smoke-stable-test-' + 'e' * 40, 'test_sha': 'e' * 40,
            'artifacts': [
                {'id': '10', 'name': 'collie-debug-' + 'b' * 40, 'expired': False},
                {'id': '11', 'name': 'ui-smoke-stable-test-' + 'e' * 40, 'expired': False},
            ],
        }
        self.resolved_path = self.root / 'resolved.json'
        self.resolved_path.write_text(json.dumps(self.resolved))
        self.commit = {'sha': 'e' * 40, 'commit': {'tree': {'sha': 'f' * 40}},
                       'parents': [{'sha': 'a' * 40}, {'sha': 'b' * 40}]}

    def tearDown(self):
        self.temp.cleanup()

    def verify_sidecars(self):
        source = self.root / 'source.txt'
        source.write_text('e' * 40 + '\n' + 'f' * 40 + '\n')
        hashes = self.root / 'apk-before.txt'
        hashes.write_text(f'{hosted.digest(self.app)}  {hosted.APP_PATH}\n'
                          f'{hosted.digest(self.test)}  {hosted.TEST_PATH}\n')
        attempt = self.root / 'attempt.json'
        attempt.write_text(json.dumps({
            'repository': 'owner/repo', 'workflow': hosted.WORKFLOW, 'run_id': '42',
            'run_attempt': '1', 'event': 'pull_request', 'head_sha': 'b' * 40,
            'github_sha': 'e' * 40, 'pr_head_sha': 'b' * 40,
            'app_artifact_name': self.resolved['app_artifact_name'],
            'test_artifact_name': self.resolved['test_artifact_name'], 'app_artifact_id': '10',
        }))
        args = hosted.argparse.Namespace(
            resolved=str(self.resolved_path), attempt=str(attempt), source=str(source), hashes=str(hashes),
            app_apk=str(self.app), test_apk=str(self.test), output=str(self.root / 'identity.txt'))
        with mock.patch.dict(hosted.os.environ, {'GITHUB_TOKEN': 'test-token'}), \
                mock.patch.object(hosted, 'api', return_value=self.commit):
            hosted.verify_sidecars(args)
        return attempt, hashes, source, args

    def test_writer_records_actual_checkout_and_both_apk_hashes(self):
        output = self.root / 'sidecars'
        args = hosted.argparse.Namespace(app_apk=str(self.app), test_apk=str(self.test), output_dir=str(output))
        env = {
            'GITHUB_REPOSITORY': 'owner/repo', 'GITHUB_RUN_ID': '42', 'GITHUB_RUN_ATTEMPT': '1',
            'GITHUB_EVENT_NAME': 'pull_request', 'GITHUB_SHA': 'e' * 40, 'PR_HEAD_SHA': 'b' * 40,
            'APP_ARTIFACT_ID': '10',
        }
        with mock.patch.dict(hosted.os.environ, env), \
                mock.patch.object(hosted.subprocess, 'check_output', side_effect=['e' * 40 + '\n', 'f' * 40 + '\n']):
            hosted.write_sidecars(args)
        self.assertEqual((output / 'source.txt').read_text(), 'e' * 40 + '\n' + 'f' * 40 + '\n')
        self.assertEqual(hosted.parse_hashes(output / 'apk-before.txt'), {
            hosted.APP_PATH: hosted.digest(self.app), hosted.TEST_PATH: hosted.digest(self.test)})
        attempt = json.loads((output / 'attempt.json').read_text())
        self.assertEqual(attempt['app_artifact_name'], 'collie-debug-' + 'b' * 40)
        self.assertEqual(attempt['test_artifact_name'], 'ui-smoke-stable-test-' + 'e' * 40)

    def test_sidecars_verify_synthetic_merge_and_apk_hashes(self):
        _, _, _, args = self.verify_sidecars()
        self.assertEqual(Path(args.output).read_text(), 'e' * 40 + '\n' + 'f' * 40 + '\n')

    def test_sidecars_reject_partial_or_mismatched_attempt_provenance(self):
        attempt, hashes, source, args = self.verify_sidecars()
        data = json.loads(attempt.read_text())
        data['run_attempt'] = '2'
        attempt.write_text(json.dumps(data))
        with self.assertRaisesRegex(ValueError, 'selected producer run'):
            hosted.verify_sidecars(args)
        attempt, hashes, source, args = self.verify_sidecars()
        hashes.write_text(hashes.read_text().replace(hosted.digest(self.app), '0' * 64))
        with self.assertRaisesRegex(ValueError, 'downloaded APK hashes'):
            hosted.verify_sidecars(args)

    def test_pr_sidecar_requires_synthetic_merge_second_parent(self):
        self.verify_sidecars()
        wrong_commit = {'sha': 'e' * 40, 'commit': {'tree': {'sha': 'f' * 40}},
                        'parents': [{'sha': 'a' * 40}, {'sha': 'c' * 40}]}
        source = self.root / 'source.txt'
        hashes = self.root / 'apk-before.txt'
        attempt = self.root / 'attempt.json'
        args = hosted.argparse.Namespace(
            resolved=str(self.resolved_path), attempt=str(attempt), source=str(source), hashes=str(hashes),
            app_apk=str(self.app), test_apk=str(self.test), output=str(self.root / 'identity.txt'))
        with mock.patch.dict(hosted.os.environ, {'GITHUB_TOKEN': 'test-token'}), \
                mock.patch.object(hosted, 'api', return_value=wrong_commit):
            with self.assertRaisesRegex(ValueError, 'synthetic merge'):
                hosted.verify_sidecars(args)

    def test_legacy_evidence_requires_successful_finished_workflow(self):
        self.resolved['status'] = 'in_progress'
        source = self.root / 'source.txt'
        source.write_text('e' * 40 + '\n' + 'f' * 40 + '\n')
        args = hosted.argparse.Namespace(resolved=str(self.resolved_path), evidence_source=str(source),
                                         evidence_before='unused', evidence_after='unused', manifest='unused',
                                         app_apk=str(self.app), test_apk=str(self.test), output='unused')
        with self.assertRaisesRegex(ValueError, 'completed successful'):
            hosted.verify(args)

    def test_resolve_accepts_running_build_with_exact_successful_build_job(self):
        output = self.root / 'resolved-from-api.json'
        run = {
            'id': 42, 'repository': {'full_name': 'owner/repo'},
            'path': '.github/workflows/debug-apk.yml@refs/pull/9/merge',
            'status': 'in_progress', 'event': 'pull_request', 'head_sha': 'b' * 40, 'run_attempt': 1,
        }
        artifacts = {'artifacts': [
            {'id': 10, 'name': 'collie-debug-' + 'b' * 40},
            {'id': 11, 'name': 'ui-smoke-stable-test-' + 'e' * 40},
        ]}
        jobs = {'jobs': [{'id': 9, 'name': 'Debug APK', 'status': 'completed', 'conclusion': 'success'}]}

        def fake_api(repository, path, token):
            if path == 'actions/runs/42': return run
            if '/jobs?' in path: return jobs
            return artifacts

        args = hosted.argparse.Namespace(repository='owner/repo', run_id='42', output=str(output))
        with mock.patch.dict(hosted.os.environ, {'GITHUB_TOKEN': 'test-token'}), \
                mock.patch.object(hosted, 'api', side_effect=fake_api):
            hosted.resolve(args)
        result = json.loads(output.read_text())
        self.assertEqual(result['evidence_artifact_id'], '')
        self.assertEqual(result['test_sha'], 'e' * 40)


if __name__ == '__main__':
    unittest.main()
