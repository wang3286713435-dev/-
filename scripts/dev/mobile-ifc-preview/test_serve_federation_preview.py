import hashlib
import http.client
import importlib.util
import json
import contextlib
import io
from pathlib import Path
import tempfile
import threading
import unittest

HERE = Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location('federation_preview_server', HERE / 'serve-federation-preview.py')
server_module = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(server_module)


def encoded(value):
    return (json.dumps(value, ensure_ascii=False, sort_keys=True, indent=2)+'\n').encode()


def sample(root, key):
    directory = root / key
    directory.mkdir()
    (directory / 'properties').mkdir()
    source_sha = hashlib.sha256(('test-source-'+key).encode()).hexdigest()
    fragment = ('test-fragment-'+key).encode()
    fragment_sha = hashlib.sha256(fragment).hexdigest()
    fixed = {'FRAGMENTS_MODEL': ('model.frag', fragment), 'COMPONENT_INDEX': ('component-index.json', encoded({'components':[]})),
             'RELATIONS': ('relations.json', b'{}'), 'MODEL_METADATA': ('model-metadata.json', b'{}'),
             'LOCAL_PROPERTIES_SUMMARY': ('properties.json', encoded({'records':[]})), 'QUALITY_REPORT': ('quality-report.json', b'{}'),
             'THUMBNAIL_IMAGE': ('thumbnail.png', b'test-thumbnail'), 'PREVIEW_IMAGE': ('preview.png', b'test-preview')}
    artifacts=[]
    for slot, (name, content) in fixed.items():
        (directory/name).write_bytes(content)
        artifacts.append({'slot':slot,'path':name,'checksum':hashlib.sha256(content).hexdigest(),'sizeBytes':len(content)})
    shard = encoded({'schemaVersion':'bim-lw-local-component-properties/1','record':{'localId':16,'sourceStableId':'test-guid-'+key}})
    (directory/'properties/component-16.json').write_bytes(shard)
    unit={'evidence':'CONVERTER_GEOMETRY_FRAME','symbol':'m','metersPerUnit':1,'fragmentSha256':fragment_sha}
    manifest={'manifestSchemaVersion':'bim-lw-local-preview-artifact-set/1','profile':'MAC_NATIVE_PREVIEW','publicationState':'LOCAL_PREVIEW_ONLY',
              'readyForBimView':False,'standardCandidateCompliant':False,'modelId':'bimmodel_'+source_sha,
              'source':{'format':'IFC','checksum':source_sha,'sizeBytes':123},'artifacts':artifacts,'geometryUnit':unit,
              'localPreview':{'independentGeometryValidation':'NOT_COMPLETED','validationProfile':'SEMANTIC_REPRESENTATION_COVERAGE',
                 'properties':{'layout':'PER_COMPONENT','recordCount':1,'shards':[{'localId':16,'sourceStableId':'test-guid-'+key,
                     'path':'properties/component-16.json','checksum':hashlib.sha256(shard).hexdigest(),'sizeBytes':len(shard)}]}}}
    (directory/'manifest.json').write_bytes(encoded(manifest))
    return {'key':key,'name':'测试专业 '+key,'discipline':'Test','fileName':'source-'+key+'.ifc','artifactsDirectory':str(directory),'expectedSourceSha256':source_sha}


