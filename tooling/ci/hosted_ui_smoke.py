#!/usr/bin/env python3
"""Resolve and verify a successful debug-apk run for hosted API 35 instrumentation."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import urllib.error
import urllib.request

WORKFLOW = '.github/workflows/debug-apk.yml'
SHA = re.compile(r'^[0-9a-f]{40}$')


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
            or run.get('status') != 'completed' or run.get('conclusion') != 'success'):
        raise ValueError('producer must be a successful completed run of debug-apk.yml in this repository')
    if run.get('event') not in ('pull_request', 'push', 'workflow_dispatch'):
        raise ValueError('unsupported producer event')
    if not isinstance(run.get('head_sha'), str) or not SHA.fullmatch(run['head_sha']):
        raise ValueError('producer run has an invalid head SHA')
    artifacts = api(args.repository, f'actions/runs/{args.run_id}/artifacts?per_page=100', token).get('artifacts', [])
    live = [item for item in artifacts if not item.get('expired')]
    app_matches = [item for item in live if item['name'].startswith('collie-debug-')
                   and SHA.fullmatch(item['name'].removeprefix('collie-debug-'))]
    evidence_name = f'ui-smoke-stable-api35-{run["id"]}-{run["run_attempt"]}'
    evidence_matches = [item for item in live if item['name'] == evidence_name]
    test_matches = [item for item in live if item['name'].startswith('ui-smoke-stable-test-')
                    and SHA.fullmatch(item['name'].removeprefix('ui-smoke-stable-test-'))]
    if len(app_matches) != 1 or len(evidence_matches) != 1 or len(test_matches) != 1:
        raise ValueError('producer run lacks a matching app/test APK pair and Stable API 35 provenance evidence')
    app_artifact, evidence_artifact, test_artifact = app_matches[0], evidence_matches[0], test_matches[0]
    app_name = app_artifact['name']
    app_sha = app_name.removeprefix('collie-debug-')
    if app_sha != run['head_sha']:
        raise ValueError('app artifact SHA does not match the immutable producer run head SHA')
    test_name = test_artifact['name']
    output = Path(args.output)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps({
        'repository': args.repository,
        'run_id': str(run['id']),
        'run_attempt': str(run['run_attempt']),
        'head_sha': run['head_sha'],
        'event': run['event'],
        'app_sha': app_sha,
        'app_artifact_id': str(app_artifact['id']),
        'app_artifact_name': app_name,
        'test_artifact_id': str(test_artifact['id']),
        'test_artifact_name': test_name,
        'test_sha': test_name.removeprefix('ui-smoke-stable-test-'),
        'evidence_artifact_id': str(evidence_artifact['id']),
        'evidence_artifact_name': evidence_name,
    }, sort_keys=True) + '\n')
    print(f"Resolved debug-apk run {run['id']} attempt {run['run_attempt']}: {app_name} + {test_name}")


def verify(args):
    resolved = json.loads(Path(args.resolved).read_text())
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
    args = parser.parse_args()
    try:
        args.func(args)
    except (OSError, ValueError, KeyError, urllib.error.URLError, json.JSONDecodeError) as error:
        print(f'Hosted UI smoke input failed: {error}', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
