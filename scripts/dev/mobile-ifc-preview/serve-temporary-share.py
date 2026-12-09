#!/usr/bin/env python3
"""Temporary HTTPS-tunnel gateway for the fixed read-only local BIM Viewer.

The tunnel must point only to this loopback gateway, never the unguarded origin.
An external owner-only JSON capability expires all sessions at the same deadline.
"""
from __future__ import annotations

import argparse
from functools import partial
import hashlib
import hmac
from http.client import HTTPConnection, HTTPException
from http.cookies import SimpleCookie, CookieError
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import math
import os
from pathlib import Path
import re
import stat
import time
import zlib
from urllib.parse import parse_qsl, urlencode, urlsplit

COOKIE='__Host-viewer-preview'
TOKEN=re.compile(r'[A-Za-z0-9_-]{32,256}')
STATIC_SUFFIXES=frozenset({'.js','.mjs','.css','.wasm','.png','.jpg','.jpeg','.svg','.ico','.webp','.avif','.woff','.woff2','.ttf','.otf','.json'})
MODEL=re.compile(r'/models/[-_A-Za-z0-9]{1,64}/assets/(?:manifest\.json|model\.frag|component-index\.json|relations\.json|model-metadata\.json|quality-report\.json|properties\.json|thumbnail\.png|preview\.png|properties/component-[1-9][0-9]{0,15}\.json)')
COS_HOSTS=frozenset({'cos-datahub-1410265976.cos.ap-guangzhou.myqcloud.com','zhuoyu-viewer-preview-1410265976.cos.ap-guangzhou.myqcloud.com'})
COS_FILES=r'(?:manifest\.json|model\.frag|component-index\.json|relations\.json|model-metadata\.json|properties\.json)'
COS_ROUTE=re.compile(r'/models/([-_A-Za-z0-9]{1,64})/assets/('+COS_FILES+r')')
COS_OBJECT=re.compile(r'/viewer-preview/[-_A-Za-z0-9]{1,128}/models/([-_A-Za-z0-9]{1,64})/assets/('+COS_FILES+r')')
COS_SIGNATURE_FIELDS=frozenset({'q-sign-algorithm','q-ak','q-sign-time','q-key-time','q-header-list','q-url-param-list','q-signature'})
COMPRESSIBLE_SUFFIXES=frozenset({'.json','.js','.mjs','.css','.wasm','.frag','.svg'})


def accepts_gzip(value):
    """An explicit gzip;q=0 overrides a wildcard; never guess client decoding."""
    qualities={}
    for entry in value.lower().split(','):
        parts=entry.strip().split(';');name=parts[0].strip();quality=1.0
        for parameter in parts[1:]:
            key,separator,raw=parameter.strip().partition('=')
            if key=='q':
                try:quality=float(raw) if separator else 0.0
                except ValueError:quality=0.0
        qualities[name]=quality if math.isfinite(quality) and 0<=quality<=1 else 0.0
    return qualities.get('gzip',qualities.get('*',0))>0

BOOTSTRAP=r'''/* Temporary share gateway only: no token or platform session in JS. */
(() => {
  const nativeFetch = window.fetch.bind(window);
  const allowed = path => {
    if (!path.startsWith('/') || path.includes('%') || path.includes('\\') || /[\u0000-\u001f\u007f]/.test(path)
        || (path !== '/' && path.slice(1).split('/').some(part => !part || part.startsWith('.')))) return false;
    if (['/', '/index.html', '/fragments-worker.mjs', '/share-bootstrap.js'].includes(path)) return true;
    if (path.startsWith('/assets/') && /\.(?:js|mjs|css|wasm|png|jpg|jpeg|svg|ico|webp|avif|woff|woff2|ttf|otf|json)$/i.test(path)
        && path.slice(1).split('/').every(part => /^[-_A-Za-z0-9.]+$/.test(part))) return true;
    return /^\/models\/[-_A-Za-z0-9]{1,64}\/assets\/(?:manifest\.json|model\.frag|component-index\.json|relations\.json|model-metadata\.json|quality-report\.json|properties\.json|thumbnail\.png|preview\.png|properties\/component-[1-9][0-9]{0,15}\.json)$/.test(path);
  };
  window.fetch = (input, init) => {
    try {
      const raw = input instanceof Request ? input.url : String(input);
      const target = new URL(raw, window.location.href);
      if (target.origin === window.location.origin && allowed(target.pathname)
          && (init == null || typeof init === 'object' || typeof init === 'function')) {
        const options = Object.create(init == null ? null : init);
        Object.defineProperty(options, 'credentials', { value: 'same-origin', enumerable: true });
        return nativeFetch(input, options);
      }
    } catch (_) { /* Preserve the native input validation for unsupported inputs. */ }
    return nativeFetch(input, init);
  };
})();
'''.encode('utf8')


