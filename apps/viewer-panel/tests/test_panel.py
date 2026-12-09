import io
import json
import os
import sys
import tempfile
import time
import unittest
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from werkzeug.exceptions import Unauthorized
from werkzeug.test import Client
from werkzeug.wrappers import Response

ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT))
from app import create_app, mount
from catalog import Catalog, DAY, Processor, RETENTION
from converter import convert_ifc
from storage import CosStorage
from public_share import create_public_app, ShareGrants, load_share_key

ORIGIN='https://panel.example'
SOURCE=ROOT.parents[1]/'scripts/dev/mobile-ifc-preview/fixtures/mac-native-preview-smoke.ifc'


class EmployeeFixture:
    def employee(self, cookies):
        for user in ('one','two'):
            if 'viewer_panel_lobby='+user in cookies:
                return {'id':user,'name':'员工 '+user}
        raise Unauthorized('请登录')
    def has_project(self,cookies,project):
        return self.employee(cookies)['id']=='one' and project=='120'


class MemoryStorage:
    def __init__(self):
        self.files={}
    def upload_package(self,model,directory):
        paths=[p.name for p in directory.iterdir()]
        for name in paths:
            self.files[model,name]=(directory/name).read_bytes()
        return paths
    def signed_get(self,model,name,expires,*,method):
        return f'https://model-storage.example/{model}/{name}?until={expires}&method={method}'
    def delete_package(self,model):
        for key in list(self.files):
            if key[0]==model:
                del self.files[key]


UNIT = dict(metersPerUnit=1, symbol='m', evidence='CONVERTER_GEOMETRY_FRAME',fragmentSha256='a'*64)


def package(source,output):
    output.mkdir()
    (output/'manifest.json').write_text(json.dumps({'geometryUnit':UNIT}))
    (output/'model.frag').write_bytes(b'geometry')


