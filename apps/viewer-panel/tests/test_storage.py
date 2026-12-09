import hashlib
import io
import json
import sys
import tempfile
import time
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from storage import CosStorage


class Missing(Exception):
    def get_status_code(self):
        return 404


class Objects:
    def __init__(self):
        self.data = {}
        self.headers = {}
        self.reject = None

    def get_bucket_versioning(self, **kwargs):
        return {}

    def put_object(self, Key, Body, **kwargs):
        if Key.endswith(self.reject or '___'):
            raise OSError('transport failed')
        data = Body if isinstance(Body, bytes) else Body.read()
        self.data[Key] = data
        self.headers[Key] = kwargs
        return {'ETag': '"' + hashlib.md5(data).hexdigest() + '"'}

    def get_object(self, Key, **kwargs):
        if Key not in self.data:
            raise Missing()
        data = self.data[Key]
        return {'Body': type('Body', (), {'get_raw_stream': lambda _: io.BytesIO(data)})()}

    def delete_object(self, Key, **kwargs):
        self.data.pop(Key, None)
        return {}

    def get_presigned_url(self, Bucket, Key, Method, Expired):
        now = int(time.time())
        return f'https://{Bucket}.cos.ap-guangzhou.myqcloud.com/{Key}?q-sign-time={now};{now+Expired}'


class StorageTests(unittest.TestCase):
    def setUp(self):
        self.fake = Objects()
        self.store = CosStorage(self.fake, 'test-12345', 'ap-guangzhou')
        self.root = tempfile.TemporaryDirectory()
        self.addCleanup(self.root.cleanup)
        self.pkg = Path(self.root.name)
        self.id = 'a' * 32
        self.names = ['model.frag', 'relations.json', 'component-index.json', 'properties.json',
                      'model-metadata.json', 'quality-report.json', 'preview.png', 'thumbnail.png']
        self.shard = 'properties/component-9.json'
        (self.pkg / 'properties').mkdir()
        rows = []
        for name in [*self.names, self.shard]:
            data = (name.encode() + b'\n') * 150
            (self.pkg / name).write_bytes(data)
            rows.append(dict(path=name, sizeBytes=len(data), checksum=hashlib.sha256(data).hexdigest()))
        (self.pkg / 'manifest.json').write_text(json.dumps({'artifacts': rows[:-1],
            'localPreview': {'properties': {'shards': rows[-1:]}}}))
        (self.pkg / 'private.ifc').write_text('not public')

    def test_cache_and_partial_cleanup(self):
        import gzip
        names = self.store.upload_package(self.id, self.pkg)
        self.assertEqual(set(names), {'manifest.json', self.shard, *self.names})
        prefix = f'viewer-preview/panel/{self.id}/'
        key = prefix + 'model.frag'
        self.assertEqual(gzip.decompress(self.fake.data[key]), (self.pkg / 'model.frag').read_bytes())
        self.assertNotIn(prefix + 'private.ifc', self.fake.data)
        sentinel = 'viewer-preview/existing/sample/model.frag'
        self.fake.data[sentinel] = b'other preview'
        self.store.delete_package(self.id)
        self.store.delete_package(self.id)
        self.assertEqual(self.fake.data, {sentinel: b'other preview'})
        self.fake.reject = 'component-9.json'
        with self.assertRaises(OSError):
            self.store.upload_package(self.id, self.pkg)
        self.store.delete_package(self.id)
        self.assertEqual(self.fake.data, {sentinel: b'other preview'})

    def test_signing_scope_and_expiry(self):
        from urllib.parse import parse_qs, urlsplit
        until = int(time.time()) + 12
        u = urlsplit(self.store.signed_get(self.id, self.shard, until))
        self.assertTrue(str(u.path).endswith('/' + self.shard))
        self.assertLessEqual(int(parse_qs(u.query)['q-sign-time'][0].split(';')[1]), until)
        for source, name, deadline in (('../old', 'model.frag', until), (self.id, '../old.ifc', until),
                                        (self.id, 'model.frag', int(time.time())-1)):
            with self.assertRaises(ValueError):
                self.store.signed_get(source, name, deadline)

    def test_manifest_hash_and_file_set(self):
        (self.pkg / 'model.frag').write_bytes(b'changed')
        with self.assertRaises(ValueError):
            self.store.upload_package(self.id, self.pkg)
        self.store.delete_package(self.id)
        self.assertFalse(self.fake.data)
