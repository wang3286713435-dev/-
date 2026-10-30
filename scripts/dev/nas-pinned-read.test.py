import importlib.util
import os
from pathlib import Path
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
