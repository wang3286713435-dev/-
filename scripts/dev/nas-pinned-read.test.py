import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


HELPER = Path(__file__).resolve().parents[1] / "ops" / "native" / "nas-pinned-read.py"


def load_helper():
    spec = importlib.util.spec_from_file_location("nas_pinned_read", HELPER)
    helper = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(helper)
    return helper


def request_for(root, file):
    root_stat, file_stat = root.stat(), file.stat()
    return dict(root=str(root), path=str(file), size=file_stat.st_size,
                mtimeMillis=file_stat.st_mtime_ns // 1_000_000,
                rootDev=root_stat.st_dev, rootIno=root_stat.st_ino,
                fileDev=file_stat.st_dev, fileIno=file_stat.st_ino)


def frozen_request_for(authority, root, file):
    request = request_for(root, file)
    authority_stat = authority.stat()
    request.update(purpose="PROJECT_INTAKE_FROZEN", maxBytes=max(1, request["size"]),
                   authority=str(authority), authorityDev=authority_stat.st_dev,
                   authorityIno=authority_stat.st_ino, mtimeNanos=file.stat().st_mtime_ns)
    return request


class PinnedReadTest(unittest.TestCase):
    def test_large_intake_deadline_scales_with_size_but_legacy_remains_sixty_seconds(self):
        helper = load_helper()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve()
            file = root / "file"
            file.write_bytes(b"abc")
            request = request_for(root, file)
            self.assertEqual(helper.read_deadline_seconds(request), 60)
            request.update(purpose="PROJECT_INTAKE", maxBytes=32 * 1024**3,
                           size=13 * 1024**3)
            self.assertEqual(helper.read_deadline_seconds(request), 13 * 1024 + 60)
            request["size"] = request["maxBytes"]
            self.assertEqual(helper.read_deadline_seconds(request), 6 * 60 * 60)
            request["maxBytes"] = True
            with self.assertRaises(ValueError):
                helper.read_deadline_seconds(request)

    def test_frozen_intake_rejects_replaced_authority_root_or_same_metadata_file(self):
        helper = load_helper()
        for target in ("authority", "root", "file"):
            with self.subTest(target=target), tempfile.TemporaryDirectory() as temporary:
                base = Path(temporary).resolve()
                authority = base / "authority"
                root = authority / "project"
                root.mkdir(parents=True)
                file = root / "file"
                file.write_bytes(b"abc")
                request = frozen_request_for(authority, root, file)
                if target == "authority":
                    authority.rename(base / "old-authority")
                    authority.mkdir()
                    (base / "old-authority" / "project").rename(root)
                elif target == "root":
                    root.rename(authority / "old-project")
                    root.mkdir()
                    (authority / "old-project" / "file").rename(file)
                else:
                    file.rename(root / "old-file")
                    file.write_bytes(b"xyz")
                    os.utime(file, ns=(request["mtimeNanos"], request["mtimeNanos"]))
                with self.assertRaises(ValueError):
                    helper.open_source(request)

    def test_frozen_intake_checks_exact_nanoseconds(self):
        helper = load_helper()
        with tempfile.TemporaryDirectory() as temporary:
            authority = Path(temporary).resolve()
            root = authority / "project"
            root.mkdir()
            file = root / "file"
            file.write_bytes(b"abc")
            os.utime(file, ns=(1700000000123456000, 1700000000123456000))
            request = frozen_request_for(authority, root, file)
            os.utime(file, ns=(1700000000123456001, 1700000000123456001))
            self.assertEqual(file.stat().st_mtime_ns // 1_000_000, request["mtimeMillis"])
            with self.assertRaises(ValueError):
                helper.open_source(request)

    def test_frozen_intake_supports_empty_large_and_authority_equal_to_root(self):
        helper = load_helper()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve()
            for size in (0, 100 * 1024 * 1024 + 1):
                file = root / str(size)
                with file.open("wb") as stream:
                    stream.truncate(size)
                descriptor = helper.open_source(frozen_request_for(root, root, file))
                try:
                    self.assertEqual(os.fstat(descriptor).st_size, size)
                finally:
                    os.close(descriptor)

    def test_intake_accepts_empty_and_large_files_but_legacy_keeps_its_bound(self):
        helper = load_helper()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve()
            for size in (0, 100 * 1024 * 1024 + 1):
                file = root / str(size)
                with file.open("wb") as stream:
                    stream.truncate(size)
                request = request_for(root, file)
                with self.assertRaises(ValueError):
                    helper.open_source(request)
                request.update(purpose="PROJECT_INTAKE", maxBytes=max(1, size))
                descriptor = helper.open_source(request)
                try:
                    self.assertEqual(os.fstat(descriptor).st_size, size)
                finally:
                    os.close(descriptor)

    def test_intake_request_requires_exact_shape_and_integer_bounds(self):
        helper = load_helper()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve()
            file = root / "file"
            file.write_bytes(b"abc")
            request = request_for(root, file)
            request.update(purpose="PROJECT_INTAKE", maxBytes=3)
            for changes in ({"maxBytes": 0}, {"maxBytes": 2}, {"maxBytes": True},
                            {"maxBytes": "3"}, {"maxBytes": 1 << 63}, {"size": -1},
                            {"size": True}, {"size": "3"}, {"purpose": "REPAIR"}):
                with self.subTest(changes=changes), self.assertRaises(ValueError):
                    helper.open_source({**request, **changes})
            for dropped in ("maxBytes", "purpose"):
                invalid = dict(request)
                del invalid[dropped]
                with self.assertRaises(ValueError):
                    helper.open_source(invalid)

    def test_intake_declared_size_mismatch_rejects_before_read(self):
        helper = load_helper()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve()
            file = root / "file"
            file.write_bytes(b"abc")
            request = request_for(root, file)
            request.update(purpose="PROJECT_INTAKE", maxBytes=3, size=2)
            with self.assertRaises(ValueError):
                helper.open_source(request)

    def test_objectification_helper_handles_intake_empty_and_retains_legacy_100_mib_limit(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve()
            file = root / "empty"
            file.touch()
            request = request_for(root, file)
            request.update(purpose="PROJECT_INTAKE", maxBytes=1)
            result = subprocess.run([sys.executable, "-I", "-S", str(HELPER.with_name("nas-objectification-pinned-read.py"))],
                                    input=json.dumps(request).encode(), capture_output=True, timeout=5)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(result.stdout, b"")
            request.pop("purpose")
            request.pop("maxBytes")
            result = subprocess.run([sys.executable, "-I", "-S", str(HELPER.with_name("nas-objectification-pinned-read.py"))],
                                    input=json.dumps(request).encode(), capture_output=True, timeout=5)
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual(result.stdout, b"")
            large = root / "large"
            with large.open("wb") as stream:
                stream.truncate(100 * 1024 * 1024 + 1)
            result = subprocess.run([sys.executable, "-I", "-S", str(HELPER.with_name("nas-objectification-pinned-read.py"))],
                                    input=json.dumps(request_for(root, large)).encode(), capture_output=True, timeout=5)
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual(result.stdout, b"")

    def test_intake_does_not_follow_a_file_symlink(self):
        helper = load_helper()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve()
            file = root / "actual"
            file.write_bytes(b"abc")
            link = root / "link"
            link.symlink_to(file)
            request = request_for(root, link)
            request.update(purpose="PROJECT_INTAKE", maxBytes=3)
            with self.assertRaises(OSError):
                helper.open_source(request)

    def test_ancestor_replacement_cannot_redirect_a_pinned_root(self):
        helper = load_helper()
        with tempfile.TemporaryDirectory() as temporary:
            base = Path(temporary).resolve()
            root = base / "root"
            root.mkdir()
            file = root / "file"
            file.write_bytes(b"authorized")
            outside = base / "outside"
            outside.mkdir()
            (outside / "file").write_bytes(b"confidential")
            root_stat = root.stat()
            file_stat = file.stat()
            request = dict(root=str(root), path=str(file), size=file_stat.st_size,
                           mtimeMillis=file_stat.st_mtime_ns // 1_000_000,
                           rootDev=root_stat.st_dev, rootIno=root_stat.st_ino,
                           fileDev=file_stat.st_dev, fileIno=file_stat.st_ino)

            def replace():
                root.rename(base / "pinned-original")
                root.symlink_to(outside, target_is_directory=True)

            descriptor = helper.open_source(request, after_root_open=replace)
            try:
                self.assertEqual(os.read(descriptor, 64), b"authorized")
            finally:
                os.close(descriptor)

    def test_an_unopened_child_directory_replaced_with_a_symlink_is_rejected(self):
        helper = load_helper()
        with tempfile.TemporaryDirectory() as temporary:
            base = Path(temporary).resolve()
            root = base / "root"
            child = root / "child"
            child.mkdir(parents=True)
            file = child / "file"
            file.write_bytes(b"authorized")
            outside = base / "outside"
            outside.mkdir()
            (outside / "file").write_bytes(b"confidential")
            request = request_for(root, file)

            def replace():
                child.rename(root / "old-child")
                child.symlink_to(outside, target_is_directory=True)

            with self.assertRaises(OSError):
                helper.open_source(request, after_root_open=replace)

    def test_wrong_file_identity_is_rejected_before_content_is_returned(self):
        helper = load_helper()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary).resolve()
            file = root / "file"
            file.write_bytes(b"authorized")
            request = request_for(root, file)
            request["fileIno"] += 1
            with self.assertRaises(ValueError):
                helper.open_source(request)


if __name__ == "__main__":
    unittest.main()