def namespace(base_path='/',share_id=None):
    if base_path=='/' and share_id is None:return base_path,COOKIE
    if not isinstance(share_id,str) or not re.fullmatch(r'[-_A-Za-z0-9]{1,64}',share_id) or base_path!='/p/'+share_id+'/':
        raise ValueError('Invalid independent share namespace')
    return base_path,COOKIE+'-'+share_id


def bootstrap_script(base_path='/',single_model_key=None):
    if base_path=='/':return BOOTSTRAP
    match=re.fullmatch(r'/p/([-_A-Za-z0-9]{1,64})/',base_path)
    if not match:raise ValueError('Invalid bootstrap namespace')
    namespace(base_path,match[1])
    text=BOOTSTRAP.decode('utf8')
    text=text.replace('const nativeFetch =', 'const basePath = '+json.dumps(base_path)+';\n  const nativeFetch =',1)
    text=text.replace('const target = new URL(raw, window.location.href);','const target = new URL(raw, window.location.href);\n      let namespacePath = target.pathname.startsWith(basePath) ? target.pathname.slice(basePath.length - 1) : target.pathname;',1)
    if single_model_key is not None:
        if not re.fullmatch(r'[-_A-Za-z0-9]{1,64}',single_model_key):raise ValueError('Invalid single-model key')
        prefix='/models/'+single_model_key
        text=text.replace('if (target.origin ===', r'''if (/^\/assets\/(?:manifest\.json|model\.frag|component-index\.json|relations\.json|model-metadata\.json|quality-report\.json|properties\.json|thumbnail\.png|preview\.png|properties\/component-[1-9][0-9]{0,15}\.json)$/.test(namespacePath)) {
        namespacePath = '''+json.dumps(prefix)+r''' + namespacePath;
      }
      if (target.origin ===''',1)
    text=text.replace('allowed(target.pathname)','allowed(namespacePath)',1)
    text=text.replace('return nativeFetch(input, options);',r'''const method = String(init?.method ?? (input instanceof Request ? input.method : 'GET')).toUpperCase();
        if (!['GET', 'HEAD'].includes(method)) return nativeFetch(input, init);
        const routed = new URL(target.href);
        routed.pathname = basePath.slice(0, -1) + namespacePath;
        return nativeFetch(input instanceof Request ? new Request(routed.href, input) : routed.href, options);''',1)
    return text.encode('utf8')


def bootstrap_html(body,*,expires_at_unix=None,server_now_unix=None,base_path='/'):
    if len(body)>1_048_576:raise ValueError('Viewer HTML exceeds its gateway budget')
    html=body.decode('utf8',errors='strict')
    if not re.search(r'<head(?:\s[^>]*)?>',html,re.I):raise ValueError('Viewer HTML has no head')
    metadata=''
    if expires_at_unix is not None or server_now_unix is not None:
        if type(expires_at_unix) is not int or type(server_now_unix) is not int or min(expires_at_unix,server_now_unix)<=0:
            raise ValueError('Invalid server validity metadata')
        metadata=f'<meta name="zhuoyu-viewer-access-expires-at" content="{expires_at_unix}"><meta name="zhuoyu-viewer-server-now" content="{server_now_unix}">'
    if base_path!='/':
        # HTML entry references only; JS imports stay relative to their module.
        bootstrap_script(base_path)
        html=re.sub(r'''(\b(?:src|href)\s*=\s*["'])(/(?!/)[^"']*)''',lambda match:match[1]+(match[2] if match[2].startswith(base_path) else base_path+match[2].lstrip('/')),html,flags=re.I)
    return re.sub(r'(<head(?:\s[^>]*)?>)',lambda match:match.group(1)+metadata+'<script src="'+base_path+'share-bootstrap.js"></script>',html,count=1,flags=re.I).encode('utf8')


