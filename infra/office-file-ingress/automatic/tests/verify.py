"""Exercise the real Nginx, HTTPS and browser CORS against generated fixture bytes."""
import argparse
import hashlib
import http.server
import json
import os
from pathlib import Path
import socket
import ssl
import subprocess
import tempfile
import threading
import time
import uuid

ROOT = Path(__file__).resolve().parents[1]
IMAGE = 'nginx:1.24.0-alpine@sha256:77e5d4a6ad906c5d3793764085706577fa705b1dc6f244ea0241c4b5e2155385'
DOMAIN = 'files-lan.zhuoyusmart.top'
COLLAB = 'https://collab.zhuoyusmart.top'
DATAHUB = 'https://datahub.zhuoyusmart.top'
FOREIGN = 'https://unrelated.invalid'
COLLAB_FILE = '/api/collaboration/asset-content/granted'
OFFICE_FILE = '/api/collaboration/office-file-content/granted'
DATA_FILE = '/api/data-steward/assets/file-access/' + '0123456789abcdef' * 2
MARKER = '/.well-known/datahub-file-route'
CHROME = os.environ.get('CHROME_BIN','/Applications/Google Chrome.app/Contents/MacOS/Google Chrome')


def run(*command, check=True, input=None):
    p = subprocess.run(command, input=input, capture_output=True)
    if check and p.returncode:
        raise RuntimeError(f'{command[0]} returned {p.returncode}: {p.stderr.decode()[:1200]}')
    return p


