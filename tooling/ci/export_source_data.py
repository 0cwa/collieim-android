#!/usr/bin/env python3
"""Copy the files used by the source checks directly from Git objects."""

import argparse
import os
import re
import subprocess
import tempfile
from pathlib import Path


SOURCE_PATHS = (
    "app/build.gradle.kts",
    "app/src/main/aidl/org/collie/translation/ipc/v1/",
    "app/src/main/aidl/org/collie/translation/ipc/v2/",
    "docs/translation/translation-provider-ipc-v1.sha256",
    "docs/translation/translation-provider-ipc-v2.sha256",
    "fastlane/metadata/android/",
    "gradle.properties",
)


def export_source_data(remote: str, commit: str, destination: Path) -> None:
    if not re.fullmatch(r"[0-9a-f]{40}", commit):
        raise SystemExit("Supply the full SHA of the reviewed source commit.")

    with tempfile.TemporaryDirectory(prefix="source-objects-") as repository:

        def git(*args: str, **kwargs) -> subprocess.CompletedProcess:
            return subprocess.run(["git", "-C", repository, *args], check=True, **kwargs)

        git("init", "--bare", "--quiet")
        git("remote", "add", "origin", remote)
        git("config", "remote.origin.promisor", "true")
        git("config", "remote.origin.partialclonefilter", "blob:none")
        git("fetch", "--quiet", "--depth=1", "--no-tags", "--filter=blob:none", "origin", commit)
        fetched = git("rev-parse", "--verify", "FETCH_HEAD^{commit}", stdout=subprocess.PIPE)
        if fetched.stdout.strip().decode("ascii") != commit:
            raise SystemExit("The fetched commit does not match the requested SHA.")

        if git("ls-tree", "-d", commit, "--", "tools/patches", stdout=subprocess.PIPE).stdout:
            raise SystemExit("Unexpected legacy tools/patches directory.")

        tree = git("ls-tree", "-rz", commit, "--", *SOURCE_PATHS, stdout=subprocess.PIPE)
        files = {}
        for entry in tree.stdout.split(b"\0")[:-1]:
            info, raw_name = entry.split(b"\t", 1)
            mode, kind, object_id = info.decode("ascii").split()
            name = os.fsdecode(raw_name)
            if (
                kind != "blob"
                or mode not in {"100644", "100755"}
                or "\n" in name
                or "\r" in name
                or name in files
                or any(part in {"", ".", "..", ".git"} for part in name.split("/"))
            ):
                raise SystemExit(f"Invalid source data path or file type: {name!r}")
            files[name] = object_id

        if "app/build.gradle.kts" not in files:
            raise SystemExit("Missing app/build.gradle.kts.")

        # Fetch the selected blobs together so a partial clone needs only one more request.
        object_ids = "\n".join(sorted(set(files.values()))) + "\n"
        git(
            "fetch", "--quiet", "--no-tags", "--no-write-fetch-head", "--stdin", "origin",
            input=object_ids.encode("ascii"),
        )
        destination.mkdir()
        for name, object_id in files.items():
            path = destination / name
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open("xb") as output:
                git("cat-file", "blob", object_id, stdout=output)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("remote")
    parser.add_argument("commit")
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()
    export_source_data(args.remote, args.commit, args.destination)


if __name__ == "__main__":
    main()
