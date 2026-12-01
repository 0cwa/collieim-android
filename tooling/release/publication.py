#!/usr/bin/env python3
"""Guard the public Collie draft -> prerelease -> full-release transitions.

TrailBlazer has a separate identity and must not use these entry points. This
checks published package history, not the maintainer's private signing ledger.
GitHub does not offer a transaction over tags, assets and release state: the
workflows serialize cooperating writers and this helper checks remote identity
again before and after each publication transition.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys

REPOSITORY = "0cwa/collieim-android"
PACKAGE = "im.collie.app"
CERTIFICATE = "f8cc0c0c052e5635c26fcd293c2b0af3e87d61ff7f2df3602a9af6e91f73c826"
APK_NAME = "collie.apk"
LAST_LEGACY_VERSION_CODE = 178205  # v8.36.3-3
LEGACY_APK_NAMES = {APK_NAME, "collie-foss.apk", "molly-continued.apk",
                    "molly-foss-continued.apk", "molly-minimal.apk"}
RECORD_NAME = "publication.json"
MANIFEST_NAME = "release.json"
# Historical Stable releases could carry a TrailBlazer Beta companion.
BETA_NAME = "collie-beta.apk"
BETA_PACKAGE = "im.collie.app.trailblazer"
BETA_CERTIFICATE = "a515c03498bce8852b835544910b09ccc11a3abbed23e826e9c62c002680fe98"
VERSION = re.compile(r"[0-9]+\.[0-9]+\.[0-9]+(?:-[0-9]+)?(?:-(?:alpha|beta|rc)[0-9]+)?\Z")
SHA256 = re.compile(r"[0-9a-f]{64}\Z")
SHA1 = re.compile(r"[0-9a-f]{40}\Z")
MAX_APK_BYTES = 2_000_000_000
MAX_DOWNLOAD_BYTES = 8_000_000_000


class Failure(ValueError):
    pass


def require(condition, message):
    if not condition:
        raise Failure(message)


def positive(value):
    return type(value) is int and value > 0


def sha256(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "Duplicate JSON property: " + key)
        result[key] = value
    return result


def read_json(path):
    return json.loads(Path(path).read_text(), object_pairs_hook=unique_object)


def write_json(path, value):
    with Path(path).open("x", encoding="utf-8") as output:
        json.dump(value, output, sort_keys=True, indent=2)
        output.write("\n")


def stable_tag(tag):
    require(isinstance(tag, str) and tag.startswith("v") and
            VERSION.fullmatch(tag[1:]) is not None and ".." not in tag,
            "Only a Collie version tag (v<version>) is accepted; TrailBlazer uses a separate publisher")
    return tag


def version_properties(text, tag):
    values = {}
    for key in ("releaseVersionName", "releaseVersionCode"):
        matches = re.findall(r"^" + key + r"=([^\r\n]+)$", text, re.M)
        require(len(matches) == 1, "Tag source must declare exactly one " + key)
        values[key] = matches[0]
    name, code = values["releaseVersionName"], values["releaseVersionCode"]
    require(stable_tag(tag) == "v" + name, "Tag and source version name differ")
    require(re.fullmatch(r"[1-9][0-9]*", code) is not None and int(code) <= 2_100_000_000,
            "Invalid source versionCode")
    return {"version_name": name, "version_code": int(code)}


def asset_identity(asset):
    require(isinstance(asset, dict), "Invalid release asset")
    name, digest = asset.get("name"), asset.get("digest")
    require(isinstance(name, str) and re.fullmatch(r"[A-Za-z0-9_.+-]+", name) is not None,
            "Unsafe release asset name")
    require(positive(asset.get("id")) and positive(asset.get("size")) and
            asset["size"] <= MAX_APK_BYTES and asset.get("state") == "uploaded",
            "Release asset is missing, unfinished or too large")
    require(isinstance(digest, str) and digest.startswith("sha256:") and
            SHA256.fullmatch(digest[7:]) is not None, "Release asset has no GitHub SHA256 digest")
    return {"id": asset["id"], "name": name, "size": asset["size"], "sha256": digest[7:]}


def release_state(value):
    require(isinstance(value, dict) and positive(value.get("id")) and
            type(value.get("draft")) is bool and type(value.get("prerelease")) is bool and
            isinstance(value.get("tag_name"), str), "Malformed GitHub release state")
    return {key: value[key] for key in ("id", "tag_name", "draft", "prerelease")}


RELEASE_SOURCE_BRANCHES = ("main",)
PRODUCTION_WORKFLOW_PATH = ".github/workflows/pr.yml"
PRODUCTION_BUILD_JOB = "Unsigned production build"
REQUIRED_CI_JOBS = ("Unit tests", PRODUCTION_BUILD_JOB, "Security readiness")
BOUND_BUILD_KEYS = {
    "schema", "repository", "source_commit", "source_tree", "source_branch",
    "workflow_path", "workflow_id", "workflow_event", "build_run_id", "run_attempt",
    "run_url", "job_id", "job_name", "artifact_id", "artifact_name", "artifact_digest",
    "artifact_url",
}


def validate_ci_report(approved, source_commit, source_branch="main"):
    require(isinstance(approved, dict), "Malformed CI report")
    require(source_branch in RELEASE_SOURCE_BRANCHES, "Release requires the main source branch")
    require(type(approved.get("schema")) is int and approved["schema"] == 1, "Unsupported CI report schema")
    require(approved.get("status") == "EXACT_COMMIT_CI_PASSED", "Approved CI report did not pass")
    require(approved.get("repository") == REPOSITORY, "Approved CI report belongs to another repository")
    require(isinstance(source_commit, str) and SHA1.fullmatch(source_commit) is not None and
            approved.get("source_commit") == source_commit,
            "Approved CI identity differs from the signed release commit")
    require(approved.get("source_branch") == source_branch, "Approved CI report differs from the source branch")
    require(approved.get("trusted_main") is None, "Approved CI report must not carry a trusted_main override")
    require(approved.get("workflow_path") == PRODUCTION_WORKFLOW_PATH,
            "Approved CI report must come from the production CI workflow")
    require(approved.get("workflow_event") in ("push", "workflow_dispatch"),
            "Approved CI report must come from a trusted main event")
    require(positive(approved.get("workflow_id")) and positive(approved.get("run_id")) and
            positive(approved.get("run_attempt")), "Approved CI report is missing immutable run identity")
    expected_run_url = f"https://github.com/{REPOSITORY}/actions/runs/{approved['run_id']}"
    require(approved.get("run_url") == expected_run_url, "Approved CI report run URL differs")
    jobs = approved.get("jobs")
    require(isinstance(jobs, list), "Approved CI report is missing job results")
    by_name = {}
    for job in jobs:
        require(isinstance(job, dict) and isinstance(job.get("name"), str) and positive(job.get("id")) and
                job.get("conclusion") == "success", "Approved CI report contains an invalid or failed job")
        require(job["name"] not in by_name, "Approved CI report contains duplicate jobs")
        by_name[job["name"]] = job
    for name in REQUIRED_CI_JOBS:
        require(name in by_name, f"Approved CI report is missing required job '{name}'")
    return approved, by_name[PRODUCTION_BUILD_JOB]


def validate_bound_build(bound_build, current, ci_report, source_branch="main"):
    approved, build_job = validate_ci_report(ci_report, current["source_commit"], source_branch)
    require(isinstance(bound_build, dict), "Malformed bound CI build proof")
    require(set(bound_build) == BOUND_BUILD_KEYS, "Unexpected bound CI build fields")
    require(type(bound_build.get("schema")) is int and bound_build["schema"] == 1,
            "Unsupported bound CI build schema")
    require(bound_build.get("repository") == REPOSITORY, "Bound CI build belongs to another repository")
    require(bound_build.get("source_commit") == current["source_commit"],
            "Bound CI build source commit differs from the signed tag")
    require(isinstance(current.get("source_tree"), str) and SHA1.fullmatch(current["source_tree"]) is not None,
            "Signed tag identity is missing its Git tree hash")
    require(bound_build.get("source_tree") == current["source_tree"],
            "Bound CI build source tree differs from the signed tag")
    require(bound_build.get("source_branch") == source_branch, "Bound CI build source branch differs")
    require(bound_build.get("workflow_path") == approved["workflow_path"] and
            bound_build.get("workflow_id") == approved["workflow_id"] and
            bound_build.get("workflow_event") == approved["workflow_event"],
            "Bound CI build workflow differs from approved CI")
    require(bound_build.get("build_run_id") == approved["run_id"] and
            bound_build.get("run_attempt") == approved["run_attempt"],
            "Bound CI build run or attempt differs from approved CI")
    require(bound_build.get("job_id") == build_job["id"] and
            bound_build.get("job_name") == PRODUCTION_BUILD_JOB,
            "Bound CI build job differs from approved CI")
    artifact_id = bound_build.get("artifact_id")
    require(positive(artifact_id), "Bound CI build artifact ID must be positive")
    expected_name = f"production-build-{approved['run_id']}"
    require(bound_build.get("artifact_name") == expected_name,
            "Bound CI build artifact name differs from the approved run")
    digest = bound_build.get("artifact_digest")
    require(isinstance(digest, str) and digest.startswith("sha256:") and SHA256.fullmatch(digest[7:]) is not None,
            "Bound CI build artifact is missing a valid SHA-256 digest")
    expected_run_url = f"https://github.com/{REPOSITORY}/actions/runs/{approved['run_id']}"
    expected_artifact_url = f"{expected_run_url}/artifacts/{artifact_id}"
    require(bound_build.get("run_url") == expected_run_url and
            bound_build.get("artifact_url") == expected_artifact_url,
            "Bound CI build URLs differ from the approved run or artifact")
    return bound_build


def read_regular_text(path, *, max_bytes, label):
    require(path.exists() and not path.is_symlink() and path.is_file(), f"Missing or unsafe {label}")
    require(0 < path.stat().st_size <= max_bytes, f"Invalid {label} size")
    return path.read_text(encoding="utf-8")


def validate_reused_build_directory(directory, expected_commit, expected_tree):
    raw_root = Path(directory)
    require(raw_root.exists() and not raw_root.is_symlink() and raw_root.is_dir(),
            "Expected a directory containing the approved CI production artifact")
    root = raw_root.absolute()
    entries = list(root.iterdir())
    require(all(not entry.is_symlink() and entry.is_file() for entry in entries),
            "CI production artifact contains symlinks or unexpected subdirectories")
    apks = [entry for entry in entries if entry.name.endswith(".apk")]
    require(len(apks) == 1, "Expected exactly one unsigned APK in the CI production artifact")
    apk_path = apks[0]
    expected_names = {apk_path.name, "source-commit.txt", "source-tree.txt", "SHA256SUMS"}
    require({entry.name for entry in entries} == expected_names,
            "CI production artifact is missing provenance files or contains unexpected files")
    commit_text = read_regular_text(root / "source-commit.txt", max_bytes=128, label="source-commit.txt").rstrip("\r\n")
    require(commit_text == expected_commit and SHA1.fullmatch(commit_text) is not None,
            "CI production artifact source-commit.txt differs from the signed tag commit")
    tree_text = read_regular_text(root / "source-tree.txt", max_bytes=128, label="source-tree.txt").rstrip("\r\n")
    require(tree_text == expected_tree and SHA1.fullmatch(tree_text) is not None,
            "CI production artifact source-tree.txt differs from the signed tag tree")
    sums_text = read_regular_text(root / "SHA256SUMS", max_bytes=4096, label="SHA256SUMS")
    lines = [line for line in sums_text.splitlines() if line.strip()]
    require(len(lines) == 1, "CI production artifact SHA256SUMS must list exactly one APK")
    match = re.fullmatch(r"([0-9a-f]{64}) [ *](.+)", lines[0])
    require(match is not None, "Malformed SHA256SUMS entry in CI production artifact")
    recorded_digest, recorded_path = match.groups()
    require("\\" not in recorded_path and ".." not in PurePosixPath(recorded_path).parts and
            PurePosixPath(recorded_path).name == apk_path.name,
            "CI production artifact SHA256SUMS filename differs from the unsigned APK")
    require(0 < apk_path.stat().st_size <= MAX_APK_BYTES, "Invalid rebuilt APK size")
    actual_digest = sha256(apk_path)
    require(actual_digest == recorded_digest,
            "CI production artifact APK digest differs from SHA256SUMS")
    return apk_path, actual_digest


def record_for(snapshot, built_on):
    require(built_on in ("local", "github"), "Unknown build origin")
    beta = [asset for asset in snapshot["assets"] if asset["name"] == BETA_NAME]
    return {**({"beta_apk": beta[0]} if beta else {}),
            "schema": 1, "edition": "collie", "repository": REPOSITORY,
            "release_id": snapshot["release"]["id"], "tag_name": snapshot["release"]["tag_name"],
            **{key: snapshot[key] for key in ("tag_object", "source_commit", "package",
                                             "version_name", "version_code", "apk_certificate_sha256")},
            "built_on": built_on,
            "apks": [asset for asset in snapshot["assets"] if asset["name"] in LEGACY_APK_NAMES]}


def validate_record(snapshot):
    record = snapshot["publication"]
    require(isinstance(record, dict), "Prerelease has no structured publication record; legacy releases are not rewritten")
    require(type(record.get("schema")) is int and record["schema"] == 1, "Unsupported publication record schema")
    require(record.get("source_branch", "main") == "main", "Publication record must use the main source branch")
    names = {asset["name"] for asset in snapshot["assets"]}
    if names - {BETA_NAME, MANIFEST_NAME} != LEGACY_APK_NAMES | {RECORD_NAME}:
        require(names - {MANIFEST_NAME} == {APK_NAME, RECORD_NAME},
                "Expected only the canonical APK or the complete historical APK set")
        require(snapshot["release"]["draft"] or MANIFEST_NAME in names,
                "Published canonical-only release is missing release.json")
    require(record == record_for(snapshot, record.get("built_on")),
            "Publication record differs from the signed tag or exact APK assets")
    return record


def release_manifest(snapshot, canonical):
    return {"schema": 1, "channel": "stable", "tag": snapshot["release"]["tag_name"],
            "source_commit": snapshot["source_commit"], "version_name": snapshot["version_name"],
            "version_code": snapshot["version_code"], "package_id": snapshot["package"],
            "apk_name": canonical["name"], "apk_sha256": canonical["sha256"],
            "native_artifacts_path": "build-inputs/native-artifacts.json"}


class GitHub:
    """The fixed repository is intentional; no arbitrary API hosts or write targets."""

    def api(self, suffix, *, body=None, missing_ok=False):
        command = ["gh", "api", "--hostname", "github.com", "--method", "GET" if body is None else "PATCH",
                   "-H", "Accept: application/vnd.github+json", f"repos/{REPOSITORY}/{suffix}"]
        if body is not None:
            command += ["--input", "-"]
        result = subprocess.run(command, input=None if body is None else json.dumps(body),
                                text=True, capture_output=True)
        if missing_ok and result.returncode and "HTTP 404" in result.stderr:
            return None
        require(result.returncode == 0, "GitHub request failed: " + result.stderr.strip())
        return json.loads(result.stdout, object_pairs_hook=unique_object)

    def collection(self, suffix):
        records, seen = [], set()
        for page in range(1, 1001):
            batch = self.api(f"{suffix}?per_page=100&page={page}")
            require(isinstance(batch, list), "Malformed GitHub collection")
            for item in batch:
                require(isinstance(item, dict) and positive(item.get("id")) and item["id"] not in seen,
                        "Changing or duplicate GitHub collection; retry")
                seen.add(item["id"])
                records.append(item)
            if len(batch) < 100:
                return records
        raise Failure("GitHub collection is too large to verify completely")

    def release(self, tag):
        # The tags endpoint never returns drafts, and publication starts from a draft, so find the tag in
        # the authenticated release list (which includes drafts) and require exactly one release for it.
        tag = stable_tag(tag)
        matches = [release for release in self.releases() if release.get("tag_name") == tag]
        require(len(matches) == 1, f"Expected exactly one GitHub release for {tag}, found {len(matches)}")
        return matches[0]

    def assets(self, release_id):
        return self.collection(f"releases/{release_id}/assets")

    def releases(self):
        return self.collection("releases")

    def latest_id(self):
        release = self.api("releases/latest", missing_ok=True)
        if release is None:
            return None
        state = release_state(release)
        require(not state["draft"] and not state["prerelease"], "Latest is not a full release")
        return state["id"]

    def download(self, asset, output):
        require(positive(asset.get("size")) and asset["size"] <= MAX_APK_BYTES, "Invalid download size")
        command = ["gh", "api", "--hostname", "github.com", "--method", "GET",
                   "-H", "Accept: application/octet-stream",
                   f"repos/{REPOSITORY}/releases/assets/{asset['id']}"]
        with Path(output).open("xb") as stream:
            try:
                with subprocess.Popen(command, stdout=subprocess.PIPE) as request:
                    try:
                        remaining = asset["size"]
                        while chunk := request.stdout.read(min(1_048_576, remaining + 1)):
                            require(len(chunk) <= remaining, "Asset download exceeds declared size")
                            stream.write(chunk)
                            remaining -= len(chunk)
                        require(request.wait() == 0 and remaining == 0, "Asset download failed or was truncated")
                    except BaseException:
                        request.kill()
                        request.wait()
                        raise
            except BaseException:
                Path(output).unlink(missing_ok=True)
                raise

    def upload(self, tag, paths):
        # Never replace an existing asset, including on a resumed draft.
        subprocess.run(["gh", "release", "upload", stable_tag(tag), "--repo", "github.com/" + REPOSITORY,
                        *map(str, paths)], check=True)

    def transition(self, release_id, *, prerelease, body):
        return self.api(f"releases/{release_id}", body={"draft": False, "prerelease": prerelease,
                                                      "make_latest": "false" if prerelease else "true", "body": body})


class Publication:
    def __init__(self, root, scratch, build_tools, github=None):
        self.root, self.scratch, self.build_tools = Path(root).resolve(), Path(scratch).resolve(), Path(build_tools).resolve()
        self.github = github or GitHub()
        self.scratch.mkdir(parents=True, exist_ok=True)
        self.apk_cache = {}
        self.downloaded_bytes = 0

    def run(self, command, *, cwd=None):
        return subprocess.check_output(list(map(str, command)), cwd=cwd or self.root, text=True).strip()

    def signed_tag_identity(self, tag):
        stable_tag(tag)
        self.run(["git", "fetch", "--no-tags", "--depth=1", "origin", "refs/tags/" + tag])
        tag_object = self.run(["git", "rev-parse", "FETCH_HEAD"])
        require(SHA1.fullmatch(tag_object) is not None and self.run(["git", "cat-file", "-t", tag_object]) == "tag",
                "Release must use an annotated signed tag")
        tag_text = self.run(["git", "cat-file", "tag", tag_object])
        header = tag_text.partition("\n\n")[0]
        fields = {}
        for name in ("object", "type", "tag"):
            values = re.findall(r"^" + name + r" (.+)$", header, re.M)
            require(len(values) == 1, "Signed tag must have exactly one " + name + " header")
            fields[name] = values[0]
        require(fields["tag"] == tag, "Signed tag header does not match the requested tag ref")
        require(fields["type"] == "commit" and SHA1.fullmatch(fields["object"]) is not None,
                "Signed release tag must point directly to a commit")
        require(tag_text.count("-----BEGIN SSH SIGNATURE-----") == 1 and
                tag_text.endswith("-----END SSH SIGNATURE-----"), "Release tag must use the approved SSH signing policy")
        self.run(["git", "-c", "gpg.ssh.allowedSignersFile=" + str(self.root / ".github/release-signers"),
                  "verify-tag", tag_object])
        source = self.run(["git", "rev-parse", tag_object + "^{commit}"])
        require(SHA1.fullmatch(source) is not None and fields["object"] == source,
                "Signed tag target differs from the resolved source commit")
        source_tree = self.run(["git", "rev-parse", source + "^{tree}"])
        require(SHA1.fullmatch(source_tree) is not None,
                "Signed tag commit did not resolve to a valid Git tree")
        return {"tag_object": tag_object, "source_commit": source, "source_tree": source_tree}

    def tag_identity(self, tag):
        identity = self.signed_tag_identity(tag)
        source = identity["source_commit"]
        version = version_properties(self.run(["git", "show", source + ":gradle.properties"]), tag)
        self.run(["git", "cat-file", "-e", source + ":fastlane/metadata/android/en-US/changelogs/" +
                  str(version["version_code"]) + ".txt"])
        return {**identity, **version}

    def downloaded(self, asset):
        path = self.scratch / (asset["sha256"] + (".apk" if asset["name"].lower().endswith(".apk") else ".json"))
        if not path.exists():
            require(self.downloaded_bytes + asset["size"] <= MAX_DOWNLOAD_BYTES,
                    "Public history exceeds the download budget; review the history before increasing it")
            self.downloaded_bytes += asset["size"]
            self.github.download(asset, path)
        require(path.is_file() and not path.is_symlink() and path.stat().st_size == asset["size"] and
                sha256(path) == asset["sha256"], "Downloaded asset differs from GitHub identity: " + asset["name"])
        return path

    def apk_metadata(self, path, *, signed=True):
        output = self.run([self.build_tools / "aapt2", "dump", "badging", path])
        match = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']*)'", output, re.M)
        require(match is not None, "Cannot read APK package and version")
        package, code, name = match.groups()
        require(1 <= int(code) <= 2_100_000_000, "Invalid APK versionCode")
        if package == PACKAGE:
            require(re.search(r"^application-debuggable(?:\s|$)", output, re.M) is None,
                    "Collie publication requires a non-debuggable APK")
        if signed:
            certificates = self.run([self.build_tools / "apksigner", "verify", "--print-certs", path])
            digests = set(re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", certificates))
            require(digests, "APK has no verified signing certificate")
            if package == PACKAGE:
                require(digests == {CERTIFICATE}, "Collie APK signing certificate differs")
        return {"package": package, "version_code": int(code), "version_name": name}

    def inspected_apk(self, asset):
        path = self.downloaded(asset)
        if asset["sha256"] not in self.apk_cache:
            self.apk_cache[asset["sha256"]] = self.apk_metadata(path)
        return self.apk_cache[asset["sha256"]]

    def check_beta_apk(self, asset):
        """The Beta APK released alongside Stable: its own package, Beta signer, not debuggable."""
        path = self.downloaded(asset)
        require(self.inspected_apk(asset)["package"] == BETA_PACKAGE,
                "collie-beta.apk must be the TrailBlazer Beta package")
        output = self.run([self.build_tools / "aapt2", "dump", "badging", path])
        require(re.search(r"^application-debuggable(?:\s|$)", output, re.M) is None,
                "collie-beta.apk must not be debuggable")
        certificates = self.run([self.build_tools / "apksigner", "verify", "--print-certs", path])
        require(set(re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", certificates)) == {BETA_CERTIFICATE},
                "collie-beta.apk signing certificate differs from the TrailBlazer Beta key")

    def asset_list(self, release_id):
        assets = sorted((asset_identity(value) for value in self.github.assets(release_id)), key=lambda x: x["name"])
        require(len({asset["name"] for asset in assets}) == len(assets), "Duplicate release asset names")
        return assets

    def inspect(self, tag, purpose):
        require(purpose in ("publish", "promote", "verify-promote", "full"), "Unknown publication operation")
        stable_tag(tag)
        state = release_state(self.github.release(tag))
        require(state["tag_name"] == tag, "GitHub returned a different tag")
        if purpose == "publish":
            require(state["draft"] or state["prerelease"], "A full release cannot be republished or demoted")
        elif purpose == "verify-promote":
            require(not state["draft"], "Expected a published prerelease or full release")
        else:
            require(not state["draft"] and state["prerelease"] is (purpose == "promote"),
                    "Expected a published " + ("prerelease" if purpose == "promote" else "full release"))
        identity = self.tag_identity(tag)
        assets = self.asset_list(state["id"])
        names = {asset["name"] for asset in assets}
        allowed = {APK_NAME, RECORD_NAME, MANIFEST_NAME}
        if not state["draft"] and identity["version_code"] <= LAST_LEGACY_VERSION_CODE:
            allowed |= LEGACY_APK_NAMES | {BETA_NAME}
        require(APK_NAME in names and names <= allowed,
                "Unexpected release asset set; new releases use collie.apk, publication.json and release.json")
        canonical = next(asset for asset in assets if asset["name"] == APK_NAME)
        actual = self.inspected_apk(canonical)
        require(actual == {"package": PACKAGE, "version_name": identity["version_name"],
                           "version_code": identity["version_code"]}, "APK identity differs from signed tag source")
        snapshot = {"schema": 1, "repository": REPOSITORY, "release": state, **identity, "package": PACKAGE,
                    "apk_certificate_sha256": CERTIFICATE, "assets": assets, "publication": None}
        for asset in assets:
            if asset["name"] in LEGACY_APK_NAMES:
                require(asset["sha256"] == canonical["sha256"], "Profile copy differs from collie.apk")
                self.downloaded(asset)
            elif asset["name"] == BETA_NAME:
                self.check_beta_apk(asset)
            elif asset["name"] == RECORD_NAME:
                require(asset["size"] <= 64_000, "Publication record is too large")
                snapshot["publication"] = read_json(self.downloaded(asset))
            elif asset["name"] == MANIFEST_NAME:
                require(asset["size"] <= 64_000, "Release manifest is too large")
                manifest = read_json(self.downloaded(asset))
                require(json.dumps(manifest, sort_keys=True) ==
                        json.dumps(release_manifest(snapshot, canonical), sort_keys=True),
                        "Release manifest differs from the signed tag or canonical APK")
        record = snapshot["publication"]
        if not state["draft"] or record is not None:
            validate_record(snapshot)
        if purpose in ("promote", "verify-promote"):
            require(record["built_on"] == "local", "A GitHub-built APK needs an independent local rebuild")
        return snapshot

    def published_floor(self, candidate, *, promotion):
        """Inspect actual APKs, including legacy profiles; other packages have independent codes."""
        floor = 0
        seen_candidate = False
        for release in self.github.releases():
            state = release_state(release)
            if state["draft"]:
                continue
            if state["id"] == candidate["release"]["id"]:
                require(state["tag_name"] == candidate["release"]["tag_name"], "Candidate release changed in history")
                seen_candidate = True
                continue
            for raw_asset in self.github.assets(state["id"]):
                require(isinstance(raw_asset, dict) and isinstance(raw_asset.get("name"), str),
                        "Malformed historical release asset")
                if not raw_asset["name"].lower().endswith(".apk"):
                    continue
                asset = asset_identity(raw_asset)
                metadata = self.inspected_apk(asset)
                if metadata["package"] != PACKAGE:
                    continue
                code = metadata["version_code"]
                require(code != candidate["version_code"], "VersionCode is already published by another Collie release")
                if not promotion or not state["prerelease"]:
                    floor = max(floor, code)
        require(not promotion or seen_candidate, "Prerelease disappeared from published history")
        require(candidate["version_code"] > floor,
                "VersionCode must exceed " + ("every full Collie release before becoming Latest" if promotion else
                                             "every published Collie release"))
        return floor

    @staticmethod
    def unchanged(expected, actual):
        require(expected == actual, "Release, tag, publication record or APK assets changed; start a fresh verification")

    def publish(self, expected, built_on, notes, source_branch="main"):
        require(source_branch == "main", "Release publication requires the main source branch")
        current = self.inspect(expected["release"]["tag_name"], "publish")
        self.unchanged(expected, current)
        tag = current["release"]["tag_name"]
        if not current["release"]["draft"]:
            require(validate_record(current)["built_on"] == built_on, "Published build origin differs")
            return {"status": "ALREADY_PRERELEASE", "identity": current}
        self.published_floor(current, promotion=False)
        latest_before = self.github.latest_id()
        if current["publication"] is not None:
            require(validate_record(current)["built_on"] == built_on, "Draft build origin differs")
        canonical = next(asset for asset in current["assets"] if asset["name"] == APK_NAME)
        record = record_for(current, built_on)
        upload = []
        if current["publication"] is None:
            path = self.scratch / RECORD_NAME
            write_json(path, record)
            upload.append(path)
        if not any(asset["name"] == MANIFEST_NAME for asset in current["assets"]):
            path = self.scratch / MANIFEST_NAME
            write_json(path, release_manifest(current, canonical))
            upload.append(path)
        if upload:
            self.github.upload(tag, upload)
        self.published_floor(current, promotion=False)
        require(self.github.latest_id() == latest_before, "Latest changed during publication; retry")
        before = self.inspect(tag, "publish")
        require(before["release"]["draft"] and before["publication"] == record,
                "Draft changed while recording publication identity")
        require(any(asset["name"] == MANIFEST_NAME for asset in before["assets"]),
                "Draft is missing release.json before publication")
        require(all(asset in before["assets"] for asset in current["assets"]), "Release assets changed before publication")
        body = notes.rstrip() + f"\n\n---\nBuilt on: {built_on}. Reproducibility: not yet verified.\n"
        self.github.transition(before["release"]["id"], prerelease=True, body=body)
        after = self.inspect(tag, "publish")
        self.unchanged({**before, "release": {**before["release"], "draft": False, "prerelease": True}}, after)
        require(self.github.latest_id() == latest_before, "Prerelease unexpectedly changed Latest")
        return {"status": "PRERELEASE_PUBLISHED", "identity": after}

    def verify_byte_match(self, unsigned_apk, published_apk, expected_published_sha256):
        env = {key: value for key, value in os.environ.items() if key not in ("GH_TOKEN", "GITHUB_TOKEN")}
        output = subprocess.check_output(
            ["bash", str(self.root / "tooling/release/verify-apk-match.sh"), str(unsigned_apk), str(published_apk)],
            cwd=self.scratch, text=True, env=env,
        ).strip()
        lines = [line.strip() for line in output.splitlines() if line.strip()]
        require(len(lines) == 3 and lines[0] == "Byte-for-byte match",
                "Byte-for-byte APK verifier did not report an exact match")
        published_match = re.fullmatch(r"Published APK\s+([0-9a-f]{64})", lines[1])
        reconstructed_match = re.fullmatch(r"Reconstructed APK\s+([0-9a-f]{64})", lines[2])
        require(published_match is not None and reconstructed_match is not None and
                published_match.group(1) == expected_published_sha256 and
                reconstructed_match.group(1) == expected_published_sha256,
                "Byte-for-byte APK verifier digest differs from the published release asset")
        return output

    def _verify_promotion_candidate(
        self, expected, rebuilt, run_url, *, purpose, source_branch=None, bound_build=None, ci_report=None
    ):
        require(purpose in ("promote", "verify-promote"), "Unknown promotion verification purpose")
        require(source_branch in (None, "main"), "Release promotion requires the main source branch")
        require(re.fullmatch(r"https://github\.com/0cwa/collieim-android/actions/runs/[1-9][0-9]*", run_url) is not None,
                "Invalid rebuild workflow URL")
        if bound_build is not None:
            require(ci_report is not None,
                    "Reusing a CI production artifact requires an approved exact-commit CI report")
        current = self.inspect(expected["release"]["tag_name"], purpose)
        self.unchanged(expected, current)
        branch = source_branch or "main"
        if ci_report is not None:
            validate_ci_report(ci_report, current["source_commit"], branch)
        if bound_build is not None:
            bound_build = validate_bound_build(bound_build, current, ci_report, branch)
            rebuilt_path, unsigned_digest = validate_reused_build_directory(
                rebuilt, current["source_commit"], current["source_tree"]
            )
        else:
            rebuilt_path = Path(rebuilt).absolute()
            if rebuilt_path.is_dir():
                require(not rebuilt_path.is_symlink(), "Expected one regular rebuilt APK")
                apks = [entry for entry in rebuilt_path.iterdir() if entry.name.endswith(".apk")]
                require(len(apks) == 1, "Expected exactly one rebuilt APK")
                rebuilt_path = apks[0]
            require(rebuilt_path.is_file() and not rebuilt_path.is_symlink(), "Expected one regular rebuilt APK")
            require(0 < rebuilt_path.stat().st_size <= MAX_APK_BYTES, "Invalid rebuilt APK size")
            unsigned_digest = sha256(rebuilt_path)

        require(self.apk_metadata(rebuilt_path, signed=False) == {key: current[key] for key in
                ("package", "version_name", "version_code")}, "Rebuilt APK identity differs")
        canonical = next(asset for asset in current["assets"] if asset["name"] == APK_NAME)
        published_apk = self.downloaded(canonical)
        self.run([sys.executable, self.root / "tooling/reproducible-builds/apkdiff/apkdiff.py",
                  rebuilt_path, published_apk], cwd=self.scratch)
        byte_match = None
        if bound_build is not None:
            byte_match = self.verify_byte_match(rebuilt_path, published_apk, canonical["sha256"])
        require(sha256(rebuilt_path) == unsigned_digest, "Rebuilt APK changed during comparison")
        require(sha256(published_apk) == canonical["sha256"], "Published APK changed during comparison")
        floor = self.published_floor(current, promotion=True)
        before = self.inspect(current["release"]["tag_name"], purpose)
        self.unchanged(expected, before)
        return {
            "before": before,
            "unsigned_digest": unsigned_digest,
            "bound_build": bound_build,
            "byte_match": byte_match,
            "floor": floor,
        }

    def verify_promotion(self, expected, rebuilt, run_url, source_branch=None, *, bound_build=None, ci_report=None):
        verified = self._verify_promotion_candidate(
            expected, rebuilt, run_url, purpose="verify-promote",
            source_branch=source_branch, bound_build=bound_build, ci_report=ci_report,
        )
        result = {
            "status": "PROMOTION_VERIFIED_READ_ONLY",
            "identity": verified["before"],
            "verification_mode": "reuse_ci_artifact" if bound_build is not None else "rebuild",
            "verification_run": run_url,
            "rebuild_run": bound_build["run_url"] if bound_build is not None else run_url,
            "rebuilt_apk_sha256": verified["unsigned_digest"],
            "published_floor": verified["floor"],
            "comparison": (
                "verify-apk-match.sh byte-for-byte signed reconstruction and apkdiff ZIP payload comparison"
                if bound_build is not None
                else "apkdiff ZIP payload comparison; signature-related entries excluded"
            ),
        }
        if bound_build is not None:
            result["bound_build"] = verified["bound_build"]
            result["byte_match"] = verified["byte_match"]
        return result

    def promote(self, expected, rebuilt, run_url, source_branch=None, *, bound_build=None, ci_report=None):
        verified = self._verify_promotion_candidate(
            expected, rebuilt, run_url, purpose="promote",
            source_branch=source_branch, bound_build=bound_build, ci_report=ci_report,
        )
        before = verified["before"]
        release = self.github.release(before["release"]["tag_name"])
        require(release_state(release) == before["release"] and isinstance(release.get("body"), str),
                "Release changed before promotion")
        if bound_build is not None:
            body = (
                release["body"].rstrip()
                + f"\n\nReproduced on GitHub: {run_url}\n"
                + f"Verified against CI production build: {bound_build['run_url']}"
                + f" (artifact {bound_build['artifact_id']})\n"
            )
        else:
            body = release["body"].rstrip() + f"\n\nReproduced on GitHub: {run_url}\n"
        self.github.transition(before["release"]["id"], prerelease=False, body=body)
        after = self.inspect(before["release"]["tag_name"], "full")
        self.unchanged({**before, "release": {**before["release"], "prerelease": False}}, after)
        require(self.github.latest_id() == before["release"]["id"], "Promoted release did not become Latest")
        if bound_build is not None:
            return {
                "status": "FULL_RELEASE_PUBLISHED",
                "identity": after,
                "verification_mode": "reuse_ci_artifact",
                "promotion_run": run_url,
                "rebuild_run": bound_build["run_url"],
                "bound_build": verified["bound_build"],
                "rebuilt_apk_sha256": verified["unsigned_digest"],
                "byte_match": verified["byte_match"],
                "comparison": "verify-apk-match.sh byte-for-byte signed reconstruction and apkdiff ZIP payload comparison",
            }
        return {"status": "FULL_RELEASE_PUBLISHED", "identity": after, "rebuild_run": run_url,
                "rebuilt_apk_sha256": verified["unsigned_digest"],
                "comparison": "apkdiff ZIP payload comparison; signature-related entries excluded"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("inspect", "publish", "promote", "verify-promote"))
    parser.add_argument("--tag")
    parser.add_argument("--purpose", choices=("publish", "promote", "verify-promote"))
    parser.add_argument("--identity", type=Path)
    parser.add_argument("--built-on", choices=("local", "github"))
    parser.add_argument("--source-branch", choices=RELEASE_SOURCE_BRANCHES)
    parser.add_argument("--ci-report", type=Path)
    parser.add_argument("--bound-build", type=Path)
    parser.add_argument("--notes", type=Path)
    parser.add_argument("--rebuilt-directory", type=Path)
    parser.add_argument("--run-url")
    parser.add_argument("--scratch", required=True, type=Path)
    parser.add_argument("--build-tools", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--github-output", type=Path)
    args = parser.parse_args()
    try:
        require(not args.output.exists() and not args.output.is_symlink(), "Use a fresh evidence output path")
        helper = Publication(Path(__file__).resolve().parents[2], args.scratch, args.build_tools)
        if args.action == "inspect":
            require(args.tag is not None and args.purpose is not None, "Inspect requires tag and purpose")
            result = helper.inspect(args.tag, args.purpose)
            if args.github_output:
                with args.github_output.open("a") as output:
                    for key in ("source_commit", "source_tree", "version_name", "version_code"):
                        if key in result:
                            output.write(f"{key}={result[key]}\n")
        elif args.action == "publish":
            require(args.identity is not None and args.notes is not None and args.built_on is not None,
                    "Publish requires identity, build origin and release notes")
            expected = read_json(args.identity)
            branch = args.source_branch or "main"
            if args.ci_report:
                approved = read_json(args.ci_report)
                validate_ci_report(approved, expected["source_commit"], branch)
            result = helper.publish(expected, args.built_on, args.notes.read_text(), branch)
        else:
            require(args.identity is not None and args.rebuilt_directory is not None and args.run_url is not None,
                    "Promote requires identity, rebuilt APK directory and run URL")
            expected = read_json(args.identity)
            ci_report = read_json(args.ci_report) if args.ci_report else None
            bound_build = read_json(args.bound_build) if args.bound_build else None
            if bound_build is not None:
                require(ci_report is not None,
                        "Reusing a CI production artifact requires --ci-report")
                rebuilt_target = args.rebuilt_directory
            else:
                require(args.rebuilt_directory.is_dir() and not args.rebuilt_directory.is_symlink(),
                        "Expected a directory containing the rebuilt APK")
                apks = list(args.rebuilt_directory.glob("*.apk"))
                require(len(apks) == 1, "Expected exactly one rebuilt APK")
                rebuilt_target = apks[0]
            if args.action == "verify-promote":
                result = helper.verify_promotion(
                    expected, rebuilt_target, args.run_url, args.source_branch,
                    bound_build=bound_build, ci_report=ci_report,
                )
            else:
                result = helper.promote(
                    expected, rebuilt_target, args.run_url, args.source_branch,
                    bound_build=bound_build, ci_report=ci_report,
                )
        write_json(args.output, result)
        print(result.get("status", "RELEASE_IDENTITY_VERIFIED"))
    except (Failure, OSError, KeyError, TypeError, json.JSONDecodeError, subprocess.CalledProcessError) as exc:
        print("Release publication guard failed: " + str(exc), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
