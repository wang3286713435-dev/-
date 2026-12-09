#!/usr/bin/env python3
"""Isolated candidate: fixed local model catalog + loopback team API only."""
import argparse
from functools import partial
import http.client
import hashlib,json
from http.server import BaseHTTPRequestHandler
import importlib.util
from pathlib import Path
import re
from urllib.parse import urlsplit

base=Path(__file__).with_name('serve-federation-preview.py')
spec=importlib.util.spec_from_file_location('viewer_federation_candidate_base',base)
module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
allowed=re.compile(r'/api/collaboration/(auth/password-login|viewer-review-candidate/health|projects/(503|504)(:enter|/viewer-records(?::authorize|/[A-Za-z0-9-]+(?::restore|/image)?)?|/viewer-resources:(authorize|capabilities)))')
UPSTREAM_PORT=18766
JSON_REQUEST_LIMIT=16*1024*1024
PNG_REQUEST_LIMIT=4*1024*1024
RESPONSE_LIMIT=96*1024*1024

class Handler(module.FederationPreviewHandler):
 def end_headers(self):
  sensitive=getattr(self,'_business_resource',False) or self.api()
  self.send_header('Cache-Control','no-store' if sensitive else 'no-cache')
  if sensitive:self.send_header('Vary','X-Collaboration-Session')
  self.send_header('X-Content-Type-Options','nosniff');self.send_header('Referrer-Policy','no-referrer')
  BaseHTTPRequestHandler.end_headers(self)
 def business_resource(self):
  try:path=module.route_path(self.path)
  except (ValueError,UnicodeError):self.send_error(404);return False,None
  return path=='/assets/federation.json' or path.startswith('/models/'),path
 def authorize_resource(self,path):
  token=self.headers.get('X-Collaboration-Session','')
  if not token or len(token)>4096:self.send_error(401,'Project workspace session required');return False
  if path=='/assets/federation.json':expected=(hashlib.sha256(self.state['catalogBytes']).hexdigest(),len(self.state['catalogBytes']))
  else:
   asset=self.state['routes'].get(path)
   if asset is None:self.send_error(404);return False
   expected=(asset['checksum'],asset['sizeBytes'])
  connection=http.client.HTTPConnection('127.0.0.1',UPSTREAM_PORT,timeout=15)
  try:
   content=json.dumps({'path':path,'method':self.command},separators=(',',':')).encode()
   connection.request('POST','/api/collaboration/projects/503/viewer-resources:authorize',content,{'Content-Type':'application/json','X-Collaboration-Session':token})
   response=connection.getresponse();body=response.read(32769)
   if response.status!=200:self.send_error(response.status if response.status in [401,403,404] else 502,'Project resource access denied');return False
   if len(body)>32768:raise ValueError('Authorization response budget exceeded')
   value=json.loads(body);data=value.get('data',{})
   if value.get('code')!='OK' or data.get('projectId')!='503' or data.get('path')!=path or data.get('method')!=self.command or (data.get('sha256'),data.get('sizeBytes'))!=expected:raise ValueError('Fixed resource binding mismatch')
   return True
  except (ValueError,OSError,http.client.HTTPException,KeyError,TypeError):self.send_error(502,'Project resource verification unavailable');return False
  finally:connection.close()
 def serve_controlled_asset(self,head=False):
  protected,path=self.business_resource();self._business_resource=protected
  if path is None:return
  if protected and not self.authorize_resource(path):return
  self.serve_asset(head=head)
 def api(self):return urlsplit(self.path).path.startswith('/api/collaboration/')
 def proxy(self):
  if not allowed.fullmatch(urlsplit(self.path).path):self.send_error(404);return
  try:
   length=int(self.headers.get('Content-Length','0'))
   limit=PNG_REQUEST_LIMIT if self.headers.get('Content-Type','').split(';')[0].strip().lower()=='image/png' else JSON_REQUEST_LIMIT
   if length<0 or length>limit:self.send_error(413);return
   body=self.rfile.read(length) if length else None
   headers={key:self.headers[key] for key in ['Content-Type','Cookie','X-Collaboration-Session','If-Match','Idempotency-Key'] if self.headers.get(key)}
   connection=http.client.HTTPConnection('127.0.0.1',UPSTREAM_PORT,timeout=30)
   try:
    connection.request(self.command,self.path,body,headers);response=connection.getresponse();content=response.read(RESPONSE_LIMIT+1)
    if len(content)>RESPONSE_LIMIT:self.send_error(502,'Candidate response exceeds explicit budget');return
    self.send_response(response.status)
    for key,value in response.getheaders():
     if key.lower() in ['content-type','set-cookie']:self.send_header(key,value)
    self.send_header('Content-Length',str(len(content)));self.send_header('Cache-Control','no-store');self.end_headers()
    if self.command!='HEAD':self.wfile.write(content)
   finally:connection.close()
  except (ValueError,OSError,http.client.HTTPException):self.send_error(502,'Candidate team service unavailable')
 def do_GET(self):self.proxy() if self.api() else self.serve_controlled_asset()
 def do_HEAD(self):self.proxy() if self.api() else self.serve_controlled_asset(head=True)
 def do_POST(self):self.proxy() if self.api() else self.deny_write()
 do_PUT=do_POST
 do_PATCH=do_POST
 do_DELETE=do_POST
if __name__=='__main__':
 parser=argparse.ArgumentParser();parser.add_argument('--dist',type=Path,required=True);parser.add_argument('--config',type=Path,required=True);parser.add_argument('--bind',default='127.0.0.1');parser.add_argument('--port',type=int,default=15476);args=parser.parse_args()
 server=module.create_server(args.dist,args.config,bind=args.bind,port=args.port);server.RequestHandlerClass=partial(Handler,state=server.preview_state)
 with server:
  print(f'Independent Viewer candidate listening on {args.bind}:{args.port}',flush=True)
  server.serve_forever()