class PanelFlow(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.time=int(time.time())
        self.catalog=Catalog(self.tmp.name,lambda:self.time)
        self.storage=MemoryStorage()
        self.worker=Processor(self.catalog,self.storage,package)
        self.app=create_app(self.catalog,self.worker,EmployeeFixture(),ORIGIN,'120',
                            viewer_dir=ROOT/'web',share_origin='https://share.example')
        self.app.testing=True
        self.owner=self.app.test_client()
        self.owner.set_cookie('viewer_panel_lobby','one',domain='panel.example')
        self.guest=self.app.test_client()

    def upload(self,content=None):
        response=self.owner.post('/api/models?name=fixture.ifc',base_url=ORIGIN,
                headers={'Origin':ORIGIN},content_type='application/octet-stream',
                data=SOURCE.read_bytes() if content is None else content)
        self.assertIn(response.status_code,(200,202),response.data)
        return response.json

    def test_conversion_reuse_shares_guest_retention(self):
        model=self.upload()['model']['id']
        self.assertTrue(self.upload()['reused'])
        self.worker.process_one()
        self.assertFalse(self.worker.process_one())
        self.assertEqual(list(self.catalog.jobs.iterdir()),[])
        self.assertEqual(self.upload()['model']['id'],model)
        api=f'/api/models/{model}'
        items=self.owner.get(api+'/shares',base_url=ORIGIN).json['shares']
        self.assertEqual(len(items),1)
        link=urlsplit(items[0]['url'])
        self.assertEqual(link.netloc,'share.example')
        exchange=self.guest.get(link.path+'?'+link.query,base_url='https://share.example')
        self.assertEqual(exchange.status_code,303)
        self.assertNotIn('share=', exchange.location)
        self.assertIn('HttpOnly',exchange.headers['Set-Cookie'])
        with self.guest.get(link.path,base_url='https://share.example') as page:
            self.assertEqual(page.status_code,200)
        ctx=self.guest.get(link.path+'context.json',base_url='https://share.example').json
        self.assertIsNone(ctx['projectId'])
        self.assertEqual(ctx['geometryUnit'],UNIT)
        self.assertEqual(self.guest.get(link.path+'assets/model.frag',base_url='https://share.example').status_code,307)
        self.assertEqual(self.guest.get(link.path+'assets/input.ifc',base_url='https://share.example').status_code,404)
        self.assertEqual(self.guest.get(api+'/shares',base_url='https://share.example').status_code,401)
        other=self.app.test_client()
        other.set_cookie('viewer_panel_lobby','two',domain='panel.example')
        self.assertEqual(other.get(api+'/shares',base_url=ORIGIN).status_code,404)
        self.assertEqual(other.get('/api/models',base_url=ORIGIN).json['models'],[])
        self.assertEqual(self.owner.get(link.path+'context.json',base_url=ORIGIN).json['projectId'],'120')
        self.assertEqual(self.owner.get(items[0]['qrUrl'],base_url=ORIGIN).mimetype,'image/svg+xml')
        self.assertEqual(self.owner.post(api+'/shares',base_url=ORIGIN,json={'days':2}).status_code,403)
        self.time+=8*DAY
        self.worker.cleanup()
        self.assertEqual(self.guest.get(link.path+'context.json',base_url='https://share.example').status_code,403)
        self.assertTrue(self.storage.files)
        new=self.owner.post(api+'/shares',base_url=ORIGIN,headers={'Origin':ORIGIN},json={'days':30,'qr':True}).json
        self.assertNotEqual(new['url'],items[0]['url'])
        self.assertEqual(new['expiresAt'],self.owner.get('/api/models',base_url=ORIGIN).json['models'][0]['expiresAt'])
        self.time+=22*DAY
        self.assertEqual(self.owner.get(link.path+'context.json',base_url=ORIGIN).status_code,410)
        self.worker.cleanup()
        self.assertEqual(self.storage.files,{})
        self.assertEqual(self.owner.get('/api/models',base_url=ORIGIN).json['models'][0]['status'],'expired')
        self.assertNotEqual(self.upload()['model']['id'],model)

    def test_copied_share_opens_on_independent_reader_without_catalog(self):
        model = self.upload()['model']['id']
        self.worker.process_one()
        shares = f'/api/models/{model}/shares'
        first = self.owner.get(shares,base_url=ORIGIN).json['shares'][0]
        self.assertEqual(first['url'],self.owner.get(shares,base_url=ORIGIN).json['shares'][0]['url'])
        second = self.owner.post(shares,base_url=ORIGIN,headers={'Origin':ORIGIN},
                                 json={'days':12}).json
        proof = ShareGrants(load_share_key(self.catalog.root/'share.key'))
        reader = create_public_app(self.storage,proof,ROOT/'web',clock=lambda:self.time)
        host = 'https://share.example'
        for entry in (first,second):
            visitor = reader.test_client()
            link = urlsplit(entry['url'])
            self.assertEqual(visitor.get(link.path,base_url=host).status_code,403)
            self.assertEqual(visitor.get(link.path+'?'+link.query,base_url=host).status_code,303)
            with visitor.get(link.path,base_url=host) as page:
                self.assertEqual(page.status_code,200)
            ctx = visitor.get(link.path+'context.json',base_url=host).json
            self.assertEqual((ctx['title'],ctx['geometryUnit'],ctx['projectId']),('fixture.ifc',UNIT,None))
            self.assertEqual(visitor.get(link.path+'assets/model.frag',base_url=host).status_code,307)
        self.time += 8*DAY
        self.assertEqual(reader.test_client().get(first['url']).status_code,403)
        self.assertEqual(reader.test_client().get(second['url']).status_code,303)

    def test_prefix_and_cleanup_after_failed_upload(self):
        model=self.upload()['model']['id']
        def fail(mid,path):
            self.storage.files[mid,'partial']=b'part'
            raise ConnectionError()
        self.storage.upload_package=fail
        self.worker.process_one()
        self.assertEqual(self.catalog.model(model)['status'],'failed')
        self.assertEqual(list(self.catalog.jobs.iterdir()),[])
        self.assertEqual(self.catalog.shares(model),[])
        self.worker.cleanup()
        self.assertEqual(self.storage.files,{})
        self.storage.upload_package=MemoryStorage.upload_package.__get__(self.storage)
        model=self.upload()['model']['id']
        self.worker.process_one()
        nested=Client(mount(self.app,'/viewer-panel'),Response)
        nested.set_cookie('viewer_panel_lobby','one',domain='panel.example')
        self.assertEqual(nested.get('/viewer-panel',base_url=ORIGIN).status_code,308)
        link=nested.get(f'/viewer-panel/api/models/{model}/shares',base_url=ORIGIN).json['shares'][0]
        self.assertIn(f'/viewer-panel/p/{model}/?share=',link['url'])
        self.assertTrue(link['qrUrl'].startswith('/viewer-panel/api/models/'))

    @unittest.skipUnless(os.environ.get('VIEWER_PANEL_TEST_COS')=='1','uses private COS and the local Mac converter')
    def test_real_mac_to_private_cos_and_scoped_expiration(self):
        import requests
        self.storage=CosStorage.from_env()
        self.worker.storage=self.storage
        self.worker.convert=convert_ifc
        model=self.upload()['model']['id']
        self.addCleanup(self.storage.delete_package,model)
        self.worker.process_one()
        row=self.catalog.model(model)
        self.assertEqual(row['status'],'ready',row['error'])
        self.assertEqual(list(self.catalog.jobs.iterdir()),[])
        self.assertEqual(self.upload()['model']['id'],model)
        self.assertEqual(len(self.catalog.shares(model)),1)
        link=urlsplit(self.owner.get(f'/api/models/{model}/shares',base_url=ORIGIN).json['shares'][0]['url'])
        self.assertTrue(parse_qs(link.query)['share'])
        guest_host='https://share.example'
        self.guest=create_public_app(self.storage, ShareGrants(load_share_key(self.catalog.root/'share.key')),
                                     ROOT/'web', clock=lambda:self.time).test_client()
        self.assertEqual(self.guest.get(link.path+'?'+link.query,base_url=guest_host).status_code,303)
        base=link.path+'assets/'
        for path in ('manifest.json','model.frag','properties.json'):
            signed=self.guest.get(base+path,base_url=guest_host)
            self.assertEqual(signed.status_code,307)
            resp=requests.get(signed.location,timeout=25)
            self.assertEqual(resp.status_code,200)
            if path=='manifest.json':
                for origin in os.getenv('VIEWER_TEST_READ_ORIGINS','').split(','):
                    if origin:
                        probe=requests.get(signed.location,headers={'Origin':origin},timeout=25)
                        self.assertEqual(probe.status_code,200)
                        print(f"COS direct browser read {origin}: {probe.headers.get('Access-Control-Allow-Origin','missing')}")
                manifest=resp.json()
                self.assertEqual(manifest['profile'],'MAC_NATIVE_PREVIEW')
            else:
                import hashlib
                expected=next(r['checksum'] for r in manifest['artifacts'] if r['path']==path)
                self.assertEqual(hashlib.sha256(resp.content).hexdigest(),expected)
        self.time+=RETENTION
        self.worker.cleanup()
        self.assertEqual(self.catalog.model(model)['cleanup'],0)
        # A fresh authenticated COS GET proves each model object really expired.
        names=['manifest.json',*[r['path'] for r in manifest['artifacts']],
               *[r['path'] for r in manifest['localPreview']['properties']['shards']],'_inventory.json']
        for name in names:
            with self.assertRaises(Exception) as error:
                self.storage.client.head_object(Bucket=self.storage.bucket,Key=f'viewer-preview/panel/{model}/{name}')
            self.assertEqual(error.exception.get_status_code(),404)