def load_owner_json(path,max_bytes=16384):
    path=Path(path).absolute()
    if path.resolve().is_relative_to(Path(__file__).resolve().parents[3]):raise ValueError('Share configuration must be outside the repository')
    before=path.lstat()
    if not stat.S_ISREG(before.st_mode) or before.st_mode & 0o077 or before.st_uid!=os.getuid() or before.st_nlink!=1:
        raise ValueError('Share configuration must be an owner-only regular file (chmod 600)')
    fd=os.open(path,os.O_RDONLY|getattr(os,'O_NOFOLLOW',0))
    with os.fdopen(fd,'rb') as stream:
        opened=os.fstat(stream.fileno())
        if (opened.st_dev,opened.st_ino)!=(before.st_dev,before.st_ino):raise ValueError('Share configuration changed while opening')
        raw=stream.read(max_bytes+1)
    if len(raw)>max_bytes:raise ValueError('Share configuration is too large')
    return json.loads(raw)


def load_configuration(path):
    config=load_owner_json(path)
    if set(config)!={'token','expiresAtUnix'} or not isinstance(config.get('token'),str) or not TOKEN.fullmatch(config['token']) or type(config.get('expiresAtUnix')) is not int or config['expiresAtUnix']<=0:
        raise ValueError('Invalid temporary share configuration')
    config['cookie']=hmac.new(config['token'].encode(),('viewer-share-session:'+str(config['expiresAtUnix'])).encode(),hashlib.sha256).hexdigest()
    return config


def load_redirects(path,config):
    if path is None:return {}
    redirects=load_owner_json(path,max_bytes=262144)
    if not isinstance(redirects,dict) or set(redirects)!={'schemaVersion','host','expiresAtUnix','routes'} \
        or redirects['schemaVersion']!='temporary-viewer-cos-redirects/1' or not isinstance(redirects['host'],str) or redirects['host'] not in COS_HOSTS \
        or type(redirects['expiresAtUnix']) is not int or redirects['expiresAtUnix']!=config['expiresAtUnix'] \
        or not isinstance(redirects['routes'],dict) or not 1<=len(redirects['routes'])<=192:
        raise ValueError('Invalid private COS redirect configuration')
    routes={}
    for route,target in redirects['routes'].items():
        match=COS_ROUTE.fullmatch(route) if isinstance(route,str) else None
        if match is None or not isinstance(target,str) or len(target)>4096 or config['token'] in target \
            or any(ord(character)<33 or ord(character)>126 for character in target):
            raise ValueError('Invalid private COS redirect route')
        parts=urlsplit(target)
        object_match=COS_OBJECT.fullmatch(parts.path)
        if parts.scheme!='https' or parts.netloc!=redirects['host'] or parts.username is not None or parts.password is not None \
            or parts.fragment or not object_match or object_match.groups()!=match.groups() or not parts.query:
            raise ValueError('Invalid private COS redirect target')
        pairs=parse_qsl(parts.query,keep_blank_values=True,max_num_fields=16,strict_parsing=True)
        signature=dict(pairs)
        if len(signature)!=len(pairs) or set(signature)!=COS_SIGNATURE_FIELDS \
            or signature['q-sign-algorithm']!='sha1' or not re.fullmatch(r'[A-Za-z0-9]{8,128}',signature['q-ak']) \
            or signature['q-header-list']!='host' or signature['q-url-param-list']!='' \
            or not re.fullmatch(r'[a-f0-9]{40}',signature['q-signature']):
            raise ValueError('Invalid private COS signature fields')
        intervals=[]
        for field in ('q-sign-time','q-key-time'):
            interval=re.fullmatch(r'([0-9]{1,12});([0-9]{1,12})',signature[field])
            if interval is None:raise ValueError('Invalid private COS signature deadline')
            start,end=map(int,interval.groups())
            if start>=end:raise ValueError('Invalid private COS signature deadline')
            intervals.append((start,end))
        (sign_start,sign_end),(key_start,key_end)=intervals
        if sign_end>config['expiresAtUnix'] or key_start>sign_start or sign_end>key_end:
            raise ValueError('Invalid private COS signature lifetime')
        routes[route]=target
    return routes


def allowed_route(raw):
    parts=urlsplit(raw)
    if parts.scheme or parts.netloc or not parts.path.startswith('/') or '%' in parts.path or '\\' in parts.path or any(ord(c)<32 or ord(c)==127 for c in raw):return None
    route=parts.path
    if route!='/' and any(not p or p.startswith('.') for p in route[1:].split('/')):return None
    if route in ('/','/index.html','/fragments-worker.mjs','/share-bootstrap.js'):return route
    if route.startswith('/assets/') and Path(route).suffix.lower() in STATIC_SUFFIXES and all(re.fullmatch(r'[-_A-Za-z0-9.]+',p) for p in route[1:].split('/')):return route
    return route if MODEL.fullmatch(route) else None


