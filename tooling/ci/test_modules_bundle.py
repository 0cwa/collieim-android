import hashlib
import io
import tarfile
import tempfile
import unittest
from contextlib import contextmanager
from pathlib import Path

from modules_bundle import InvalidBundle, materialize_test_reports, read_bundle, read_test_reports


class ModulesBundleTests(unittest.TestCase):
    @contextmanager
    def bundle(self, extra=None, symlink=False):
        payloads = {
            "tests.tar": b"nested archive is opaque here",
            "source-commit.txt": b"a" * 40 + b"\n",
            "source-tree.txt": b"b" * 40 + b"\n",
            "modules-run-evidence.json": b"{}\n",
            "host-tests-receipt.json": b"{}\n",
        }
        payloads["SHA256SUMS"] = "".join(
            f"{hashlib.sha256(data).hexdigest()}  {name}\n"
            for name, data in payloads.items()
        ).encode()
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "bundle.tar"
            with tarfile.open(path, "w") as archive:
                root = tarfile.TarInfo("modules-bundle")
                root.type = tarfile.DIRTYPE
                archive.addfile(root)
                for name, data in payloads.items():
                    member = tarfile.TarInfo(f"modules-bundle/{name}")
                    if extra and name == "tests.tar":
                        member.name = extra
                    if symlink and name == "tests.tar":
                        member.type = tarfile.SYMTYPE
                        member.linkname = "../../outside"
                        archive.addfile(member)
                    else:
                        member.size = len(data)
                        archive.addfile(member, io.BytesIO(data))
            yield path

    def test_reads_fixed_payload_without_extracting_nested_archive(self):
        with self.bundle() as path:
            result = read_bundle(path)
            self.assertEqual(result["tests.tar"], b"nested archive is opaque here")

    def test_rejects_unexpected_path_and_nonregular_payload(self):
        for kwargs, error in (({"extra": "../../escape"}, "unexpected bundle path"),
                              ({"symlink": True}, "bounded regular file")):
            with self.bundle(**kwargs) as path:
                with self.assertRaisesRegex(InvalidBundle, error):
                    read_bundle(path)

    def nested(self, members):
        output = io.BytesIO()
        with tarfile.open(fileobj=output, mode="w") as archive:
            for name, data, kind in members:
                member = tarfile.TarInfo(name)
                if kind == "symlink":
                    member.type = tarfile.SYMTYPE
                    member.linkname = "../../outside"
                    archive.addfile(member)
                elif kind == "dir":
                    member.type = tarfile.DIRTYPE
                    archive.addfile(member)
                else:
                    member.size = len(data)
                    archive.addfile(member, io.BytesIO(data))
        return output.getvalue()

    def test_reads_and_materializes_allowed_reports_and_receipt(self):
        members = [("app", b"", "dir"), ("app/build", b"", "dir"),
                   ("app/build/test-results/testDebugUnitTest/TEST-suite.xml", b"<testsuite/>", "file"),
                   ("build/host-tests/receipt.json", b'{"schema":1}\n', "file")]
        reports = read_test_reports(self.nested(members))
        with tempfile.TemporaryDirectory() as directory:
            materialize_test_reports(reports, directory)
            self.assertEqual((Path(directory) / "build/host-tests/receipt.json").read_bytes(), b'{"schema":1}\n')

    def test_reads_real_producer_bundle_format(self):
        nested = self.nested([
            ("app/build/test-results/testDebugUnitTest/TEST-suite.xml", b"<testsuite/>", "file"),
            ("build/host-tests/receipt.json", b'{"schema":1}\n', "file"),
        ])
        with tempfile.TemporaryDirectory() as directory:
            outer = Path(directory) / "modules-result.tar"
            payloads = {
                "tests.tar": nested,
                "source-commit.txt": b"a" * 40 + b"\n",
                "source-tree.txt": b"b" * 40 + b"\n",
                "modules-run-evidence.json": b"{}\n",
                "host-tests-receipt.json": b'{"schema":1}\n',
            }
            payloads["SHA256SUMS"] = "".join(
                f"{hashlib.sha256(data).hexdigest()}  {name}\n" for name, data in payloads.items()
            ).encode()
            with tarfile.open(outer, "w") as archive:
                root = tarfile.TarInfo("modules-bundle")
                root.type = tarfile.DIRTYPE
                archive.addfile(root)
                for name, data in payloads.items():
                    member = tarfile.TarInfo(f"modules-bundle/{name}")
                    member.size = len(data)
                    archive.addfile(member, io.BytesIO(data))
            reports = read_test_reports(read_bundle(outer)["tests.tar"])
            destination = Path(directory) / "materialized"
            materialize_test_reports(reports, destination)
            self.assertEqual((destination / "build/host-tests/receipt.json").read_bytes(), b'{"schema":1}\n')

    def test_rejects_traversal_links_duplicates_and_missing_receipt(self):
        allowed = ("build/host-tests/receipt.json", b"{}", "file")
        cases = [[("../escape.xml", b"x", "file"), allowed],
                 [("app/build/test-results/x/TEST-a.xml", b"x", "symlink"), allowed],
                 [allowed, allowed],
                 [("app/build/reports/tests/index.html", b"x", "file")]]
        for members in cases:
            with self.subTest(members=members), self.assertRaises(InvalidBundle):
                read_test_reports(self.nested(members))

    def test_rejects_noncanonical_names_and_preexisting_parent_symlinks(self):
        receipt = ("build/host-tests/receipt.json", b"{}", "file")
        for name in ("app//build/test-results/x/TEST-a.xml", "app/./build/test-results/x/TEST-a.xml"):
            with self.subTest(name=name), self.assertRaises(InvalidBundle):
                read_test_reports(self.nested([(name, b"x", "file"), receipt]))
        reports = read_test_reports(self.nested([
            ("app/build/test-results/x/TEST-a.xml", b"x", "file"), receipt,
        ]))
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "root"
            root.mkdir()
            outside = Path(directory) / "outside"
            outside.mkdir()
            (root / "app").symlink_to(outside, target_is_directory=True)
            with self.assertRaises(InvalidBundle):
                materialize_test_reports(reports, root)


if __name__ == "__main__":
    unittest.main()