class ChromeOrigin(http.server.BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        if self.path == '/office-file-route-worker.js' and getattr(self.server, 'worker_file', None):
            data = self.server.worker_file.read_bytes()
            self.send_response(200); self.send_header('Content-Type','text/javascript'); self.send_header('Cache-Control','no-store')
            self.send_header('Content-Length',str(len(data))); self.end_headers(); self.wfile.write(data); return
        if self.path.startswith('/api/') and self.path != '/api/collaboration/asset-content/proof-document':
            return self.send_error(503)
        body = b'<!doctype html><title>preview fixture</title>' if self.path in ['/pdf-fixture','/api/collaboration/asset-content/proof-document'] else (ROOT/'tests/browser.html').read_bytes()
        if self.path == '/existing-public-download':
            body = b'fixture outside route'
        self.send_response(200)
        self.send_header('Content-Type', 'text/html; charset=utf-8')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        if self.path != '/results':
            return self.send_error(404)
        self.server.result = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        self.send_response(204)
        self.end_headers()
        self.server.done.set()


def check_browser(work, gate_port, worker_file):
    cert = work/'fullchain.pem'
    public_key = run('openssl','x509','-in',str(cert),'-pubkey','-noout').stdout
    der = run('openssl','pkey','-pubin','-outform','DER',input=public_key).stdout
    import base64
    pin = base64.b64encode(hashlib.sha256(der).digest()).decode()
    app = http.server.ThreadingHTTPServer(('127.0.0.1',0),ChromeOrigin)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(cert,work/'privkey.pem')
    app.socket = ctx.wrap_socket(app.socket,server_side=True)
    app.worker_file = worker_file
    threading.Thread(target=app.serve_forever,daemon=True).start()
    offline = socket.socket()
    offline.bind(('127.0.0.1',0))  # Reserved, non-listening port.
    results = {}
    try:
        for i,(site,mode) in enumerate(((COLLAB,'inside'),(DATAHUB,'inside'),(FOREIGN,'foreign'),(COLLAB,'outside'))):
            host = site.split('//')[1]
            port = offline.getsockname()[1] if mode == 'outside' else gate_port
            rule = f'MAP {host} 127.0.0.1:{app.server_port},MAP {DOMAIN} 127.0.0.1:{port},MAP * ~NOTFOUND'
            app.done = threading.Event()
            p = subprocess.Popen([CHROME,'--headless','--no-first-run','--no-default-browser-check','--no-proxy-server',
                '--disable-background-networking', '--disable-component-update','--disable-extensions',
                f'--user-data-dir={work/"chrome" / str(i)}',f'--ignore-certificate-errors-spki-list={pin}',
                f'--host-resolver-rules={rule}',site + '/?mode=' + mode],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
            try:
                if not app.done.wait(20):
                    raise AssertionError(f'isolated Chrome did not return {host} {mode}')
                tests = app.result
                if not tests or any(v is not True for v in tests.values()):
                    raise AssertionError((host,mode,tests))
                results[f'{host}/{mode}'] = tests
            finally:
                p.terminate()
                try: p.wait(5)
                except subprocess.TimeoutExpired:
                    p.kill()
                    p.wait()
        if worker_file:
            proof = run('node',str(ROOT/'tests/worker-browser.cjs'),str(app.server_port),str(gate_port),pin,CHROME)
            results['actual service worker and Nginx'] = json.loads(proof.stdout)
    finally:
        offline.close()
        app.shutdown()
        app.server_close()
    return results


def verify(work, worker_file):
    worker_hash = None
    if worker_file:
        # Freeze the exact distribution bytes to avoid concurrent candidate builds.
        worker_bytes = worker_file.read_bytes()
        worker_hash = hashlib.sha256(worker_bytes).hexdigest()
        worker_file = work/'verified-worker.js'
        worker_file.write_bytes(worker_bytes)
    dest = work/'nginx.conf'
    key = uuid.uuid4().hex[:10]
    mock, gate, net = [f'files-auto-{key}-{n}' for n in ('mock','gate','net')]
    conf = (ROOT/'nginx.conf').read_text()
    assert conf.count('host.docker.internal:8080') == 1
    dest.write_text(conf.replace('host.docker.internal:8080',mock+':8080'))
    names = [DOMAIN] + [x.split('//')[1] for x in (COLLAB,DATAHUB,FOREIGN)]
    run('openssl','req','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN='+DOMAIN,
        '-addext','subjectAltName='+','.join('DNS:'+v for v in names),
        '-keyout',str(work/'privkey.pem'),'-out',str(work/'fullchain.pem'))
    results = {}
    run('docker','network','create',net)
    try:
        run('docker','run','-d','--pull=never','--name',mock,'--network',net,'--read-only',
            '-v',f"{ROOT/'tests/upstream.py'}:/fixture.py:ro",'python:3.12-slim','python','-B','/fixture.py')
        run('docker','run','-d','--pull=never','--name',gate,'--network',net,'-p','127.0.0.1::8443',
            '--read-only','--tmpfs','/tmp','--security-opt=no-new-privileges','-v',f'{dest}:/etc/nginx/nginx.conf:ro',
            '-v',f'{work}:/run/file-tls:ro','--entrypoint','nginx',IMAGE,'-g','daemon off;')
        published = run('docker','port',gate,'8443/tcp').stdout.decode().strip().split(':')[-1]

        def http(path,origin=COLLAB,method='GET',extra=(),body_file=None):
            headers = work/'response-headers'
            content = work/'response-content'
            args=['curl','-sS','--noproxy','*','--connect-timeout','3','--max-time','35',
                '--cacert',str(work/'fullchain.pem'),'--connect-to',f'{DOMAIN}:443:127.0.0.1:{published}',
                '-o',str(content),'-D',str(headers),'-w','%{http_code}','-X',method]
            if origin:args+=['-H','Origin: '+origin]
            for h in extra:args+=['-H',h]
            if body_file is not None:args+=['--data-binary','@'+str(body_file)]
            status=int(run(*args,'https://'+DOMAIN+path).stdout)
            pairs=[line.split(': ',1) for line in headers.read_text().splitlines() if ': ' in line]
            values={k.lower():v for k,v in pairs}
            if len([k for k,v in pairs if k.lower()=='access-control-allow-origin'])>1:
                raise AssertionError('duplicate CORS origin')
            return status,values,content.read_bytes() if content.stat().st_size<2**20 else None

        def expect(name, condition):
            if not condition:raise AssertionError(name)
            results[name]=True

        upload_marker = '/.well-known/datahub-upload-route'
        upload = '/api/office-upload/v1/projects/7/uploads/upload_test1/entries/1/parts/'
        s,h,_ = http(upload_marker)
        expect('dedicated upload marker', s == 204 and h.get('x-zhuoyu-file-route') == 'office-upload-v1')
        expect('upload marker restricted to Collab', http(upload_marker, DATAHUB)[0] == 403)
        pp = ['Access-Control-Request-Method: PUT', 'Access-Control-Request-Private-Network: true',
              'Access-Control-Request-Headers: content-type, x-upload-part-checksum, x-upload-content-type, x-zhuoyu-upload-grant']
        s,h,_ = http(upload+'1', method='OPTIONS', extra=pp)
        expect('employee upload preflight', s == 204 and h.get('access-control-allow-private-network') == 'true'
               and 'PUT' in h['access-control-allow-methods'] and 'access-control-allow-credentials' not in h)
        expect('download tickets stay read only', http(COLLAB_FILE, method='OPTIONS', extra=pp)[0] == 405)
        expect('upload grant path is write only', http(upload+'1')[0] == 405)
        expect('upload preflight rejects session credentials',
               http(upload+'1', method='OPTIONS', extra=pp[:2]+['Access-Control-Request-Headers: authorization'])[0] == 403)
        payload = work/'upload-part'
        block = bytes(range(256))*256
        with payload.open('wb') as f:
            for _ in range(512): f.write(block)
        digest = hashlib.sha256()
        with payload.open('rb') as f:
            for chunk in iter(lambda: f.read(65536), b''): digest.update(chunk)
        checksum = digest.hexdigest()
        heads = ['Content-Type: application/octet-stream','X-Upload-Part-Checksum: '+checksum,
                 'X-Upload-Content-Type: application/octet-stream','X-Zhuoyu-Upload-Grant: fixture-only',
                 'X-Test-Extra: do-not-forward']
        start = time.monotonic()
        for n in range(1,5):
            s,h,b = http(upload+str(n), method='PUT', extra=heads, body_file=payload)
            expect('streamed 32 MiB part '+str(n), s == 200 and json.loads(b)['data']['receivedBytes'] == payload.stat().st_size
                   and 'set-cookie' not in h and 'access-control-allow-credentials' not in h)
        results['isolated loopback HTTPS upload MiB/s (128 MiB)'] = round(128/(time.monotonic()-start),2)
        for suffix,origin,status in [('1?extra=1',COLLAB,404),('1',DATAHUB,403),('1',None,403)]:
            expect('reject unbound upload '+str((suffix,origin)),http(upload+suffix,origin,method='PUT')[0] == status)
        expect('grant rejected by receiver',http(upload+'1',method='PUT')[0] == 403)

        for site in (COLLAB,DATAHUB,None):
            s,h,_=http(MARKER,site)
            expect('marker '+str(site),s==204 and h.get('x-zhuoyu-file-route')=='office-v1' and h.get('access-control-allow-origin')==site)
        for origin in (FOREIGN,'null'):
            s,h,_=http(MARKER,origin)
            expect('restricted marker '+origin,s==403 and 'access-control-allow-origin' not in h and 'x-zhuoyu-file-route' not in h)
        for path,source in ((COLLAB_FILE,COLLAB),(OFFICE_FILE,COLLAB),(DATA_FILE,DATAHUB)):
            s,h,b=http(path,source,extra=['Range: bytes=2-14','If-Range: "v1"','X-Test-Extra: protected'])
            expect('same origin range '+path,s==206 and b==bytes(range(2,15)) and h['content-range']=='bytes 2-14/1024'
                and h.get('access-control-allow-origin')==source and 'set-cookie' not in h and 'access-control-allow-credentials' not in h
                and 'filename*=UTF-8' in h['content-disposition'] and h['accept-ranges']=='bytes')
            expect('no Origin '+path,http(path,None)[0]==403)
            wrong=COLLAB if source==DATAHUB else DATAHUB
            s,h,_=http(path,wrong)
            expect('different first-party site '+path,s==403 and h['access-control-allow-origin']==wrong)
            expect('outside origin '+path,'access-control-allow-origin' not in http(path,FOREIGN)[1])
            s,h,_=http(path,source,method='OPTIONS',extra=['Access-Control-Request-Method: GET',
                'Access-Control-Request-Headers: range, if-range','Access-Control-Request-Private-Network: true'])
            expect('private-network preflight '+path,s==204 and h.get('access-control-allow-private-network')=='true' and h['access-control-allow-origin']==source)
        for cred in ('Cookie: auth=not-accepted','Authorization: Bearer fixture','X-Collaboration-Session: fixture'):
            expect('no credentials '+cred.split(':')[0],http(COLLAB_FILE,extra=[cred])[0]==403)
        for code,ticket in ((403,'forbidden'),(401,'anonymous'),(404,'expired')):
            s,h,b=http(COLLAB_FILE.replace('granted',ticket))
            expect('transparent permission '+str(code),s==code and json.loads(b)['code']==f'FIXTURE_{code}' and h['access-control-allow-origin']==COLLAB)
        s,h,_=http(COLLAB_FILE,extra=['Range: bytes=20000-20001'])
        expect('range 416',s==416 and h['content-range']=='bytes */1024')
        expect('If-Range fallback full response',http(COLLAB_FILE,extra=['Range: bytes=2-14','If-Range: "other"'])[0]==200)
        expect('cross-domain redirect blocked',http(COLLAB_FILE.replace('granted','outside'))[0]==502)
        expect('preflight with bearer credentials blocked',http(COLLAB_FILE,method='OPTIONS',extra=['Access-Control-Request-Headers: Authorization'])[0]==403)
        for p in ('/','/api/collaboration/auth/me','/api/collaboration/projects/1/files-v2/files/f/nas-download',COLLAB_FILE+'?k=x','/api/collaboration/projects/1/files-v2/files/f/download-tickets'):
            expect('unsupported path '+p,http(p)[0]==404)
        expect('write not proxied',http(COLLAB_FILE,method='POST')[0]==405)
        expect('wrong vhost',http(COLLAB_FILE,extra=['Host: collab.zhuoyusmart.top'])[0]==421)
        s,h,_=http(COLLAB_FILE.replace('granted','large'))
        expect('large response length',s==200 and int(h['content-length'])==128*1024*1024)
        expected,actual=hashlib.sha256(),hashlib.sha256()
        block = bytes(range(256))*256
        with (work/'response-content').open('rb') as f:
            for part in iter(lambda:f.read(64*1024),b''):
                actual.update(part)
                expected.update(block)
        expect('128 MiB digest',expected.digest()==actual.digest())
        status, hh, raw_pdf = http('/api/collaboration/asset-content/pdf')
        assert status == 200 and raw_pdf.startswith(b'%PDF') and "base-uri 'none'" in hh.get('content-security-policy',''), (status, hh)
        expect('original CSP preserved in same response field as new framing policy', "frame-ancestors 'self'" in hh['content-security-policy'])
        expect('file CORS exposes policy and encoding', all(n.lower() in hh['access-control-expose-headers'].lower() for n in ['Content-Security-Policy','Content-Encoding']))
        _, mh, _ = http(MARKER)
        expect('marker remains non-embeddable', "frame-ancestors 'none'" in mh['content-security-policy'])
        browsers=check_browser(work,published,worker_file)
        logs=run('docker','logs',gate)
        expect('no private paths in gateway logs',b'asset-content/' not in logs.stdout+logs.stderr)
        return {'httpChecks':results,'browserChecks':browsers,'nginxFixtureBytes':128*1024*1024,
            'largeSha256':actual.hexdigest(), 'serviceWorkerSha256':worker_hash, 'companyDNSAndEmployeeAcceptance':False}
    finally:
        for name in (gate,mock):run('docker','rm','-f',name,check=False)
        run('docker','network','rm',net,check=False)


if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--receipt',type=Path)
    p.add_argument('--service-worker', type=Path, help='actual released office-file-route-worker.js from the frontend dist')
    args=p.parse_args()
    with tempfile.TemporaryDirectory(prefix='auto-files-') as work:
        result=verify(Path(work), args.service_worker)
    s=json.dumps(result,indent=2,ensure_ascii=False)+'\n'
    if args.receipt:args.receipt.write_text(s)
    print(s)