class TemporaryShareHandler(BaseHTTPRequestHandler):
    server_version='TemporaryViewerShare'

    def __init__(self,*args,state,**kwargs):
        self.state=state
        super().__init__(*args,**kwargs)

    def log_message(self,*args):
        # Capabilities, cookies, queries and model metadata never enter access logs.
        pass

    def end_headers(self):
        self.send_header('Cache-Control','no-store')
        self.send_header('Referrer-Policy','no-referrer')
        self.send_header('X-Content-Type-Options','nosniff')
        self.send_header('X-Robots-Tag','noindex, nofollow, noarchive')
        super().end_headers()

    def reject(self,status):
        labels={403:b'This Viewer link requires a valid temporary share.',404:b'Not found.',405:b'Read-only Viewer.',410:b'This temporary Viewer link has expired.',502:b'The preview origin is unavailable.'}
        body=labels[status]
        self.send_response(status);self.send_header('Content-Type','text/plain; charset=utf-8');self.send_header('Content-Length',str(len(body)));self.end_headers()
        if self.command!='HEAD':self.wfile.write(body)

    def serve_viewer(self,head=False):
        try:
            raw=self.path;base=self.state['base_path'];parts=urlsplit(raw)
            if parts.scheme or parts.netloc or any(ord(c)<32 or ord(c)==127 for c in raw):return self.reject(404)
            if base!='/':
                if not parts.path.startswith(base):return self.reject(404)
                raw=parts.path[len(base)-1:]+('?' + parts.query if parts.query else '')
            route=allowed_route(raw)
            pairs=parse_qsl(urlsplit(self.path).query,keep_blank_values=True,max_num_fields=64)
        except (ValueError,UnicodeError):return self.reject(404)
        if route is None:return self.reject(404)
        now=self.state['clock']()
        if now>=self.state['expiresAtUnix']:return self.reject(410)
        capabilities=[value for key,value in pairs if key=='share']
        if capabilities:
            if route not in ('/','/index.html') or len(capabilities)!=1 or not hmac.compare_digest(capabilities[0].encode(),self.state['token'].encode()):return self.reject(403)
            query=urlencode([(key,value) for key,value in pairs if key!='share'])
            location=base.rstrip('/')+route+('?' + query if query else '')
            self.send_response(303);self.send_header('Location',location)
            self.send_header('Set-Cookie',self.state['cookie_name']+'='+self.state['cookie']+'; Path=/; Max-Age='+str(max(0,math.floor(self.state['expiresAtUnix']-now)))+'; HttpOnly; Secure; SameSite=Lax')
            self.send_header('Content-Length','0');self.end_headers();return
        try:
            cookies=SimpleCookie();cookies.load(self.headers.get('Cookie',''))
            name=self.state['cookie_name'];value=cookies[name].value if name in cookies else ''
        except CookieError:value=''
        if not hmac.compare_digest(value.encode(),self.state['cookie'].encode()):return self.reject(403)
        if route=='/share-bootstrap.js':
            body=self.state['bootstrap']
            self.send_response(200);self.send_header('Content-Type','application/javascript; charset=utf-8');self.send_header('Content-Length',str(len(body)));self.end_headers()
            if not head:self.wfile.write(body)
            return
        if not head and route in self.state['redirects'] and now<self.state['redirectDeadlines'][route]:
            self.send_response(307);self.send_header('Location',self.state['redirects'][route])
            self.send_header('Content-Length','0');self.end_headers();return
        return self.proxy(route,pairs,head)

    def proxy(self,route,pairs,head):
        connection=HTTPConnection('127.0.0.1',self.state['upstream_port'],timeout=30)
        started=False
        try:
            target=route+('?' + urlencode(pairs) if pairs else '')
            headers={'Accept-Encoding':'identity'}
            for name in ('Range','If-Range'):
                if self.headers.get(name):headers[name]=self.headers[name]
            html=route in ('/','/index.html')
            connection.request('HEAD' if head and not html else 'GET',target,headers=headers)
            response=connection.getresponse()
            if 300<=response.status<400 and response.status!=304:return self.reject(502)
            length=response.getheader('Content-Length')
            if length is not None and not length.isdecimal():return self.reject(502)
            if html and response.status==200:
                if not (response.getheader('Content-Type') or '').lower().startswith('text/html') or response.getheader('Content-Encoding'):return self.reject(502)
                body=bootstrap_html(response.read(1_048_577),expires_at_unix=self.state['expiresAtUnix'],server_now_unix=math.floor(self.state['clock']()),base_path=self.state['base_path'])
                self.send_response(200);self.send_header('Content-Type',response.getheader('Content-Type'));self.send_header('Content-Length',str(len(body)));self.end_headers();started=True
                if not head:self.wfile.write(body)
                return
            compress=(response.status==200 and not self.headers.get('Range')
                and Path(route).suffix.lower() in COMPRESSIBLE_SUFFIXES
                and length is not None and int(length)>=512
                and response.getheader('Content-Encoding') in (None,'identity')
                and accepts_gzip(self.headers.get('Accept-Encoding','')))
            self.send_response(response.status)
            for name in ('Content-Type','Content-Length','Content-Encoding','ETag','Last-Modified','Accept-Ranges','Content-Range'):
                if compress and name in ('Content-Length','Content-Encoding','ETag','Accept-Ranges'):continue
                value=response.getheader(name)
                if value is not None:self.send_header(name,value)
            self.send_header('Vary','Accept-Encoding')
            if compress:self.send_header('Content-Encoding','gzip')
            self.end_headers();started=True
            if not head:
                compressor=zlib.compressobj(4,zlib.DEFLATED,16+zlib.MAX_WBITS) if compress else None
                while True:
                    chunk=response.read(65536)
                    if not chunk:break
                    encoded=compressor.compress(chunk) if compressor else chunk
                    if encoded:self.wfile.write(encoded)
                if compressor:self.wfile.write(compressor.flush())
        except (OSError,ValueError,HTTPException):
            if not started:self.reject(502)
            else:self.close_connection=True
        finally:connection.close()

    def do_GET(self):self.serve_viewer()
    def do_HEAD(self):self.serve_viewer(head=True)
    def deny_write(self):self.reject(405)
    do_POST=deny_write
    do_PUT=deny_write
    do_PATCH=deny_write
    do_DELETE=deny_write
    do_OPTIONS=deny_write
    do_CONNECT=deny_write
    do_TRACE=deny_write


