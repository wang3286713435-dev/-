"""Isolated tests: tiny loopback fixtures, never real models or platform writes."""
import importlib.util
import json
import gzip
from pathlib import Path
import tempfile
import subprocess
import threading
import unittest
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MODULE_PATH=Path(__file__).with_name('serve-temporary-share.py')
spec=importlib.util.spec_from_file_location('temporary_share',MODULE_PATH)
share=importlib.util.module_from_spec(spec)
spec.loader.exec_module(share)

class TemporaryShareTests(unittest.TestCase):
    def setUp(self):
        self.directory=tempfile.TemporaryDirectory()
        self.config=Path(self.directory.name)/'share.json'
        self.token='0123456789abcdefghijklmnopqrstuvwxyzABCDEFG'
        self.config.write_text(json.dumps({'token':self.token,'expiresAtUnix':2000}))
        self.config.chmod(0o600)
        self.now=1000
        self.upstream_requests=[]
        requests=self.upstream_requests
        class Origin(BaseHTTPRequestHandler):
            def log_message(self,*args):pass
            def serve(self,head=False):
                requests.append({'method':self.command,'path':self.path,'headers':dict(self.headers)})
                body=(b'{"components":['+b'"repeated-component",'*500+b'"last"]}') if self.path.split('?')[0]=='/assets/transfer.json' else b'<!doctype html><html><head><script type="module" src="/assets/viewer.js"></script></head><body>Viewer</body></html>' if self.path.split('?')[0] in ('/','/index.html') else b'\x00fragments\xff';self.send_response(200)
                self.send_header('Content-Type','text/html; charset=utf-8' if self.path.split('?')[0] in ('/','/index.html') else 'application/vnd.zhuoyu.bim.fragments')
                self.send_header('Content-Length',str(len(body)));self.send_header('Cache-Control','public, max-age=9999')
                self.send_header('Set-Cookie','upstream-session=must-not-leak')
                self.end_headers()
                if not head:self.wfile.write(body)
            def do_GET(self):self.serve()
            def do_HEAD(self):self.serve(True)
        self.origin=ThreadingHTTPServer(('127.0.0.1',0),Origin)
        self.origin_thread=threading.Thread(target=self.origin.serve_forever,daemon=True);self.origin_thread.start()
        self.server=share.create_server(self.config,port=0,clock=lambda:self.now,upstream_port=self.origin.server_address[1])
        self.thread=threading.Thread(target=self.server.serve_forever,daemon=True)
        self.thread.start()
    def tearDown(self):
        self.server.shutdown();self.server.server_close();self.thread.join();self.origin.shutdown();self.origin.server_close();self.origin_thread.join();self.directory.cleanup()
    def request(self,path='/',method='GET',headers=None):
        connection=HTTPConnection(*self.server.server_address,timeout=3)
        connection.request(method,path,headers=headers or {})
        response=connection.getresponse();body=response.read();result=(response.status,dict(response.getheaders()),body)
        connection.close();return result
    def cookie(self):
        return self.request('/?share='+self.token)[1]['Set-Cookie'].split(';',1)[0]
    def test_authorized_html_contains_only_non_secret_server_validity_metadata(self):
        cookie=self.cookie()
        status,headers,body=self.request('/?v=0.3.5',headers={'Cookie':cookie})
        self.assertEqual(status,200)
        self.assertIn(b'<meta name="zhuoyu-viewer-access-expires-at" content="2000">',body)
        self.assertIn(b'<meta name="zhuoyu-viewer-server-now" content="1000">',body)
        self.assertNotIn(self.token.encode(),body)
        self.assertNotIn(self.server.share_state['cookie'].encode(),body)
        self.assertEqual(headers['Cache-Control'],'no-store')
        self.assertEqual(self.request('/')[0],403)
        self.now=2000
        self.assertEqual(self.request('/',headers={'Cookie':cookie})[0],410)

    def write_redirects(self,routes=None,**overrides):
        host='cos-datahub-1410265976.cos.ap-guangzhou.myqcloud.com'
        signature='q-sign-algorithm=sha1&q-ak=AKID'+'A'*24+'&q-sign-time=1000%3B2000&q-key-time=1000%3B2000&q-header-list=host&q-url-param-list=&q-signature='+'a'*40
        url='https://'+host+'/viewer-preview/test-private-prefix/models/A/assets/model.frag?'+signature
        value={'schemaVersion':'temporary-viewer-cos-redirects/1','host':host,'expiresAtUnix':2000,
               'routes':routes if routes is not None else {'/models/A/assets/model.frag':url},**overrides}
        path=Path(self.directory.name)/'redirects.json';path.write_text(json.dumps(value));path.chmod(0o600)
        return path,url,value

    def restart_with_redirects(self,path):
        self.server.shutdown();self.server.server_close();self.thread.join()
        self.server=share.create_server(self.config,port=0,clock=lambda:self.now,upstream_port=self.origin.server_address[1],redirects_path=path)
        self.thread=threading.Thread(target=self.server.serve_forever,daemon=True);self.thread.start()

    def test_private_cos_get_redirect_is_authorized_without_body_secrets_and_head_stays_local(self):
        path,url,_=self.write_redirects();self.restart_with_redirects(path)
        status,headers,body=self.request('/models/A/assets/model.frag')
        self.assertEqual(status,403);self.assertNotIn('Location',headers);self.assertNotIn(b'q-signature',body)
        cookie=self.cookie()
        status,headers,body=self.request('/models/A/assets/model.frag',headers={'Cookie':cookie,'Authorization':'must-not-forward'})
        self.assertEqual(status,307);self.assertEqual(headers['Location'],url);self.assertEqual(body,b'')
        self.assertEqual(headers['Cache-Control'],'no-store');self.assertEqual(headers['Referrer-Policy'],'no-referrer')
        self.assertNotIn('Set-Cookie',headers);self.assertEqual(self.upstream_requests,[],'the gateway returns a Location without fetching COS or forwarding the browser cookie')
        status,headers,body=self.request('/models/A/assets/model.frag',method='HEAD',headers={'Cookie':cookie})
        self.assertEqual(status,200);self.assertNotIn('Location',headers);self.assertEqual(body,b'');self.assertEqual(self.upstream_requests[-1]['method'],'HEAD')
        self.now=2000
        status,headers,body=self.request('/models/A/assets/model.frag',headers={'Cookie':cookie})
        self.assertEqual(status,410);self.assertNotIn('Location',headers);self.assertNotIn(b'q-signature',body)

    def test_standard_cos_cache_has_one_bound_host_and_rejects_mixed_targets(self):
        path,url,value=self.write_redirects()
        original=value['host'];host='zhuoyu-viewer-preview-1410265976.cos.ap-guangzhou.myqcloud.com'
        value['host']=host;value['routes']['/models/A/assets/model.frag']=url.replace(original,host)
        path.write_text(json.dumps(value))
        self.assertEqual(share.load_redirects(path,share.load_configuration(self.config)),value['routes'])
        value['routes']['/models/A/assets/model.frag']=url
        path.write_text(json.dumps(value))
        with self.assertRaises(ValueError):share.load_redirects(path,share.load_configuration(self.config))
        value['host']='unapproved.example.com'
        value['routes']['/models/A/assets/model.frag']=url.replace(original,value['host'])
        path.write_text(json.dumps(value))
        with self.assertRaises(ValueError):share.load_redirects(path,share.load_configuration(self.config))

    def test_entry_requires_capability_and_cleans_it_from_browser_url(self):
        self.assertEqual(self.request()[0],403)
        status,headers,body=self.request('/?share='+self.token+'&v=0.3.4')
        self.assertEqual(status,303)
        self.assertEqual(headers['Location'],'/?v=0.3.4')
        self.assertIn('HttpOnly',headers['Set-Cookie']);self.assertIn('Secure',headers['Set-Cookie'])
        self.assertIn('SameSite=Lax',headers['Set-Cookie']);self.assertIn('Path=/',headers['Set-Cookie'])
        self.assertNotIn(self.token,headers['Set-Cookie'])
        self.assertEqual(headers['Cache-Control'],'no-store')
        self.assertEqual(headers['Referrer-Policy'],'no-referrer')
        self.assertEqual(body,b'')

    def test_expired_cos_signature_falls_back_without_shortening_the_share(self):
        path,url,value=self.write_redirects()
        value['routes']['/models/A/assets/model.frag']=url.replace('1000%3B2000','1000%3B1800')
        path.write_text(json.dumps(value));self.restart_with_redirects(path)
        cookie=self.cookie();self.now=1900
        status,headers,body=self.request('/models/A/assets/model.frag',headers={'Cookie':cookie})
        self.assertEqual(status,200);self.assertNotIn('Location',headers)
        self.assertEqual(body,b'\x00fragments\xff')

    def test_cookie_reads_fixed_origin_bytes_without_forwarding_secrets_or_cache(self):
        cookie=self.cookie()
        status,headers,body=self.request('/models/A/assets/model.frag?cache=1',headers={'Cookie':cookie,'Authorization':'must-not-forward'})
        self.assertEqual(status,200);self.assertEqual(body,b'\x00fragments\xff')
        self.assertEqual(headers['Content-Type'],'application/vnd.zhuoyu.bim.fragments')
        self.assertEqual(int(headers['Content-Length']),len(body));self.assertEqual(headers['Cache-Control'],'no-store')
        self.assertNotIn('Set-Cookie',headers)
        request=self.upstream_requests[-1]
        self.assertEqual(request['path'],'/models/A/assets/model.frag?cache=1')
        self.assertNotIn('Cookie',request['headers']);self.assertNotIn('Authorization',request['headers'])

    def test_large_viewer_assets_use_negotiated_lossless_transfer_compression(self):
        cookie=self.cookie();path='/assets/transfer.json'
        status,headers,original=self.request(path,headers={'Cookie':cookie})
        self.assertEqual(status,200)
        status,headers,compressed=self.request(path,headers={'Cookie':cookie,'Accept-Encoding':'br, gzip;q=0.8'})
        self.assertEqual(status,200);self.assertEqual(headers.get('Content-Encoding'),'gzip')
        self.assertEqual(gzip.decompress(compressed),original)
        self.assertLess(len(compressed),len(original)//3)
        self.assertIn('Accept-Encoding',headers.get('Vary',''))
        self.assertEqual(headers['Cache-Control'],'no-store')
        self.assertEqual(self.request(path,headers={'Accept-Encoding':'gzip'})[0],403)

    def test_compression_respects_identity_range_head_and_expiry(self):
        cookie=self.cookie();path='/assets/transfer.json'
        for encoding in ['identity','gzip;q=0, *;q=1','gzip;q=invalid','gzip;q=2']:
            status,headers,body=self.request(path,headers={'Cookie':cookie,'Accept-Encoding':encoding})
            self.assertEqual(status,200);self.assertNotIn('Content-Encoding',headers)
            self.assertTrue(body.startswith(b'{'))
        status,headers,body=self.request(path,headers={'Cookie':cookie,'Accept-Encoding':'gzip','Range':'bytes=0-10'})
        self.assertEqual(status,200);self.assertNotIn('Content-Encoding',headers)
        status,headers,body=self.request(path,method='HEAD',headers={'Cookie':cookie,'Accept-Encoding':'gzip'})
        self.assertEqual(status,200);self.assertEqual(body,b'');self.assertEqual(headers.get('Content-Encoding'),'gzip')
        self.assertNotIn('Content-Length',headers,'Do not advertise decoded length for a compressed representation')
        self.now=2000
        self.assertEqual(self.request(path,headers={'Cookie':cookie,'Accept-Encoding':'gzip'})[0],410)

    def test_wrong_duplicate_and_non_ascii_capabilities_are_rejected_without_origin_reads(self):
        for suffix in ['wrong', '%E4%B8%AD', self.token+'&share='+self.token, '']:
            self.assertEqual(self.request('/?share='+suffix)[0],403)
        self.assertEqual(self.request('/',headers={'Cookie':share.COOKIE+'=wrong'})[0],403)
        self.assertEqual(self.request('/',headers={'Cookie':share.COOKIE+'="é"'})[0],403)
        self.assertEqual(self.upstream_requests,[])

    def test_deadline_revokes_existing_cookie_and_new_entries(self):
        cookie=self.cookie();self.now=2000
        for path in ['/', '/assets/federation.json', '/models/A/assets/model.frag', '/?share='+self.token]:
            self.assertEqual(self.request(path,headers={'Cookie':cookie})[0],410)
        self.assertEqual(self.upstream_requests,[])

    def test_route_restrictions_block_local_files_apis_traversal_and_arbitrary_targets(self):
        cookie=self.cookie()
        for path in ['/api', '/admin', '/.git/config', '/Users/vc/private.txt', '/models/A/assets/model.ifc',
                     '/assets/a.ifc', '/assets/../model.frag', '/assets/%2e%2e/x.js', '/models/A/assets/%252e%252e/x.json',
                     '/assets/a%2fb.js', '/assets/a\\b.js', '//example.com/assets/a.js',
                     'http://127.0.0.1:9999/assets/a.js', '/models/A/assets/properties/component-0.json']:
            self.assertEqual(self.request(path,headers={'Cookie':cookie})[0],404,path)
        self.assertEqual(self.request('/models/A/assets/model.frag?share='+self.token)[0],403)
        self.assertEqual(self.upstream_requests,[])

    def test_head_keeps_origin_metadata_and_range_is_not_fabricated(self):
        cookie=self.cookie()
        status,headers,body=self.request('/models/A/assets/model.frag',method='HEAD',headers={'Cookie':cookie})
        self.assertEqual(status,200);self.assertEqual(body,b'');self.assertEqual(headers['Content-Length'],'11')
        self.assertEqual(self.upstream_requests[-1]['method'],'HEAD')
        status,headers,body=self.request('/models/A/assets/model.frag',headers={'Cookie':cookie,'Range':'bytes=1-3','If-Range':'an-etag'})
        self.assertEqual(status,200,'an origin that ignores Range must remain a complete 200 response')
        self.assertEqual(body,b'\x00fragments\xff');self.assertNotIn('Content-Range',headers)
        self.assertEqual(self.upstream_requests[-1]['headers']['Range'],'bytes=1-3')
        self.assertEqual(self.upstream_requests[-1]['headers']['If-Range'],'an-etag')

    def test_writes_are_denied_and_insecure_configuration_cannot_be_served(self):
        cookie=self.cookie()
        for method in ['POST','PUT','DELETE','PATCH','CONNECT','TRACE','OPTIONS']:
            self.assertEqual(self.request('/',method=method,headers={'Cookie':cookie})[0],405,method)
        self.assertEqual(self.upstream_requests,[])
        self.config.chmod(0o644)
        with self.assertRaises(ValueError):share.load_configuration(self.config)
        with self.assertRaises(ValueError):share.create_server(self.config,bind='0.0.0.0',port=0)

    def test_origin_failure_returns_a_generic_error_without_credentials(self):
        cookie=self.cookie();self.origin.shutdown();self.origin.server_close()
        status,headers,body=self.request('/',headers={'Cookie':cookie})
        self.assertEqual(status,502);self.assertEqual(headers['Cache-Control'],'no-store')
        self.assertNotIn(self.token.encode(),body);self.assertNotIn(cookie.encode(),body)

    def test_configuration_requires_a_strong_external_owner_only_capability(self):
        self.config.write_text(json.dumps({'token':'short','expiresAtUnix':2000}))
        with self.assertRaises(ValueError):share.load_configuration(self.config)
        self.config.write_text(json.dumps({'token':self.token,'expiresAtUnix':True}))
        with self.assertRaises(ValueError):share.load_configuration(self.config)
        link=Path(self.directory.name)/'linked.json';link.symlink_to(self.config)
        with self.assertRaises(ValueError):share.load_configuration(link)
        with self.assertRaises(ValueError):share.load_configuration(Path(__file__).parent/'pretend-share.json')

    def test_only_html_is_bootstrapped_and_head_reports_the_transformed_length(self):
        cookie=self.cookie()
        status,headers,body=self.request('/',headers={'Cookie':cookie})
        self.assertEqual(status,200)
        self.assertIn(b'<script src="/share-bootstrap.js"></script>',body)
        self.assertLess(body.index(b'/share-bootstrap.js'),body.index(b'type="module"'))
        self.assertEqual(int(headers['Content-Length']),len(body))
        status,head_headers,head_body=self.request('/index.html',method='HEAD',headers={'Cookie':cookie})
        self.assertEqual(status,200);self.assertEqual(head_body,b'')
        self.assertEqual(int(head_headers['Content-Length']),len(body))
        self.assertEqual(self.request('/share-bootstrap.js')[0],403)
        status,script_headers,script=self.request('/share-bootstrap.js',headers={'Cookie':cookie})
        self.assertEqual(status,200);self.assertIn('javascript',script_headers['Content-Type'])
        self.assertNotIn(self.token.encode(),script)
        self.now=2000;self.assertEqual(self.request('/share-bootstrap.js',headers={'Cookie':cookie})[0],410)

    def test_bootstrap_preserves_fetch_inputs_and_only_adds_cookie_to_admitted_same_origin_routes(self):
        code=r"""
const assert=require('node:assert/strict'),vm=require('node:vm'),fs=require('node:fs');
const calls=[],location={origin:'https://viewer.example',href:'https://viewer.example/?v=1'};
const original=(input,init)=>{calls.push({input,init});const resolved=input instanceof Request?input:new URL(String(input),location.href);return Promise.resolve(new Request(resolved,init));};
const window={fetch:original,location};vm.runInNewContext(fs.readFileSync(0,'utf8'),{window,URL,Request});
(async()=>{
 const options={credentials:'omit',headers:{Authorization:'keep'},cache:'no-store'};
 for(const input of ['/assets/viewer.js',new URL('https://viewer.example/assets/federation.json')]){
  const request=await window.fetch(input,options);assert.equal(request.credentials,'same-origin');assert.equal(request.headers.get('Authorization'),'keep');assert.equal(calls.at(-1).input,input);assert.equal(options.credentials,'omit');
 }
 const input=new Request('https://viewer.example/models/A/assets/model.frag',{method:'POST',headers:{Authorization:'request-auth','X-Input':'retained'},body:'payload',credentials:'omit'});
 const request=await window.fetch(input,{cache:'no-store'});assert.equal(calls.at(-1).input,input);assert.equal(request.method,'POST');assert.equal(request.headers.get('Authorization'),'request-auth');assert.equal(await request.text(),'payload');
 const inherited=Object.create({method:'POST',headers:{'X-Inherited':'yes'},body:'inherited'});inherited.credentials='omit';
 const merged=await window.fetch('/assets/viewer.js',inherited);assert.equal(merged.method,'POST');assert.equal(merged.headers.get('X-Inherited'),'yes');
 const frozen=Object.freeze({credentials:'omit',headers:{'X-Frozen':'yes'}});const frozenResult=await window.fetch('/assets/viewer.js',frozen);assert.equal(frozenResult.credentials,'same-origin');assert.equal(frozenResult.headers.get('X-Frozen'),'yes');
 for(const url of ['https://elsewhere.example/assets/viewer.js','/api/admin','/assets/raw.ifc','/models/A/assets/../../api','/models/A/assets/properties/component-0.json']){
  const init={credentials:'omit',headers:{Authorization:'untouched'}};const response=await window.fetch(url,init);assert.equal(calls.at(-1).init,init);assert.equal(response.credentials,'omit');
 }
})().catch(error=>{console.error(error);process.exitCode=1;});
"""
        result=subprocess.run(['node','-e',code],input=share.BOOTSTRAP,capture_output=True,timeout=15)
        self.assertEqual(result.returncode,0,result.stderr.decode())

    def test_independent_path_cleans_entry_and_uses_a_distinct_cookie_and_scoped_assets(self):
        old_cookie=self.cookie()
        self.server.shutdown();self.server.server_close();self.thread.join()
        self.server=share.create_server(self.config,port=0,clock=lambda:self.now,upstream_port=self.origin.server_address[1],base_path='/p/new/',share_id='new')
        self.thread=threading.Thread(target=self.server.serve_forever,daemon=True);self.thread.start()
        status,headers,_=self.request('/p/new/?share='+self.token+'&v=0.3.8');self.assertEqual(status,303);self.assertEqual(headers['Location'],'/p/new/?v=0.3.8')
        cookie=headers['Set-Cookie'].split(';',1)[0];self.assertTrue(cookie.startswith('__Host-viewer-preview-new='));self.assertNotEqual(cookie.split('=',1)[1],old_cookie.split('=',1)[1])
        self.assertEqual(self.request('/p/new/',headers={'Cookie':old_cookie})[0],403)
        status,headers,body=self.request('/p/new/',headers={'Cookie':old_cookie+'; '+cookie});self.assertEqual(status,200)
        self.assertIn(b'src="/p/new/share-bootstrap.js"',body);self.assertIn(b'src="/p/new/assets/viewer.js"',body);self.assertNotIn(self.token.encode(),body)
        self.assertEqual(self.request('/p/new/models/A/assets/model.frag',headers={'Cookie':cookie})[0],200);self.assertEqual(self.upstream_requests[-1]['path'],'/models/A/assets/model.frag')
        for path in ['/','/models/A/assets/model.frag','/p/other/assets/viewer.js','/p/new/../assets/viewer.js','/p/new/%2e%2e/assets/viewer.js','/p/new//assets/viewer.js']:
            self.assertEqual(self.request(path,headers={'Cookie':cookie})[0],404,path)
        self.now=2000;self.assertEqual(self.request('/p/new/',headers={'Cookie':cookie})[0],410)

    def test_independent_path_rejects_ambiguous_namespace_and_keeps_cos_redirect_authorized(self):
        for base,sid in [('/p/other/','new'),('/p/new','new'),('//p/new/','new'),('/p/../','..'),('/p/new/extra/','new'),('/','new')]:
            with self.assertRaises(ValueError):share.create_server(self.config,port=0,base_path=base,share_id=sid)
        path,url,_=self.write_redirects();self.server.shutdown();self.server.server_close();self.thread.join()
        self.server=share.create_server(self.config,port=0,clock=lambda:self.now,upstream_port=self.origin.server_address[1],redirects_path=path,base_path='/p/new/',share_id='new')
        self.thread=threading.Thread(target=self.server.serve_forever,daemon=True);self.thread.start()
        self.assertEqual(self.request('/p/new/models/A/assets/model.frag')[0],403)
        cookie=self.request('/p/new/?share='+self.token)[1]['Set-Cookie'].split(';',1)[0]
        status,headers,_=self.request('/p/new/models/A/assets/model.frag',headers={'Cookie':cookie});self.assertEqual(status,307);self.assertEqual(headers['Location'],url)

    def test_prefixed_bootstrap_preserves_read_options_and_never_routes_other_shares_or_apis(self):
        code=r"""
const assert=require('node:assert/strict'),vm=require('node:vm'),fs=require('node:fs');
const calls=[],location={origin:'https://viewer.example',href:'https://viewer.example/p/new/?v=1'};
const original=(input,init)=>{calls.push({input,init});return Promise.resolve(new Request(input instanceof Request?input:new URL(String(input),location.href),init));};
const window={fetch:original,location};vm.runInNewContext(fs.readFileSync(0,'utf8'),{window,URL,Request});
(async()=>{
 const options=Object.freeze({credentials:'omit',cache:'no-store',headers:{'X-Proof':'kept'}});
 for(const input of ['/assets/federation.json','/p/new/assets/federation.json',new Request('https://viewer.example/models/A/assets/model.frag',{headers:{'X-Input':'kept'}})]){
  const request=await window.fetch(input,options);assert(request.url.startsWith('https://viewer.example/p/new/'));assert(!request.url.includes('/p/new/p/new/'));assert.equal(request.credentials,'same-origin');assert.equal(request.cache,'no-store');assert.equal(request.headers.get('X-Proof'),'kept');assert.equal(options.credentials,'omit');
 }
 for(const input of ['/p/other/assets/federation.json','/api/admin','https://other.example/assets/viewer.js']){
  await window.fetch(input,options);assert.equal(calls.at(-1).input,input);assert.equal(calls.at(-1).init,options);
 }
})().catch(error=>{console.error(error);process.exitCode=1;});
"""
        result=subprocess.run(['node','-e',code],input=share.bootstrap_script('/p/new/'),capture_output=True,timeout=15)
        self.assertEqual(result.returncode,0,result.stderr.decode())

if __name__=='__main__':unittest.main()
