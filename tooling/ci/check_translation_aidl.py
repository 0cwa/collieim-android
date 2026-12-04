#!/usr/bin/env python3
"""Verify the mirror against the manifest pinned from the provider repository."""
import argparse
import hashlib
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[2]
PINS = {
    'v1': '35f866cd7dd08f7d82f4a1d2c972d76125c8af6a681b0fb406072489f3ec8fc1',
    'v2': '971dcbaa0c64619bdd84c5e6e9fe5bf8078392ad8a0be1c5e13ab1e4b032443f',
}


def reject_symlink_components(root, path):
    current = root
    for part in path.relative_to(root).parts:
        current = current / part
        if current.is_symlink():
            raise ValueError(f'symlink in contract path: {current}')


def check_mirror(source_root, version, pin):
    manifest = source_root / f'docs/translation/translation-provider-ipc-{version}.sha256'
    package = f'org/collie/translation/ipc/{version}'
    source = f'app/src/hardened/aidl/{package}/'
    mirror = source_root / f'app/src/main/aidl/{package}'
    reject_symlink_components(source_root, manifest)
    reject_symlink_components(source_root, mirror)
    if not manifest.is_file():
        raise ValueError('manifest must be a regular file')
    data = manifest.read_bytes()
    if hashlib.sha256(data).hexdigest() != pin:
        raise ValueError('canonical manifest digest differs from the pinned revision')
    entries = {}
    for line in data.decode('ascii').splitlines():
        match = re.fullmatch(r'([0-9a-f]{64})  ' + re.escape(source) + r'([A-Za-z][A-Za-z0-9]*\.aidl)', line)
        if not match or match[2] in entries:
            raise ValueError('invalid or duplicate manifest entry')
        entries[match[2]] = match[1]
    if not entries or not mirror.is_dir():
        raise ValueError('empty contract or missing mirror')
    actual = {p.name for p in mirror.iterdir()}
    if actual != entries.keys():
        raise ValueError(f'mirror file set differs: {actual ^ entries.keys()}')
    for name, expected in entries.items():
        path = mirror / name
        if path.is_symlink() or not path.is_file() or hashlib.sha256(path.read_bytes()).hexdigest() != expected:
            raise ValueError(f'mirror mismatch: {name}')
    print(f'PASS: {len(entries)} AIDL files match the pinned {version} provider manifest')


def main(source_root=ROOT):
    for version, pin in PINS.items():
        check_mirror(source_root, version, pin)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source-root', type=Path, default=ROOT)
    try:
        main(parser.parse_args().source_root)
    except (OSError, UnicodeError, ValueError) as error:
        print(f'FAIL: {error}', file=sys.stderr)
        sys.exit(1)