def create_server(config_path,*,bind='127.0.0.1',port=15457,clock=time.time,upstream_port=15455,redirects_path=None,base_path='/',share_id=None):
    if bind!='127.0.0.1':raise ValueError('The temporary share gateway must bind only to 127.0.0.1')
    if type(upstream_port) is not int or not 1<=upstream_port<=65535:raise ValueError('Invalid fixed loopback origin')
    base_path,cookie_name=namespace(base_path,share_id)
    single_model_key=os.environ.get('ZHUOYU_SINGLE_MODEL_KEY') or None
    state={**load_configuration(config_path),'clock':clock,'upstream_port':upstream_port,'base_path':base_path,'cookie_name':cookie_name,'bootstrap':bootstrap_script(base_path,single_model_key=single_model_key)}
    if share_id is not None:state['cookie']=hmac.new(state['token'].encode(),('viewer-share-session:'+str(state['expiresAtUnix'])+':'+share_id).encode(),hashlib.sha256).hexdigest()
    state['redirects']=load_redirects(redirects_path,state)
    state['redirectDeadlines']={route:int(dict(parse_qsl(urlsplit(target).query,keep_blank_values=True))['q-sign-time'].split(';')[1])
        for route,target in state['redirects'].items()}
    handler=TemporaryShareHandler
    review_config=os.environ.get('ZHUOYU_REVIEW_CONFIG')
    if review_config:
        from team_review import attach
        handler=attach(handler,state,review_config)
    server=ThreadingHTTPServer((bind,port),partial(handler,state=state));server.share_state=state
    return server


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config',type=Path,required=True)
    parser.add_argument('--port',type=int,default=15457)
    parser.add_argument('--upstream-port',type=int,default=15455)
    parser.add_argument('--redirects',type=Path)
    parser.add_argument('--base-path',default='/')
    parser.add_argument('--share-id')
    options=parser.parse_args()
    try:server=create_server(options.config,port=options.port,upstream_port=options.upstream_port,redirects_path=options.redirects,base_path=options.base_path,share_id=options.share_id)
    except (ValueError,OSError,TypeError,KeyError):parser.error('Cannot load owner-only temporary share configuration')
    with server:
        print(json.dumps({'profile':'TEMPORARY_VIEWER_SHARE','bind':'127.0.0.1','port':server.server_address[1],'expiresAtUnix':server.share_state['expiresAtUnix'],'upstream':f'http://127.0.0.1:{options.upstream_port}','readOnly':True}),flush=True)
        try:server.serve_forever()
        except KeyboardInterrupt:pass

if __name__=='__main__':main()