class HttpTests(unittest.TestCase):
    def test_source_bound_building_frames_survive_catalog_and_reject_invalid_evidence(self):
        frames=building_frames(self.members)
        for member,frame in zip(self.members,frames):member['sourceFrame']=frame
        self.save_config();state=server_module.load_configuration(self.config_path)
        self.assertEqual(state['catalog']['members'][1]['sourceFrame'],frames[1])
        self.members[1]['sourceFrame']['fragmentSha256']='e'*64;self.save_config()
        with self.assertRaises(ValueError):server_module.load_configuration(self.config_path)

    def setUp(self):
        self.temporary=tempfile.TemporaryDirectory(prefix='federation-http-')
        self.root=Path(self.temporary.name).resolve()
        self.dist=self.root/'dist';self.dist.mkdir();(self.dist/'index.html').write_text('<html>Built test Viewer</html>')
        (self.dist/'assets').mkdir();(self.dist/'assets/app-test.js').write_text('export const built=true;')
        self.members=[sample(self.root,'one'),sample(self.root,'two')]
        self.config={'schemaVersion':'bim-viewer-federation-server/1','coordinateSystemKey':'TEST_SHARED_FRAME','members':self.members}
        self.config_path=self.root/'private-server-config.json';self.save_config()
        self.server=None

    def save_config(self):
        self.config_path.write_bytes(encoded(self.config))

    def start(self):
        self.server=server_module.create_server(self.dist,self.config_path,bind='127.0.0.1',port=0)
        self.thread=threading.Thread(target=self.server.serve_forever,daemon=True);self.thread.start()

    def request(self,path,method='GET'):
        connection=http.client.HTTPConnection(*self.server.server_address,timeout=5)
        connection.request(method,path);response=connection.getresponse();body=response.read()
        result=(response.status,dict(response.getheaders()),body);connection.close();return result

    def tearDown(self):
        if self.server:
            self.server.shutdown();self.server.server_close();self.thread.join()
        self.temporary.cleanup()

    def test_public_catalog_is_path_free_and_models_keep_distinct_bytes(self):
        self.start()
        status,headers,body=self.request('/assets/federation.json?secret=must-not-appear')
        self.assertEqual(status,200)
        self.assertNotIn(str(self.root).encode(),body)
        self.assertNotIn(b'artifactsDirectory',body)
        catalog=json.loads(body)
        self.assertEqual(catalog['schemaVersion'],'bim-viewer-federation-preview/1')
        self.assertEqual(catalog['publicationState'],'LOCAL_PREVIEW_ONLY')
        self.assertEqual(catalog['coordinateSystemKey'],'TEST_SHARED_FRAME')
        self.assertEqual([x['resourcePrefix'] for x in catalog['members']],['/models/one','/models/two'])
        self.assertEqual(headers['Content-Length'],str(len(body)))
        self.assertEqual(headers['Cache-Control'],'no-cache')
        self.assertEqual(headers['X-Content-Type-Options'],'nosniff')
        self.assertEqual(headers['Referrer-Policy'],'no-referrer')
        self.assertEqual(self.request('/models/one/assets/model.frag')[2],b'test-fragment-one')
        self.assertEqual(self.request('/models/two/assets/model.frag')[2],b'test-fragment-two')
        self.assertIn(b'test-guid-one',self.request('/models/one/assets/properties/component-16.json')[2])
        self.assertEqual(self.request('/assets/app-test.js')[0],200)
        self.assertEqual(self.request('/')[0],200)

    def test_unknown_unlisted_encoded_traversal_api_and_directories_are_denied(self):
        # Even files present on disk are not reachable through undeclared routes.
        (Path(self.members[0]['artifactsDirectory'])/'properties/component-17.json').write_text('undeclared')
        (self.dist/'input.ifc').write_text('private source')
        (self.dist/'api').mkdir();(self.dist/'api/leak.json').write_text('private API')
        self.start()
        for route in ['/models/one/assets/properties/component-17.json','/models/missing/assets/model.frag',
                      '/models/one/assets/request.json','/models/one/assets/../../private-server-config.json',
                      '/models/one/assets/%2e%2e/%2e%2e/private-server-config.json',
                      '/models/one/assets/%252e%252e/private-server-config.json','/models%2fone/assets/model.frag',
                      '/models/one/assets/..%5cprivate-server-config.json','/models/one/assets/',
                      '/assets/','/api','/api/leak.json','/input.ifc','/.git/config','/private-server-config.json']:
            with self.subTest(route=route):self.assertEqual(self.request(route)[0],404)
        self.assertEqual(self.request('/models/one/assets/model.frag',method='POST')[0],405)

    def test_head_lengths_mutated_bytes_and_query_free_logs(self):
        self.start()
        status,headers,body=self.request('/models/one/assets/model.frag',method='HEAD')
        self.assertEqual(status,200);self.assertEqual(body,b'');self.assertEqual(int(headers['Content-Length']),len(b'test-fragment-one'))
        captured=io.StringIO()
        with contextlib.redirect_stdout(captured):self.request('/assets/federation.json?sessionHandle=SECRET_TEST_VALUE')
        self.assertNotIn('SECRET_TEST_VALUE',captured.getvalue());self.assertNotIn('sessionHandle',captured.getvalue())
        (Path(self.members[0]['artifactsDirectory'])/'model.frag').write_bytes(b'tampered-fragment')
        self.assertEqual(self.request('/models/one/assets/model.frag')[0],404)

    def test_wrong_hash_duplicate_key_duplicate_source_and_mixed_frame_rejected_before_binding_port(self):
        original=json.loads(json.dumps(self.config))
        mutations=[lambda c:c['members'][1].update(key='one'),
                   lambda c:c['members'][1].update(expectedSourceSha256=c['members'][0]['expectedSourceSha256']),
                   lambda c:c['members'][1].update(expectedSourceSha256='f'*64)]
        for mutate in mutations:
            self.config=json.loads(json.dumps(original));mutate(self.config);self.save_config()
            with self.assertRaises(ValueError):server_module.load_configuration(self.config_path)
        self.config=original;self.save_config()
        manifest_path=Path(self.members[1]['artifactsDirectory'])/'manifest.json'
        manifest=json.loads(manifest_path.read_text());manifest['geometryUnit'].update(symbol='mm',metersPerUnit=0.001)
        manifest_path.write_bytes(encoded(manifest))
        with self.assertRaisesRegex(ValueError,'frame units'):server_module.load_configuration(self.config_path)

    def test_standard_member_requires_explicit_fragment_bound_geometry_unit(self):
        manifest_path=Path(self.members[0]['artifactsDirectory'])/'manifest.json'
        manifest=json.loads(manifest_path.read_text());unit=manifest.pop('geometryUnit')
        manifest.update(profile='BIM_VIEW',manifestSchemaVersion='bim-lw-artifact-set/1',publicationState='CANDIDATE_UNBOUND')
        manifest.pop('localPreview')
        for descriptor in manifest['artifacts']:
            if descriptor['slot']=='LOCAL_PROPERTIES_SUMMARY':descriptor['slot']='PROPERTIES'
        manifest_path.write_bytes(encoded(manifest))
        with self.assertRaisesRegex(ValueError,'explicit converted-geometry'):server_module.load_configuration(self.config_path)
        self.config['members'][0]['geometryUnit']=unit;self.save_config()
        state=server_module.load_configuration(self.config_path)
        self.assertEqual(state['catalog']['members'][0]['geometryUnit'],unit)
        self.assertEqual(state['verification']['fixedGeometryFrame']['metersPerUnit'],1)
        self.assertFalse(state['verification']['automaticBoxCenterAlignment'])

    def test_source_bound_hash_and_symlink_fail_closed(self):
        root=Path(self.members[0]['artifactsDirectory'])
        (root/'model.frag').write_bytes(b'changed')
        with self.assertRaisesRegex(ValueError,'SHA mismatch'):server_module.load_configuration(self.config_path)
        (root/'model.frag').write_bytes(b'test-fragment-one')
        target=root/'properties/component-16.json';held=root/'original-shard.json';target.rename(held);target.symlink_to(held)
        with self.assertRaisesRegex(ValueError,'regular single-link'):server_module.load_configuration(self.config_path)


def building_frames(members):
    reference=members[0]['expectedSourceSha256'];matrix=lambda x,y:[1,0,0,x,0,1,0,y,0,0,1,0,0,0,0,1]
    target={'globalId':'0'+'A'*21,'matrixMeters':matrix(10,20)};result=[]
    for index,member in enumerate(members):
        manifest=json.loads((Path(member['artifactsDirectory'])/'manifest.json').read_text())
        result.append({'schemaVersion':'viewer-building-frame/1','evidence':'SOURCE_IFC_BUILDING_PLACEMENT','axisConvention':'IFC_Z_UP_TO_VIEWER_Y_UP','sourceSha256':member['expectedSourceSha256'],'fragmentSha256':manifest['geometryUnit']['fragmentSha256'],'referenceSourceSha256':reference,'auditSha256':'a'*64,'sourceBuilding':target if index==0 else {'globalId':'0'+'B'*21,'matrixMeters':matrix(0,0)},'referenceBuilding':target})
    return result

if __name__=='__main__':
    unittest.main()
