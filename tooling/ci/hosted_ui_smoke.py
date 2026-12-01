#!/usr/bin/env python3
"""Resolve and verify a successful debug-apk run for hosted API 35 instrumentation."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import subprocess
import urllib.error
import urllib.request

WORKFLOW = '.github/workflows/debug-apk.yml'
SHA = re.compile(r'^[0-9a-f]{40}$')
APP_PATH = 'app/build/outputs/apk/prodWebsite/debug/app-prod-website-debug.apk'
TEST_PATH = 'app/build/outputs/apk/androidTest/prodWebsite/debug/app-prod-website-debug-androidTest.apk'


def write_sidecars(args):
    repository = os.environ['GITHUB_REPOSITORY']
    run_id = os.environ['GITHUB_RUN_ID']
    run_attempt = os.environ['GITHUB_RUN_ATTEMPT']
    event = os.environ['GITHUB_EVENT_NAME']
    github_sha = os.environ['GITHUB_SHA']
    checkout_sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], text=True).strip()
    tree = subprocess.check_output(['git', 'rev-parse', 'HEAD^{tree}'], text=True).strip()
    pr_head_sha = os.environ.get('PR_HEAD_SHA') or None
    if (not re.fullmatch(r'[1-9][0-9]{0,18}', run_id) or not re.fullmatch(r'[1-9][0-9]{0,18}', run_attempt)
            or event not in ('pull_request', 'push', 'workflow_dispatch')
            or not SHA.fullmatch(github_sha) or checkout_sha != github_sha or not SHA.fullmatch(tree)):
        raise ValueError('producer checkout or workflow identity is invalid')
    if event == 'pull_request':
        if not isinstance(pr_head_sha, str) or not SHA.fullmatch(pr_head_sha):
            raise ValueError('pull request head SHA is missing or invalid')
    elif pr_head_sha is not None:
        raise ValueError('non-PR workflow unexpectedly has a PR head SHA')
    app_artifact_id = os.environ['APP_ARTIFACT_ID']
    if not re.fullmatch(r'[1-9][0-9]*', app_artifact_id):
        raise ValueError('Stable app artifact ID is missing')
    app_name = f'collie-debug-{pr_head_sha or github_sha}'
    test_name = f'ui-smoke-stable-test-{github_sha}'
    output = Path(args.output_dir)
    output.mkdir(parents=True, exist_ok=True)
    (output / 'source.txt').write_text(f'{checkout_sha}\n{tree}\n')
    hashes = {APP_PATH: digest(Path(args.app_apk)), TEST_PATH: digest(Path(args.test_apk))}
    (output / 'apk-before.txt').write_text(''.join(f'{value}  {path}\n' for path, value in hashes.items()))
    (output / 'attempt.json').write_text(json.dumps({
        'repository': repository, 'workflow': WORKFLOW, 'run_id': run_id,
        'run_attempt': run_attempt, 'event': event, 'head_sha': pr_head_sha or github_sha,
        'github_sha': github_sha, 'pr_head_sha': pr_head_sha,
        'app_artifact_name': app_name, 'test_artifact_name': test_name,
        'app_artifact_id': app_artifact_id,
    }, sort_keys=True) + '\n')
    print(f'Recorded Stable APK provenance sidecars for {repository} run {run_id} attempt {run_attempt}')


def api(repository, path, token):
    request = urllib.request.Request(
        f'https://api.github.com/repos/{repository}/{path}',
        headers={'Accept': 'application/vnd.github+json', 'Authorization': f'Bearer {token}',
                 'X-GitHub-Api-Version': '2022-11-28'},
    )
    with urllib.request.urlopen(request, timeout=30) as response:
        return json.load(response)


def resolve(args):
    if not re.fullmatch(r'[1-9][0-9]{0,18}', args.run_id):
        raise ValueError('producer run ID must be a positive numeric GitHub run ID')
    token = os.environ.get('GITHUB_TOKEN')
    if not token:
        raise ValueError('GITHUB_TOKEN is required to read workflow run metadata')
    run = api(args.repository, f'actions/runs/{args.run_id}', token)
    if (str(run.get('id')) != args.run_id or run.get('repository', {}).get('full_name') != args.repository
            or run.get('path', '').split('@', 1)[0] != WORKFLOW
            or run.get('status') not in ('in_progress', 'completed')):
        raise ValueError('producer must be a run of debug-apk.yml in this repository')
    if run.get('event') not in ('pull_request', 'push', 'workflow_dispatch'):
        raise ValueError('unsupported producer event')
    if not isinstance(run.get('head_sha'), str) or not SHA.fullmatch(run['head_sha']):
        raise ValueError('producer run has an invalid head SHA')
    attempt = str(run['run_attempt'])
    jobs = api(args.repository, f'actions/runs/{args.run_id}/attempts/{attempt}/jobs?per_page=100', token).get('jobs', [])
    build_jobs = [job for job in jobs if job.get('name') == 'Debug APK' and job.get('status') == 'completed'
                  and job.get('conclusion') == 'success']
    if len(build_jobs) != 1:
        raise ValueError('selected producer attempt does not have one successful completed Debug APK job')
    artifacts = api(args.repository, f'actions/runs/{args.run_id}/artifacts?per_page=100', token).get('artifacts', [])
    live = [item for item in artifacts if not item.get('expired')]
    app_name = f'collie-debug-{run["head_sha"]}'
    app_matches = [item for item in live if item['name'] == app_name]
    test_matches = [item for item in live if item['name'].startswith('ui-smoke-stable-test-')
                    and SHA.fullmatch(item['name'].removeprefix('ui-smoke-stable-test-'))]
    evidence_name = f'ui-smoke-stable-api35-{run["id"]}-{attempt}'
    evidence_matches = [item for item in live if item['name'] == evidence_name]
    if len(app_matches) != 1 or len(test_matches) != 1 or len(evidence_matches) > 1:
        raise ValueError('producer attempt lacks a unique app/test APK pair or has duplicate legacy evidence')
    app_artifact, test_artifact = app_matches[0], test_matches[0]
    evidence_artifact = evidence_matches[0] if evidence_matches else None
    selected = {'app_artifact_id': str(app_artifact['id']), 'test_artifact_id': str(test_artifact['id']),
                'evidence_artifact_id': str(evidence_artifact['id']) if evidence_artifact else '',
                'app_artifact_name': app_name, 'test_artifact_name': test_artifact['name'],
                'app_sha': run['head_sha'],
                'test_sha': test_artifact['name'].removeprefix('ui-smoke-stable-test-'),
                'evidence_artifact_name': evidence_name if evidence_artifact else ''}
    output = Path(args.output)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps({
        'repository': args.repository,
        'run_id': str(run['id']),
        'run_attempt': attempt,
        'head_sha': run['head_sha'],
        'event': run['event'],
        'status': run.get('status'),
        'conclusion': run.get('conclusion'),
        'artifacts': [{'id': str(item['id']), 'name': item['name'], 'expired': item.get('expired', False)}
                      for item in artifacts],
        **selected,
    }, sort_keys=True) + '\n')
    print(f"Resolved app and Stable test APK artifacts for debug-apk run {run['id']} attempt {attempt}")


def verify(args):
    resolved = json.loads(Path(args.resolved).read_text())
    if resolved.get('status') != 'completed' or resolved.get('conclusion') != 'success':
        raise ValueError('legacy API 35 evidence requires a completed successful producer workflow')
    identity = Path(args.evidence_source).read_text().splitlines()
    if len(identity) != 2 or any(not SHA.fullmatch(value) for value in identity):
        raise ValueError('Stable API 35 evidence has invalid checkout SHA or Git tree')
    checkout_sha, tree = identity
    if resolved['test_sha'] != checkout_sha:
        raise ValueError('Stable test artifact name does not match the actual producer checkout SHA')
    if resolved['event'] != 'pull_request' and checkout_sha != resolved['head_sha']:
        raise ValueError('producer checkout SHA does not match its run head SHA')
    if not SHA.fullmatch(resolved['app_sha']):
        raise ValueError('producer app artifact has an invalid source SHA')
    if (resolved['app_artifact_name'] != f'collie-debug-{resolved["app_sha"]}'
            or resolved['test_artifact_name'] != f'ui-smoke-stable-test-{checkout_sha}'):
        raise ValueError('artifact names do not match their recorded PR head and checkout SHAs')
    token = os.environ.get('GITHUB_TOKEN')
    if not token:
        raise ValueError('GITHUB_TOKEN is required to verify the producer Git commit')
    commit = api(resolved['repository'], f'commits/{checkout_sha}', token)
    if commit.get('sha') != checkout_sha or commit.get('commit', {}).get('tree', {}).get('sha') != tree:
        raise ValueError('producer GitHub commit object does not match its checked-out SHA and tree')
    parent_shas = {parent.get('sha') for parent in commit.get('parents', [])}
    if resolved['event'] == 'pull_request' and (len(parent_shas) != 2 or commit['parents'][1].get('sha') != resolved['head_sha']
                                                  or resolved['app_sha'] != resolved['head_sha']):
        raise ValueError('PR checkout is not the synthetic merge commit for the producer run head SHA')
    before = parse_hashes(Path(args.evidence_before))
    after = parse_hashes(Path(args.evidence_after))
    if before != after:
        raise ValueError('producer UI smoke evidence reports APKs changed during its test run')
    manifest = json.loads(Path(args.manifest).read_text())['editions']['stable']
    expected = {manifest['app_apk']: digest(Path(args.app_apk)), manifest['test_apk']: digest(Path(args.test_apk))}
    if before != expected:
        raise ValueError('downloaded APK pair does not match the APK hashes recorded in producer evidence')
    Path(args.output).write_text(checkout_sha + '\n' + tree + '\n')
    print(f'Verified producer run, artifacts, source checkout {checkout_sha}, Git tree {tree}, and APK digests')


def verify_sidecars(args):
    resolved = json.loads(Path(args.resolved).read_text())
    attempt = json.loads(Path(args.attempt).read_text())
    identity = Path(args.source).read_text().splitlines()
    if len(identity) != 2 or any(not SHA.fullmatch(value) for value in identity):
        raise ValueError('Stable test artifact has invalid checkout SHA or Git tree')
    checkout_sha, tree = identity
    if (attempt.get('repository') != resolved['repository'] or attempt.get('workflow') != WORKFLOW
            or str(attempt.get('run_id')) != resolved['run_id']
            or str(attempt.get('run_attempt')) != resolved['run_attempt']
            or attempt.get('event') != resolved['event'] or attempt.get('head_sha') != resolved['head_sha']
            or attempt.get('app_artifact_id') != resolved['app_artifact_id']
            or attempt.get('app_artifact_name') != resolved['app_artifact_name']
            or attempt.get('test_artifact_name') != resolved['test_artifact_name']):
        raise ValueError('APK sidecars do not match the selected producer run, attempt, and artifacts')
    if attempt.get('github_sha') != checkout_sha:
        raise ValueError('APK sidecar checkout SHA does not match GITHUB_SHA')
    if resolved['event'] == 'pull_request':
        if attempt.get('pr_head_sha') != resolved['head_sha'] or attempt.get('github_sha') != checkout_sha:
            raise ValueError('PR sidecar head SHA does not match the producer run head SHA')
    elif attempt.get('pr_head_sha') is not None or checkout_sha != resolved['head_sha']:
        raise ValueError('non-PR sidecar SHA does not match the producer run head SHA')
    if resolved['test_sha'] != checkout_sha:
        raise ValueError('Stable test artifact name does not match the producer checkout SHA')
    before = parse_hashes(Path(args.hashes))
    expected = {APP_PATH: digest(Path(args.app_apk)), TEST_PATH: digest(Path(args.test_apk))}
    if before != expected:
        raise ValueError('downloaded APK hashes do not match the Stable test artifact sidecar')
    app_artifact = next((item for item in resolved['artifacts'] if item['id'] == resolved['app_artifact_id']), None)
    test_artifact = next((item for item in resolved['artifacts'] if item['id'] == resolved['test_artifact_id']), None)
    if (not app_artifact or app_artifact.get('expired') or app_artifact.get('name') != resolved['app_artifact_name']
            or not test_artifact or test_artifact.get('expired') or test_artifact.get('name') != resolved['test_artifact_name']):
        raise ValueError('APK sidecars are not paired with the selected available artifacts')
    verify_git_commit(resolved, checkout_sha, tree)
    Path(args.output).write_text(checkout_sha + '\n' + tree + '\n')
    print(f"Verified source and APK sidecars for run {resolved['run_id']} attempt {resolved['run_attempt']}")


def verify_git_commit(resolved, checkout_sha, tree):
    token = os.environ.get('GITHUB_TOKEN')
    if not token:
        raise ValueError('GITHUB_TOKEN is required to verify producer source identity')
    commit = api(resolved['repository'], f'commits/{checkout_sha}', token)
    if commit.get('sha') != checkout_sha or commit.get('commit', {}).get('tree', {}).get('sha') != tree:
        raise ValueError('producer GitHub commit object does not match its checked-out SHA and tree')
    parents = commit.get('parents', [])
    if resolved['event'] == 'pull_request' and (len(parents) != 2 or parents[1].get('sha') != resolved['head_sha']):
        raise ValueError('PR checkout is not the synthetic merge commit for the producer run head SHA')


def digest(path):
    value = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            value.update(block)
    return value.hexdigest()


def parse_hashes(path):
    result = {}
    for line in path.read_text().splitlines():
        parts = line.split(maxsplit=1)
        if len(parts) != 2 or not re.fullmatch(r'[0-9a-f]{64}', parts[0]) or parts[1] in result:
            raise ValueError(f'invalid or duplicate APK hash line in {path.name}')
        result[parts[1]] = parts[0]
    if len(result) != 2:
        raise ValueError(f'{path.name} must contain exactly an app and test APK hash')
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    subparsers = parser.add_subparsers(dest='command', required=True)
    writer_parser = subparsers.add_parser('write-sidecars')
    writer_parser.add_argument('--app-apk', required=True)
    writer_parser.add_argument('--test-apk', required=True)
    writer_parser.add_argument('--output-dir', required=True)
    writer_parser.set_defaults(func=write_sidecars)
    resolve_parser = subparsers.add_parser('resolve')
    resolve_parser.add_argument('--repository', required=True)
    resolve_parser.add_argument('--run-id', required=True)
    resolve_parser.add_argument('--output', required=True)
    resolve_parser.set_defaults(func=resolve)
    verify_parser = subparsers.add_parser('verify')
    verify_parser.add_argument('--resolved', required=True)
    verify_parser.add_argument('--evidence-source', required=True)
    verify_parser.add_argument('--evidence-before', required=True)
    verify_parser.add_argument('--evidence-after', required=True)
    verify_parser.add_argument('--manifest', required=True)
    verify_parser.add_argument('--app-apk', required=True)
    verify_parser.add_argument('--test-apk', required=True)
    verify_parser.add_argument('--output', required=True)
    verify_parser.set_defaults(func=verify)
    sidecar_parser = subparsers.add_parser('verify-sidecars')
    sidecar_parser.add_argument('--resolved', required=True)
    sidecar_parser.add_argument('--attempt', required=True)
    sidecar_parser.add_argument('--source', required=True)
    sidecar_parser.add_argument('--hashes', required=True)
    sidecar_parser.add_argument('--app-apk', required=True)
    sidecar_parser.add_argument('--test-apk', required=True)
    sidecar_parser.add_argument('--output', required=True)
    sidecar_parser.set_defaults(func=verify_sidecars)
    args = parser.parse_args()
    try:
        args.func(args)
    except (OSError, ValueError, KeyError, urllib.error.URLError, json.JSONDecodeError) as error:
        print(f'Hosted UI smoke input failed: {error}', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
