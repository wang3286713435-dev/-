"""Real loopback HTTP fixtures for candidate business-resource authorization."""
from functools import partial
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from pathlib import Path
import hashlib,http.client,importlib.util,json,tempfile,threading,unittest
from unittest.mock import patch
spec=importlib.util.spec_from_file_location('resource_gate_candidate',Path(__file__).with_name('serve-review-candidate.py'))
candidate=importlib.util.module_from_spec(spec);spec.loader.exec_module(candidate)
GEOMETRY='/models/A/assets/model.frag';PROPERTIES='/models/A/assets/properties/component-1.json';CATALOG='/assets/federation.json'
class Authority(BaseHTTPRequestHandler):
 def log_message(self,*args):pass
 def do_POST(self):
  body=json.loads(self.rfile.read(int(self.headers.get('Content-Length','0'))));token=self.headers.get('X-Collaboration-Session');self.server.requests.append(body)
  route=self.server.routes.get(body.get('path'));status=200
  if token in [None,'fixture-expired','fixture-revoked']:status=401
  elif token=='fixture-other-project':status=403
  elif route is None:status=404
  elif body['path']==PROPERTIES and token=='fixture-model-only':status=403
  if status==200:
   data={'projectId':'503','path':body['path'],'method':body['method'],'requiredAction':'VIEW_COMPONENT_PROPERTIES' if body['path']==PROPERTIES else 'VIEW_MODEL','bindingDigest':'a'*64,'sha256':route[0],'sizeBytes':route[1],'expiresAt':'2030-01-01T00:00:00Z'}
   if self.server.mismatch:data['sha256']='0'*64
   content=json.dumps({'code':'OK','data':data}).encode()
  else:content=json.dumps({'code':'DENIED','data':None}).encode()
  self.send_response(status);self.send_header('Content-Type','application/json');self.send_header('Content-Length',str(len(content)));self.end_headers();self.wfile.write(content)
class Quiet(candidate.Handler):
 def log_message(self,*args):pass
class ResourceGateTests(unittest.TestCase):
 def start(self,handler):
  server=ThreadingHTTPServer(('127.0.0.1',0),handler);thread=threading.Thread(target=lambda:server.serve_forever(poll_interval=.01),daemon=True);thread.start()
  self.addCleanup(lambda:(server.shutdown(),server.server_close(),thread.join(1)));return server
 def setUp(self):
  temp=tempfile.TemporaryDirectory();self.addCleanup(temp.cleanup);root=Path(temp.name).resolve();self.content=b'real local resource fixture';file=root/'model.frag';file.write_bytes(self.content)
  asset=candidate.module.file_snapshot(file);catalog=b'{"fixture":"catalog"}';self.state={'catalogBytes':catalog,'routes':{GEOMETRY:asset,PROPERTIES:asset,'/fragments-worker.mjs':asset}}
  self.authority=self.start(Authority);self.authority.requests=[];self.authority.mismatch=False;self.authority.routes={GEOMETRY:(asset['checksum'],len(self.content)),PROPERTIES:(asset['checksum'],len(self.content)),CATALOG:(hashlib.sha256(catalog).hexdigest(),len(catalog))}
  active=patch.object(candidate,'UPSTREAM_PORT',self.authority.server_port);active.start();self.addCleanup(active.stop);self.server=self.start(partial(Quiet,state=self.state))
 def request(self,path,method='GET',token=None):
  connection=http.client.HTTPConnection('127.0.0.1',self.server.server_port,timeout=3)
  try:
   connection.request(method,path,headers={} if token is None else {'X-Collaboration-Session':token});response=connection.getresponse();return response.status,response.read(),response.getheader('Cache-Control')
  finally:connection.close()
 def test_anonymous_business_catalog_geometry_and_properties_get_head_denied(self):
  for path in [CATALOG,GEOMETRY,PROPERTIES]:
   for method in ['GET','HEAD']:self.assertIn(self.request(path,method)[0],[401,403])
 def test_valid_member_rechecked_for_each_get_and_head_and_no_store(self):
  for method in ['GET','HEAD']:
   status,body,cache=self.request(GEOMETRY,method,'fixture-valid');self.assertEqual(status,200);self.assertEqual(body,self.content if method=='GET' else b'');self.assertIn('no-store',cache)
  self.assertEqual([value['method'] for value in self.authority.requests],['GET','HEAD'])
 def test_model_read_does_not_imply_property_permission(self):
  self.assertEqual(self.request(GEOMETRY,token='fixture-model-only')[0],200)
  self.assertEqual(self.request(PROPERTIES,token='fixture-model-only')[0],403)
 def test_revoked_expired_or_other_project_are_denied_without_bytes(self):
  for token in ['fixture-expired','fixture-revoked','fixture-other-project']:
   for method in ['GET','HEAD']:self.assertIn(self.request(GEOMETRY,method,token)[0],[401,403,404])
 def test_authority_hash_mismatch_cannot_release_local_file(self):
  self.authority.mismatch=True;status,body,_=self.request(GEOMETRY,token='fixture-valid');self.assertNotEqual(status,200);self.assertNotEqual(body,self.content)
 def test_common_worker_runtime_stays_public(self):self.assertEqual(self.request('/fragments-worker.mjs')[0],200)
if __name__=='__main__':unittest.main()
