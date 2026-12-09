import sys
import tempfile
import unittest
from pathlib import Path

from werkzeug.middleware.dispatcher import DispatcherMiddleware
from werkzeug.test import Client
from werkzeug.wrappers import Response

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from public_share import ShareGrants, create_public_app, load_share_key


class PublicShareTests(unittest.TestCase):
    def setUp(self):
        self.root = tempfile.TemporaryDirectory()
        self.addCleanup(self.root.cleanup)
        self.assets = Path(self.root.name)
        (self.assets / 'index.html').write_text('<title>shared viewer</title>')
        (self.assets / 'panel-viewer.mjs').write_text('export {}')
        self.now = 1000
        self.model = '1' * 32
        self.other = '2' * 32
        self.grants = ShareGrants(b'mock-signing-key-for-test-only-32bytes')
        self.unit = dict(evidence='CONVERTER_GEOMETRY_FRAME', symbol='m',
                         metersPerUnit=1, fragmentSha256='f'*64)
        self.share = self.grants.issue(self.model, '厂房-MEP.ifc', self.unit, 5100, 2700, 'nonce1')
        self.signed = []
        class ReadOnlyStorage:
            def signed_get(_, model_id, name, until, *, method):
                self.signed.append((model_id, name, until, method))
                return 'https://cos.example.test/read-only-object'
        self.app = create_public_app(ReadOnlyStorage(), self.grants, self.assets,
                                     secure=True, clock=lambda: self.now)
        # The public process has only these objects. No Mac, account API or SQLite.
        self.client = Client(DispatcherMiddleware(Response(status=404), {'/panel': self.app}), Response)
        self.base = 'https://example.test'
        self.path = '/panel/p/' + self.model + '/'

    def get(self, path, **kwargs):
        return self.client.get(path, base_url=self.base, **kwargs)

    def test_guest_exchange_scoped_cookie_context_and_cos_redirect(self):
        self.assertEqual(self.get(self.path).status_code, 403)
        self.assertEqual(self.get(self.path+'context.json').status_code, 403)
        reply = self.get(self.path, query_string={'share': self.share})
        self.assertEqual((reply.status_code,reply.location),(303,self.path))
        cookie = reply.headers['Set-Cookie']
        self.assertIn('Path='+self.path,cookie)
        self.assertIn('HttpOnly',cookie)
        self.assertIn('Secure',cookie)
        self.assertIn('Max-Age=1700',cookie)
        with self.get(reply.location) as page:
            self.assertEqual(page.data, b'<title>shared viewer</title>')
        context = self.get(self.path+'context.json').get_json()
        self.assertEqual(context['title'],'厂房-MEP.ifc')
        self.assertIsNone(context['projectId'])
        self.assertEqual((context['expiresAtUnix'],context['serverNowUnix']),(2700,1000))
        self.assertEqual(context['geometryUnit'],self.unit)
        for name, verb in [('model.frag','GET'),('properties/component-912.json','HEAD')]:
            res = self.client.open(self.path+'assets/'+name,method=verb,base_url=self.base)
            self.assertEqual(res.status_code,307)
            self.assertEqual(res.location,'https://cos.example.test/read-only-object')
            self.assertEqual(self.signed[-1],(self.model,name,2700,verb))
        for bad in ['_inventory.json','source.ifc','../private','%2e%2e%2fprivate']:
            self.assertEqual(self.get(self.path+'assets/'+bad).status_code,404)
        self.assertEqual(len(self.signed),2)
        self.assertEqual(self.get('/panel/api/session').status_code,404)
        self.assertEqual(self.client.post('/panel/api/models',base_url=self.base).status_code,404)
        with self.get('/panel/viewer-static/panel-viewer.mjs') as script:
            self.assertEqual(script.data,b'export {}')

    def test_bound_to_model_signature_deadline_and_key(self):
        info = self.grants.verify(self.share,self.model,self.now)
        self.assertEqual((info['nonce'],info['modelExpiresAtUnix']),('nonce1',5100))
        self.assertEqual(self.share,self.grants.issue(self.model,'厂房-MEP.ifc',self.unit,5100,2700,'nonce1'))
        self.assertNotEqual(self.share,self.grants.issue(self.model,'厂房-MEP.ifc',self.unit,5100,2700,'nonce2'))
        self.assertIsNone(self.grants.verify(self.share,self.other,self.now))
        self.assertIsNone(self.grants.verify(self.share,self.model,2700))
        self.assertIsNotNone(self.grants.verify(self.share,self.model,2699))
        other_key = ShareGrants(b'another-key-only-for-regression-tests')
        self.assertIsNone(other_key.verify(self.share,self.model,self.now))
        body, signature = self.share.rsplit('.',1)
        damaged = body+'.'+('A' if signature[0]!='A' else 'B')+signature[1:]
        self.assertIsNone(self.grants.verify(self.share+'=',self.model,self.now))
        self.assertEqual(self.get(self.path,query_string={'share':damaged}).status_code,403)
        self.assertEqual(self.get('/panel/p/'+self.other+'/',query_string={'share':self.share}).status_code,403)
        self.get(self.path,query_string={'share':self.share})
        self.now = 2700
        for suffix in ('','context.json','assets/model.frag'):
            self.assertEqual(self.get(self.path+suffix).status_code,403)
        self.assertEqual(self.signed,[])

    def test_signing_key_file(self):
        f = self.assets/'secret'
        f.write_bytes(b'a'*32)
        f.chmod(0o600)
        self.assertEqual(load_share_key(f),b'a'*32)
        f.chmod(0o644)
        with self.assertRaises(ValueError):
            load_share_key(f)
