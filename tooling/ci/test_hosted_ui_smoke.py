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


class VerifyTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.app = self.root / 'app.apk'
        self.test = self.root / 'test.apk'
        self.app.write_bytes(b'app bytes')
        self.test.write_bytes(b'test bytes')
        manifest = json.loads((HERE / 'ui_smoke_manifest.json').read_text())['editions']['stable']
        before = {
            manifest['app_apk']: hosted.digest(self.app),
            manifest['test_apk']: hosted.digest(self.test),
        }
        hashes = ''.join(f'{value}  {name}\n' for name, value in before.items())
        self.before = self.root / 'apk-before.txt'
        self.after = self.root / 'apk-after.txt'
        self.before.write_text(hashes)
        self.after.write_text(hashes)
        self.source = self.root / 'source.txt'
        self.source.write_text('e' * 40 + '\n' + 'f' * 40 + '\n')
        self.resolved = self.root / 'resolved.json'
        self.resolved.write_text(json.dumps({
            'repository': 'owner/repo', 'run_id': '42', 'run_attempt': '1',
            'head_sha': 'b' * 40, 'event': 'pull_request', 'pr_head_sha': 'b' * 40,
            'app_sha': 'b' * 40,
            'app_artifact_name': 'collie-debug-' + 'b' * 40,
            'test_artifact_name': 'ui-smoke-stable-test-' + 'e' * 40,
            'test_sha': 'e' * 40,
        }))

    def tearDown(self):
        self.temp.cleanup()

    def check(self):
        args = hosted.argparse.Namespace(
            resolved=str(self.resolved), evidence_source=str(self.source),
            evidence_before=str(self.before), evidence_after=str(self.after),
            manifest=str(HERE / 'ui_smoke_manifest.json'), app_apk=str(self.app),
            test_apk=str(self.test), output=str(self.root / 'checkout-sha.txt'))
        commit = {'sha': 'e' * 40, 'commit': {'tree': {'sha': 'f' * 40}},
                  'parents': [{'sha': 'a' * 40}, {'sha': 'b' * 40}]}
        with mock.patch.dict(hosted.os.environ, {'GITHUB_TOKEN': 'test-token'}), \
                mock.patch.object(hosted, 'api', return_value=commit):
            hosted.verify(args)

    def test_accepts_verified_pr_merge_artifacts(self):
        self.check()
        self.assertEqual((self.root / 'checkout-sha.txt').read_text(), 'e' * 40 + '\n' + 'f' * 40 + '\n')

    def test_rejects_mismatched_downloaded_apk_and_source_sha(self):
        self.app.write_bytes(b'different app')
        with self.assertRaisesRegex(ValueError, 'APK hashes'):
            self.check()
        self.app.write_bytes(b'app bytes')
        self.source.write_text('c' * 40 + '\n' + 'f' * 40 + '\n')
        with self.assertRaisesRegex(ValueError, 'checkout SHA'):
            self.check()

    def test_rejects_changed_apk_pair_during_producer_run(self):
        self.after.write_text(self.after.read_text().replace(hosted.digest(self.test), '0' * 64))
        with self.assertRaisesRegex(ValueError, 'changed during'):
            self.check()


class ResolveTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.output = Path(self.temp.name) / 'resolved.json'
        self.run = {
            'id': 42, 'repository': {'full_name': 'owner/repo'},
            'path': '.github/workflows/debug-apk.yml@refs/pull/9/merge',
            'status': 'completed', 'conclusion': 'success', 'event': 'pull_request',
            'head_sha': 'b' * 40, 'run_attempt': 1,
            'pull_requests': [{'head': {'sha': 'b' * 40}, 'merge_commit_sha': 'e' * 40}],
        }
        self.artifacts = {'artifacts': [
            {'id': 10, 'name': 'collie-debug-' + 'b' * 40},
            {'id': 11, 'name': 'ui-smoke-stable-test-' + 'e' * 40},
            {'id': 12, 'name': 'ui-smoke-stable-api35-42-1'},
        ]}

    def tearDown(self):
        self.temp.cleanup()

    def test_selects_exact_workflow_artifact_pair_and_run_attempt_evidence(self):
        def fake_api(repository, path, token):
            return self.run if path == 'actions/runs/42' else self.artifacts

        args = hosted.argparse.Namespace(repository='owner/repo', run_id='42', output=str(self.output))
        with mock.patch.dict(hosted.os.environ, {'GITHUB_TOKEN': 'test-token'}), \
                mock.patch.object(hosted, 'api', side_effect=fake_api):
            hosted.resolve(args)
        resolved = json.loads(self.output.read_text())
        self.assertEqual(resolved['test_sha'], 'e' * 40)
        self.assertEqual(resolved['app_artifact_id'], '10')
        self.assertEqual(resolved['test_artifact_id'], '11')
        self.assertEqual(resolved['evidence_artifact_id'], '12')

    def test_rejects_duplicate_or_wrong_workflow_runs(self):
        args = hosted.argparse.Namespace(repository='owner/repo', run_id='42', output=str(self.output))
        with mock.patch.dict(hosted.os.environ, {'GITHUB_TOKEN': 'test-token'}), \
                mock.patch.object(hosted, 'api', side_effect=lambda repository, path, token: dict(self.run, path='other.yml') if path == 'actions/runs/42' else self.artifacts):
            with self.assertRaisesRegex(ValueError, 'successful completed run'):
                hosted.resolve(args)
        self.artifacts['artifacts'].append({'id': 13, 'name': 'ui-smoke-stable-test-' + 'c' * 40})
        with mock.patch.dict(hosted.os.environ, {'GITHUB_TOKEN': 'test-token'}), \
                mock.patch.object(hosted, 'api', side_effect=lambda repository, path, token: self.run if path == 'actions/runs/42' else self.artifacts):
            with self.assertRaisesRegex(ValueError, 'provenance evidence'):
                hosted.resolve(args)


if __name__ == '__main__':
    unittest.main()
