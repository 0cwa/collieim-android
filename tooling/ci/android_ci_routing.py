#!/usr/bin/env python3
"""Conservative PR routing for Android APK and UI smoke builds."""
import subprocess
import sys


def requires_android_build(paths):
    if not paths:
        return True
    for path in paths:
        parts = path.split('/')
        if path in ('README.md', 'AGENTS.md') or path.startswith(('docs/', '.github/codeql/')):
            continue
        if len(parts) >= 4 and 'src' in parts and parts[parts.index('src') + 1] == 'test' and path.endswith(('.kt', '.java')):
            continue
        # Only standalone CI unit tests are known not to affect build inputs.
        if path.startswith('tooling/ci/test_') and path.endswith('.py') and '/' not in path[len('tooling/ci/'):]:
            continue
        return True
    return False


def main():
    try:
        result = subprocess.run(['git', 'diff', '--no-renames', '--name-only', '-z', 'HEAD^1', 'HEAD', '--'], check=True, stdout=subprocess.PIPE)
        paths = [p.decode('utf-8') for p in result.stdout.split(b'\0') if p]
        required = requires_android_build(paths)
    except (subprocess.SubprocessError, OSError, UnicodeError):
        required = True
    print('required=' + str(required).lower())


if __name__ == '__main__':
    main()
