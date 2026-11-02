import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
from contextlib import nullcontext

HELPER = Path(__file__).resolve().parents[1] / 'ops' / 'native' / 'nas-project-inventory.py'


def load_helper():
    spec = importlib.util.spec_from_file_location('nas_project_inventory', HELPER)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def request_for(authority, root, relative='', after=None, limit=2):
    a, r = authority.stat(), root.stat()
    return dict(version=1, authority=str(authority), root=str(root),
                authorityIdentity='a' * 64, rootIdentity='b' * 64,
                authorityDev=a.st_dev, authorityIno=a.st_ino, rootDev=r.st_dev, rootIno=r.st_ino,
                relativeDirectory=relative, ancestors=[], afterName=after, limit=limit,
                maxChildren=100, timeoutSeconds=10)


class NativeInventoryTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.authority = Path(self.temporary.name).resolve()
        self.root = self.authority / '项目甲'
        self.root.mkdir()
        self.helper = load_helper()

    def tearDown(self):
        self.temporary.cleanup()

    def test_all_types_zero_byte_empty_directory_and_utf16_paging(self):
        names = ['中文模型.osgb', '保留.db', '副本.bak', '无后缀', '空文件', '\ue000', '😀']
        for name in names:
            (self.root / name).write_bytes(b'' if name == '空文件' else b'content')
        (self.root / '空目录').mkdir()
        expected = sorted(names + ['空目录'], key=lambda name: name.encode('utf-16-be'))
        seen, after, digests = [], None, set()
        while True:
            page = self.helper.read_page(request_for(self.authority, self.root, after=after))
            digests.add(page['listingDigest'])
            self.assertEqual(page['childCount'], len(expected))
            self.assertLessEqual(len(page['entries']), 2)
            seen.extend(page['entries'])
            if page['exhausted']:
                break
            after = page['entries'][-1]['name']
        self.assertEqual([entry['name'] for entry in seen], expected)
        self.assertEqual(len(digests), 1)
        self.assertEqual(next(entry for entry in seen if entry['name'] == '空文件')['sizeBytes'], 0)
        directory = next(entry for entry in seen if entry['name'] == '空目录')
        child = self.helper.read_page(request_for(self.authority, self.root, relative='空目录'))
        self.assertEqual(child['entries'], [])
        self.assertTrue(child['exhausted'])
        self.assertEqual(child['stamp']['identity'], directory['identity'])

    def test_symlink_is_reported_but_never_followed(self):
        outside = self.authority / 'outside'
        outside.mkdir()
        (outside / 'private-file').write_bytes(b'secret')
        (self.root / 'link').symlink_to(outside, target_is_directory=True)
        page = self.helper.read_page(request_for(self.authority, self.root))
        self.assertEqual(page['entries'][0]['kind'], 'SYMBOLIC_LINK')
        self.assertIsNone(page['entries'][0]['identity'])
        with self.assertRaises(self.helper.ReadRejected):
            self.helper.read_page(request_for(self.authority, self.root, relative='link'))

    def test_pinned_root_replaced_by_symlink_fails_without_outside_entries(self):
        (self.root / 'authorized').write_bytes(b'ok')
        outside = self.authority / 'outside'
        outside.mkdir()
        (outside / 'secret').write_bytes(b'not-to-enumerate')
        request = request_for(self.authority, self.root)
        def replace():
            self.root.rename(self.authority / 'old-root')
            self.root.symlink_to(outside, target_is_directory=True)
        with self.assertRaises(self.helper.ReadRejected):
            self.helper.read_page(request, after_open=replace)

    def test_change_during_scan_is_incomplete(self):
        (self.root / 'first').touch()
        def mutate():
            (self.root / 'second').touch()
        with self.assertRaises(self.helper.ReadRejected) as error:
            self.helper.read_page(request_for(self.authority, self.root), after_scan=mutate)
        self.assertEqual(error.exception.reason, 'DIRECTORY_CHANGED')

    def test_opened_intermediate_directory_cannot_be_replaced_with_real_directory(self):
        child = self.root / 'child'
        child.mkdir()
        (child / 'authorized').touch()
        request = request_for(self.authority, self.root, relative='child')
        def replace():
            child.rename(self.root / 'saved-child')
            child.mkdir()
            (child / 'replacement-only').touch()
        with self.assertRaises(self.helper.ReadRejected):
            self.helper.read_page(request, after_open=replace)

    def test_temporary_link_replacement_restored_before_tail_check_is_rejected(self):
        child = self.root / 'child'
        child.mkdir()
        outside = self.authority / 'outside'
        outside.mkdir()
        request = request_for(self.authority, self.root, relative='child')
        def replace_and_restore():
            child.rename(self.root / 'saved-child')
            child.symlink_to(outside, target_is_directory=True)
            child.unlink()
            (self.root / 'saved-child').rename(child)
        with self.assertRaises(self.helper.ReadRejected):
            self.helper.read_page(request, after_open=replace_and_restore)

    def test_wrong_root_identity_and_ancestor_stamp_are_rejected(self):
        request = request_for(self.authority, self.root)
        request['rootIno'] += 1
        with self.assertRaises(self.helper.ReadRejected):
            self.helper.read_page(request)
        child = self.root / 'child'
        child.mkdir()
        parent = self.helper.read_page(request_for(self.authority, self.root))
        request = request_for(self.authority, self.root, relative='child')
        request['ancestors'] = [dict(relativeDirectory='', stamp={**parent['stamp'], 'identity': 'f' * 64})]
        with self.assertRaises(self.helper.ReadRejected):
            self.helper.read_page(request)

    def test_scan_limit_is_not_reported_as_exhaustion(self):
        for index in range(4):
            (self.root / str(index)).touch()
        request = request_for(self.authority, self.root)
        request['maxChildren'] = 3
        with self.assertRaises(self.helper.ReadRejected) as error:
            self.helper.read_page(request)
        self.assertEqual(error.exception.reason, 'DIRECTORY_LIMIT')

    def test_digest_covers_file_metadata_and_not_iteration_order(self):
        file = self.root / 'file'
        file.write_bytes(b'a')
        first = self.helper.read_page(request_for(self.authority, self.root))
        file.write_bytes(b'longer')
        second = self.helper.read_page(request_for(self.authority, self.root))
        self.assertNotEqual(first['listingDigest'], second['listingDigest'])
        self.assertEqual(first['entries'][0]['identity'], second['entries'][0]['identity'])

    def test_digest_and_page_order_do_not_depend_on_native_iteration_order(self):
        for name in ['z', 'a', '长' * 80 + '.txt', '😀', '\ue000']:
            (self.root / name).touch()
        expected = self.helper.read_page(request_for(self.authority, self.root))
        with os.scandir(self.root) as stream:
            entries = list(stream)
        with mock.patch.object(self.helper.os, 'scandir', side_effect=lambda fd: nullcontext(iter(reversed(entries)))) as scanner:
            # Preserve the capability assertion for the replacement used by this fixture.
            with mock.patch.object(self.helper.os, 'supports_fd', os.supports_fd | {scanner}):
                reordered = self.helper.read_page(request_for(self.authority, self.root))
        self.assertEqual(expected, reordered)

    def test_invalid_scope_and_unknown_request_fields_fail_closed(self):
        for relative in ['../outside', '/outside', 'a//b', 'a/./b', 'a/../b']:
            with self.assertRaises(self.helper.ReadRejected):
                self.helper.read_page(request_for(self.authority, self.root, relative=relative))
        request = request_for(self.authority, self.root)
        request['command'] = 'not supported'
        with self.assertRaises(self.helper.ReadRejected):
            self.helper.read_page(request)

    def test_separate_processes_can_resume_one_page_without_server_memory(self):
        for name in ['a', 'b', 'c']:
            (self.root / name).touch()
        request = request_for(self.authority, self.root, limit=1)
        first = self.run_helper(request)
        request['afterName'] = first['entries'][-1]['name']
        second = self.run_helper(request)
        self.assertEqual([first['entries'][0]['name'], second['entries'][0]['name']], ['a', 'b'])
        self.assertEqual(first['listingDigest'], second['listingDigest'])

    def run_helper(self, request):
        process = subprocess.run([sys.executable, '-I', '-S', str(HELPER)],
                                 input=json.dumps(request).encode(), capture_output=True, timeout=15)
        self.assertEqual(process.returncode, 0, process.stderr.decode())
        payload = json.loads(process.stdout)
        self.assertTrue(payload['ok'])
        return payload['page']


if __name__ == '__main__':
    unittest.main()
