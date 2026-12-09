import copy, hashlib, http.client, json, os, shutil, tempfile, threading, unittest
from functools import partial
from http.server import ThreadingHTTPServer
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch
from test_team_review import Base
import team_review, branch_worker


class FederationBranchTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.static = self.root / 'static'
        self.static.mkdir()
        (self.static / 'index.html').write_text('<html><head><title>叠图父模型</title></head><body>VIEWER</body></html>')
        self.fed_file = self.root / 'federation.json'
        self.fed_file.write_text(json.dumps({
            'schemaVersion': 'bim-viewer-federation-preview/1',
            'publicationState': 'LOCAL_PREVIEW_ONLY',
            'coordinateSystemKey': 'EPSG:4547|IFC4',
            'members': [
                {'key': 'S', 'name': '结构 S', 'discipline': '结构', 'fileName': 's.ifc', 'resourcePrefix': '/models/S',
                 'sourceSha256': 'a' * 64, 'manifestSha256': 'b' * 64,
                 'geometryUnit': {'fragmentSha256': 'c' * 64, 'metersPerUnit': 1, 'symbol': 'm', 'evidence': 'CONVERTER_GEOMETRY_FRAME'}},
                {'key': 'AXIS2425', 'name': '24-25轴', 'discipline': '机电', 'fileName': 'mep.ifc', 'resourcePrefix': '/models/AXIS2425',
                 'sourceSha256': 'd' * 64, 'manifestSha256': 'e' * 64,
                 'geometryUnit': {'fragmentSha256': 'f' * 64, 'metersPerUnit': 1, 'symbol': 'm', 'evidence': 'CONVERTER_GEOMETRY_FRAME'}},
            ],
        }))
        self.sources = [
            {
                'modelId': 'sample-' + 'a' * 64,
                'revisionId': 'snapshot-' + 'a' * 64 + '-100',
                'fragmentSha256': 'c' * 64,
                'geometryScale': 1,
                'placement': [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1],
            },
            {
                'modelId': 'sample-' + 'd' * 64,
                'revisionId': 'snapshot-' + 'd' * 64 + '-200',
                'fragmentSha256': 'f' * 64,
                'geometryScale': 1,
                'placement': [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 278.5, -9.1, 48.7, 1],
            },
        ]
        self.binding = {'projectId': '2026120901', 'sources': self.sources}
        self.config = {
            'origin': 'https://viewer-preview.zhuoyusmart.top',
            'shareId': 'beam-hall-overlay-test',
            'db': str(self.root / 'data.db'),
            'node': shutil.which('node'),
            'binding': self.binding,
        }
        cfg = self.root / 'config.json'
        cfg.write_text(json.dumps(self.config))
        self.base = '/p/' + self.config['shareId'] + '/'
        self.now = 100000000
        self.state = dict(base_path=self.base, token='parent-fed-token', cookie_name='parent', cookie='parent-cookie',
                          expiresAtUnix=self.now + 86400, clock=lambda: self.now, bootstrap=b'const basePath = "/p/beam-hall-overlay-test/";')
        with patch.dict(os.environ, {'ZHUOYU_BRANCH_STATIC': str(self.static), 'ZHUOYU_BRANCH_FEDERATION': str(self.fed_file)}):
            klass = team_review.attach(Base, self.state, cfg)
        self.http = ThreadingHTTPServer(('127.0.0.1', 0), partial(klass, state=self.state))
        threading.Thread(target=self.http.serve_forever, daemon=True).start()
        self.addCleanup(self.http.server_close)
        self.addCleanup(self.http.shutdown)

        self.priv = {}
        for u in ('zhuoyu-01', 'zhuoyu-02'):
            dest = self.root / (u + '.json')
            team_review.issue(self.config, u, u, dest)
            self.priv[u] = json.loads(dest.read_bytes())

        palette = dict.fromkeys(['DUCT', 'PIPE', 'ELECTRICAL', 'EQUIPMENT', 'ARCHITECTURE', 'STRUCTURE', 'COVERING', 'PROXY', 'OTHER'], '#112233')
        self.snap = {
            'schemaVersion': 'bim-viewer-viewpoint/1',
            'binding': self.binding,
            'camera': {'position': [100, 20, 30], 'target': [10, 0, 5], 'up': [0, 1, 0], 'fov': 45, 'zoom': 1},
            'appearance': {'palette': palette, 'categoryOpacity': dict.fromkeys(palette, 1), 'selectionColor': '#FFD400', 'selectionOpacity': 1, 'opacity': 1, 'paletteVersion': 3},
            'floor': {'kind': 'all'},
            'visibility': {'models': [{'modelId': s['modelId'], 'revisionId': s['revisionId'], 'visible': True} for s in self.sources], 'manualHidden': [], 'tools': []},
            'sections': [{'kind': 'plane', 'axis': 'Y', 'position': [0, 2, 0], 'normal': [0, -1, 0], 'flipped': False, 'helpersVisible': True}],
        }

    def call(self, method, path, body=None, cookie='', headers_extra=None):
        conn = http.client.HTTPConnection('127.0.0.1', self.http.server_port)
        headers = {'Cookie': cookie, 'Origin': self.config['origin'], **(headers_extra or {})}
        if body is not None:
            headers['Content-Type'] = 'application/json'
        conn.request(method, self.base + path, body=None if body is None else json.dumps(body), headers=headers)
        r = conn.getresponse()
        data = r.read()
        out = (r.status, json.loads(data) if r.getheader('Content-Type', '').startswith('application/json') else data, r.getheader('Set-Cookie', '').split(';')[0])
        conn.close()
        return out

    def login(self, path, gate, username):
        status, _, session = self.call('POST', path + 'team/login', self.priv[username], gate)
        self.assertEqual(status, 200)
        return gate + '; ' + session

    def save(self, path, cookie, name, payload):
        return self.call('POST', path + 'team/viewpoints', {'kind': 'viewpoint', 'name': name, 'binding': payload['binding'], 'payload': payload}, cookie)

    def _write_member_artifacts(self, art_dir, src, guids, frag_bytes):
        art_dir.mkdir(parents=True)
        sha = hashlib.sha256(frag_bytes).hexdigest()
        (art_dir / 'model.frag').write_bytes(frag_bytes)
        (art_dir / 'component-index.json').write_text(json.dumps({'components': [{'sourceStableId': g} for g in guids]}))
        checksum = src['modelId'][7:]
        size_bytes = int(src['revisionId'].rsplit('-', 1)[1])
        (art_dir / 'manifest.json').write_text(json.dumps({
            'source': {'checksum': checksum, 'sizeBytes': size_bytes},
            'artifacts': [{'slot': 'FRAGMENTS_MODEL', 'checksum': sha}],
        }))
        return sha

    def test_two_member_federation_branch_routing_and_backprojection(self):
        parent = self.login('', 'parent=parent-cookie', 'zhuoyu-01')
        view = self.save('', parent, '双模型Y剖切', self.snap)[1]
        status, job, _ = self.call('POST', 'team/branches', {'viewpointId': view['id']}, parent)
        self.assertEqual(status, 202)

        def mock_fed(args, **kwargs):
            self.assertIn('--federation', args)
            out = Path(args[args.index('--output') + 1])
            sha_s = self._write_member_artifacts(out / 'models' / 'S' / 'artifacts', self.sources[0], ['s-1'], b'frag-s')
            sha_a = self._write_member_artifacts(out / 'models' / 'AXIS2425' / 'artifacts', self.sources[1], ['a-1'], b'frag-a')
            child_binding = copy.deepcopy(self.binding)
            child_binding['sources'][0]['fragmentSha256'] = sha_s
            child_binding['sources'][1]['fragmentSha256'] = sha_a
            child_snap = copy.deepcopy(self.snap)
            child_snap['binding'] = child_binding
            child_snap['sections'] = []
            (out / 'federation.json').write_text(json.dumps({
                'schemaVersion': 'bim-viewer-federation-preview/1',
                'members': [
                    {'key': 'S', 'geometryUnit': {'fragmentSha256': sha_s, 'metersPerUnit': 1, 'symbol': 'm', 'evidence': 'CONVERTER_GEOMETRY_FRAME'}},
                    {'key': 'AXIS2425', 'geometryUnit': {'fragmentSha256': sha_a, 'metersPerUnit': 1, 'symbol': 'm', 'evidence': 'CONVERTER_GEOMETRY_FRAME'}},
                ],
            }))
            (out / 'branch.json').write_text(json.dumps({
                'mode': 'federation',
                'cameraOffset': [0, 0, 0],
                'binding': child_binding,
                'initialSnapshot': child_snap,
            }))
            return SimpleNamespace(returncode=0)

        self.assertTrue(branch_worker.work(self.config, None, Path('runner'), now=self.now, run=mock_fed, federation=self.fed_file))
        detail = self.call('GET', 'team/branches/' + job['id'], cookie=parent)[1]
        self.assertEqual(detail['status'], 'ready')
        prefix = 'b/' + job['id'] + '/'
        _, _, gate = self.call('GET', prefix + '?share=' + detail['shareUrl'].split('share=')[1])
        ctx = self.call('GET', prefix + 'team/branch-context', cookie=gate)[1]
        self.assertEqual(ctx['mode'], 'federation')
        self.assertEqual(self.call('GET', prefix + 'assets/federation.json', cookie=gate)[0], 200)
        self.assertEqual(self.call('GET', prefix + 'models/AXIS2425/assets/model.frag', cookie=gate)[1], b'frag-a')
        with patch('branch_api.asset_url', return_value='https://example.invalid/signed') as signing:
            self.assertEqual(self.call('GET', prefix + 'models/S/assets/model.frag', cookie=gate)[0], 307)
            signing.assert_called_once_with(self.config, job['id'], 'models/S/assets/model.frag', self.now, self.state['expiresAtUnix'])
            self.assertEqual(self.call('GET', prefix + 'models/S/assets/model.frag?delivery=local', cookie=gate, headers_extra={'Range': 'bytes=2-'})[:2], (206, b'ag-s'))

        # Create child viewpoint referencing AXIS2425 and reject unknown guid
        child_u2 = self.login(prefix, gate, 'zhuoyu-02')
        child_snap = copy.deepcopy(ctx['initialSnapshot'])
        child_snap['visibility']['manualHidden'] = [{'modelId': self.sources[1]['modelId'], 'revisionId': self.sources[1]['revisionId'], 'sourceStableId': 'a-1'}]
        self.assertEqual(self.save(prefix, child_u2, '子视点', child_snap)[0], 201)
        bad_snap = copy.deepcopy(child_snap)
        bad_snap['visibility']['manualHidden'][0]['sourceStableId'] = 'missing'
        self.assertEqual(self.save(prefix, child_u2, '坏视点', bad_snap)[0], 400)

    def test_single_surviving_member_camera_offset_backprojection(self):
        parent = self.login('', 'parent=parent-cookie', 'zhuoyu-01')
        view = self.save('', parent, '仅保留24-25轴', self.snap)[1]
        job = self.call('POST', 'team/branches', {'viewpointId': view['id']}, parent)[1]
        offset = [278.5, -9.1, 48.7]

        def mock_single_from_fed(args, **kwargs):
            out = Path(args[args.index('--output') + 1])
            sha_a = self._write_member_artifacts(out / 'artifacts', self.sources[1], ['a-1'], b'only-axis')
            single_src = copy.deepcopy(self.sources[1])
            single_src['fragmentSha256'] = sha_a
            single_src['placement'] = [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1]
            child_binding = {'projectId': self.binding['projectId'], 'sources': [single_src]}
            child_snap = copy.deepcopy(self.snap)
            child_snap['binding'] = child_binding
            child_snap['sections'] = []
            child_snap['visibility']['models'] = [{'modelId': single_src['modelId'], 'revisionId': single_src['revisionId'], 'visible': True}]
            child_snap['camera']['position'] = [self.snap['camera']['position'][i] - offset[i] for i in range(3)]
            child_snap['camera']['target'] = [self.snap['camera']['target'][i] - offset[i] for i in range(3)]
            (out / 'branch.json').write_text(json.dumps({
                'mode': 'single',
                'sourceKey': 'AXIS2425',
                'cameraOffset': offset,
                'binding': child_binding,
                'initialSnapshot': child_snap,
                'geometryUnit': {'fragmentSha256': sha_a, 'metersPerUnit': 1, 'symbol': 'm', 'evidence': 'CONVERTER_GEOMETRY_FRAME'},
            }))
            return SimpleNamespace(returncode=0)

        self.assertTrue(branch_worker.work(self.config, None, Path('runner'), now=self.now, run=mock_single_from_fed, federation=self.fed_file))
        detail = self.call('GET', 'team/branches/' + job['id'], cookie=parent)[1]
        prefix = 'b/' + job['id'] + '/'
        _, _, gate = self.call('GET', prefix + '?share=' + detail['shareUrl'].split('share=')[1])
        ctx = self.call('GET', prefix + 'team/branch-context', cookie=gate)[1]
        self.assertEqual(ctx['mode'], 'single')

        child_u2 = self.login(prefix, gate, 'zhuoyu-02')
        child_snap = copy.deepcopy(ctx['initialSnapshot'])
        child_snap['sections'] = [{'kind': 'plane', 'axis': 'Y', 'position': [0, 5, 0], 'normal': [0, -1, 0], 'flipped': False, 'helpersVisible': True}]
        created = self.save(prefix, child_u2, '子剖切', child_snap)[1]

        restored = self.call('GET', f"team/branches/{job['id']}/viewpoints/{created['id']}", cookie=parent)[1]['snapshot']
        self.assertEqual(restored['binding'], self.binding)
        self.assertEqual(restored['camera']['position'], self.snap['camera']['position'])
        self.assertEqual(restored['sections'][1]['position'], [278.5, -4.1, 48.7])
        # Non-surviving S is hidden in parent back-projection, AXIS2425 stays visible
        vis = {(m['modelId'], m['revisionId']): m['visible'] for m in restored['visibility']['models']}
        self.assertFalse(vis[(self.sources[0]['modelId'], self.sources[0]['revisionId'])])
        self.assertTrue(vis[(self.sources[1]['modelId'], self.sources[1]['revisionId'])])


if __name__ == '__main__':
    unittest.main()
