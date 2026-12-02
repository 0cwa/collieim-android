"""Read the fixed, bounded outer archive emitted by modules-producer.yml."""

import hashlib
import re
import tarfile
from pathlib import PurePosixPath


MAX_MEMBER = 64 * 1024 * 1024
MAX_ARCHIVE = 256 * 1024 * 1024
PAYLOADS = {
    "tests.tar",
    "source-commit.txt",
    "source-tree.txt",
    "modules-run-evidence.json",
    "host-tests-receipt.json",
    "SHA256SUMS",
}
SHA_LINE = re.compile(r"([0-9a-f]{64})  ([a-z0-9.-]+)\n\Z")
MAX_NESTED_MEMBERS = 100_000
REPORT_GROUPS = {"app", "core", "feature", "lib", "tooling"}


class InvalidBundle(ValueError):
    pass


def read_bundle(path):
    """Return verified payload bytes; never extract archive-controlled paths."""
    try:
        if path.stat().st_size > MAX_ARCHIVE:
            raise InvalidBundle("bundle archive exceeds size limit")
        with tarfile.open(path, "r:") as archive:
            members = archive.getmembers()
            if len(members) != len(PAYLOADS) + 1:
                raise InvalidBundle("unexpected bundle member count")
            prefix = "modules-bundle/"
            result = {}
            for member in members:
                name = member.name
                if name == "modules-bundle":
                    if not member.isdir() or member.size != 0:
                        raise InvalidBundle("invalid bundle directory")
                    continue
                if not name.startswith(prefix):
                    raise InvalidBundle("unexpected bundle path")
                leaf = name[len(prefix):]
                if leaf not in PAYLOADS or leaf in result:
                    raise InvalidBundle("unexpected or duplicate bundle payload")
                if not member.isfile() or member.size > MAX_MEMBER:
                    raise InvalidBundle("bundle payload is not a bounded regular file")
                stream = archive.extractfile(member)
                data = stream.read(MAX_MEMBER + 1) if stream else b""
                if len(data) != member.size or len(data) > MAX_MEMBER:
                    raise InvalidBundle("bundle payload size mismatch")
                result[leaf] = data
            if set(result) != PAYLOADS:
                raise InvalidBundle("bundle payload set is incomplete")
        sums = result.pop("SHA256SUMS").decode("ascii")
        entries = {}
        for line in sums.splitlines(keepends=True):
            match = SHA_LINE.fullmatch(line)
            if not match or match[2] in entries:
                raise InvalidBundle("malformed bundle checksum manifest")
            entries[match[2]] = match[1]
        if set(entries) != set(result):
            raise InvalidBundle("checksum manifest payload set mismatch")
        for name, data in result.items():
            if hashlib.sha256(data).hexdigest() != entries[name]:
                raise InvalidBundle("bundle payload checksum mismatch")
        return result
    except (OSError, tarfile.TarError, UnicodeError) as error:
        raise InvalidBundle("cannot read modules bundle") from error


def _allowed_report_path(name):
    """Match only report paths the combined gate consumes or retains."""
    path = PurePosixPath(name)
    parts = path.parts
    if (path.is_absolute() or not parts or path.as_posix() != name or
            any(part in ("", ".", "..") for part in parts)):
        return False
    if parts[0] in REPORT_GROUPS:
        return ("build" in parts and
                (("test-results" in parts and parts[-1].startswith("TEST-") and parts[-1].endswith(".xml")) or
                 ("reports" in parts and "tests" in parts)))
    return name == "build/host-tests/receipt.json"


def read_test_reports(data):
    """Parse bounded tests.tar bytes and return only regular allowed report files."""
    import io
    try:
        with tarfile.open(fileobj=io.BytesIO(data), mode="r:") as archive:
            members = archive.getmembers()
            if len(members) > MAX_NESTED_MEMBERS:
                raise InvalidBundle("nested test archive has too many members")
            reports = {}
            allowed_paths = {member.name for member in members if _allowed_report_path(member.name)}
            allowed_ancestors = {
                "/".join(PurePosixPath(name).parts[:index])
                for name in allowed_paths
                for index in range(1, len(PurePosixPath(name).parts))
            }
            for member in members:
                name = member.name
                if not _allowed_report_path(name):
                    # Permit parent directories needed to contain an allowed report.
                    if not member.isdir() or name.rstrip("/") not in allowed_ancestors:
                        raise InvalidBundle("unexpected nested test archive path")
                    continue
                if not member.isfile() or member.size > MAX_MEMBER or name in reports:
                    raise InvalidBundle("nested report is not a unique bounded regular file")
                stream = archive.extractfile(member)
                value = stream.read(MAX_MEMBER + 1) if stream else b""
                if len(value) != member.size or len(value) > MAX_MEMBER:
                    raise InvalidBundle("nested report size mismatch")
                reports[name] = value
            if "build/host-tests/receipt.json" not in reports:
                raise InvalidBundle("nested test archive is missing host-tests receipt")
            return reports
    except (OSError, tarfile.TarError) as error:
        raise InvalidBundle("cannot read nested test archive") from error


def materialize_test_reports(reports, root):
    """Write previously validated paths under root without following symlinks."""
    from pathlib import Path
    root = Path(root)
    if root.is_symlink():
        raise InvalidBundle("report root is a symlink")
    root.mkdir(parents=True, exist_ok=True)
    for name, data in reports.items():
        if not _allowed_report_path(name):
            raise InvalidBundle("unexpected report materialization path")
        destination = root.joinpath(*PurePosixPath(name).parts)
        parent = root
        for component in PurePosixPath(name).parts[:-1]:
            parent = parent / component
            if parent.is_symlink():
                raise InvalidBundle("report destination parent is a symlink")
        destination.parent.mkdir(parents=True, exist_ok=True)
        if destination.exists() or destination.is_symlink():
            raise InvalidBundle("report destination already exists")
        destination.write_bytes(data)
