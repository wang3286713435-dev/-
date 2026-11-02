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


class PinnedReadTest(unittest.TestCase):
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
