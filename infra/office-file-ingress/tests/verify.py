"""Run using existing Docker images. Every listener and certificate here is ephemeral."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import uuid

ROOT = Path(__file__).resolve().parents[1]
COLLAB = "collab.zhuoyusmart.top"
DATAHUB = "datahub.zhuoyusmart.top"
IMAGE = "nginx:1.24.0-alpine@sha256:77e5d4a6ad906c5d3793764085706577fa705b1dc6f244ea0241c4b5e2155385"
TEST_PYTHON = "python:3.12-slim"
PREFIX = "office-file-check-" + uuid.uuid4().hex[:10]
GATE, MOCK, NET = (PREFIX + "-" + v for v in ("gate", "mock", "net"))
results = {}


def run(*args, check=True):
    p = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if check and p.returncode:
        raise RuntimeError(f"{str(args[0])} returned {p.returncode}: {p.stderr.decode()[:1000]}")
    return p


def certificates(work):
    # Distinct private CA and leaf certificates for employee-facing and upstream TLS.
    for leaf in ("employee", "public"):
        run("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
            "-subj", f"/CN={leaf}-test-ca", "-keyout", str(work / (leaf + "-ca.key")),
            "-out", str(work / (leaf + "-ca.crt")), "-addext", "basicConstraints=critical,CA:TRUE")
        run("openssl", "req", "-new", "-newkey", "rsa:2048", "-nodes", "-subj", f"/CN={COLLAB}",
            "-keyout", str(work / (leaf + ".key")), "-out", str(work / (leaf + ".csr")))
        ext = work / "tls.ext"
        ext.write_text(f"subjectAltName=DNS:{COLLAB},DNS:{DATAHUB}\nextendedKeyUsage=serverAuth\nbasicConstraints=CA:FALSE\n")
        run("openssl", "x509", "-req", "-in", str(work / (leaf + ".csr")), "-CA", str(work / (leaf + "-ca.crt")),
            "-CAkey", str(work / (leaf + "-ca.key")), "-CAcreateserial", "-days", "1", "-extfile", str(ext),
            "-out", str(work / (leaf + ".crt")))
    for old, new in (("employee.key", "privkey.pem"), ("employee.crt", "fullchain.pem")):
        (work / new).write_bytes((work / old).read_bytes())


def check(work):
    conf = work / "nginx"
    shutil.copytree(ROOT / "nginx", conf)
    # Docker DNS inside an internal network resolves the two test aliases only.
    substitutions = (("223.5.5.5 119.29.29.29", "127.0.0.11"), ("host.docker.internal", MOCK))
    path = conf / "upstreams.conf"
    src = path.read_text()
    for old, new in substitutions:
        assert old in src
        src = src.replace(old, new)
    path.write_text(src)
    for host in ("collab", "datahub"):
        d = work / host
        (d / "assets").mkdir(parents=True)
        (d / "index.html").write_text(f"<!doctype html><html><head><title>{host}</title></head><body>office</body></html>")
        (d / "assets" / "local.js").write_text("local-bundle")
    certificates(work)
    results_dir = work / 'results'
    results_dir.mkdir()
    run("docker", "network", "create", "--internal", NET)
    try:
        run("docker", "run", "-d", "--pull=never", "--read-only", "--network", NET, "--name", MOCK,
            "--network-alias", COLLAB, "--network-alias", DATAHUB, "-v", f"{work}:/crt:ro",
            "-v", f"{ROOT / 'tests/fixture.py'}:/fixture.py:ro", TEST_PYTHON, "python", "-B", "/fixture.py")
        run("docker", "run", "-d", "--pull=never", "--read-only", "--security-opt=no-new-privileges",
            "--network", NET, "--name", GATE, "--tmpfs", "/tmp",
            "-v", f"{results_dir}:/results:rw",
            "-v", f"{conf}:/etc/office:ro", "-v", f"{conf / 'nginx.conf'}:/etc/nginx/nginx.conf:ro",
            "-v", f"{work}:/run/office/tls:ro", "-v", f"{work / 'public-ca.crt'}:/etc/ssl/certs/ca-certificates.crt:ro",
            "-v", f"{work / 'datahub'}:/srv/office/datahub:ro", "-v", f"{work / 'collab'}:/srv/office/collab:ro",
            "--entrypoint", "nginx", IMAGE, "-g", "daemon off;")
        endpoint = "127.0.0.1:8443"

        def request(host, path, method="GET", headers=(), auth=True, cert="employee-ca.crt", check=True):
            hdr = results_dir / "headers"
            output = results_dir / "content"
            args = ["docker", "exec", GATE, "curl", "-sS", "--noproxy", "*", "--connect-timeout", "3", "--max-time", "45",
                "--cacert", "/run/office/tls/" + cert, "--connect-to", f"{host}:443:{endpoint}",
                "-D", "/results/headers", "-o", "/results/content", "-w", "%{http_code}"]
            if method == "HEAD":
                args.append("--head")
            elif method != "GET":
                args.extend(["-X", method, "-d", "{}"])
            if auth:
                args.extend(["-H", "Cookie: fixture=session"])
            for h in headers:
                args.extend(["-H", h])
            response = run(*args, f"https://{host}{path}", check=check)
            if response.returncode:
                return response.returncode, {}, b""
            kv = dict(s.lower().split(": ", 1) for s in hdr.read_text().splitlines() if ": " in s)
            data = None if output.stat().st_size > 1024 * 1024 else output.read_bytes()
            return int(response.stdout), kv, data

        started = time.monotonic()
        while request(COLLAB, "/index.html", check=False)[0] != 200:
            if time.monotonic() - started > 10:
                probe = run("docker", "exec", GATE, "curl", "-v", "--cacert", "/run/office/tls/employee-ca.crt", "--connect-to", f"{COLLAB}:443:{endpoint}", "--noproxy", "*", f"https://{COLLAB}/index.html", check=False)
                raise RuntimeError("Isolated HTTPS frontend did not become ready: " + probe.stderr.decode()[-1250:] + run("docker", "logs", GATE, check=False).stderr.decode()[-950:])
            time.sleep(0.12)
        def expect(name, value):
            if not value:
                raise AssertionError(name)
            results[name] = True

        for host, shell in ((COLLAB, "/p/7/files"), (DATAHUB, "/data-steward/catalog")):
            status, h, b = request(host, shell)
            expect(host + ':office metadata', status == 200 and b.count(b'content="office-lan"') == 1 and "no-store" in h['cache-control'])
            expect(host + ':bundle', request(host, "/assets/local.js")[2] == b'local-bundle')
            status, h, _ = request(host, "/assets/old.js")
            expect(host + ':existing asset fallback', status == 200 and h['x-fixture-upstream'] == 'public')
            status, h, _ = request(host, "/api/test", "POST", headers=["X-Forwarded-For: spoofed", "X-Forwarded-Proto: ftp"])
            expect(host + ':original authenticated control plane', status == 200 and h['x-fixture-host'] == host
                and h['x-fixture-proto'] == 'https' and h['x-fixture-client'] != 'spoofed' and 'httponly' in h['set-cookie'])
        content = '/api/collaboration/asset-content/sample'
        for host, path in ((DATAHUB, '/api/data-steward/assets/file-access/sample'), (COLLAB, content)):
            s, h, b = request(host, path, headers=['Range: bytes=103-115', 'If-Range: "v1"'])
            expect(host + ':byte range', s == 206 and b == bytes(range(103,116)) and h['content-range'] == 'bytes 103-115/1024' and 'attachment' in h['content-disposition'])
            expect(host + ':conditional full response', request(host, path, headers=['Range: bytes=0-2','If-Range: "expired"'])[0] == 200)
            s, h, _ = request(host, path, headers=['Range: bytes=8000-8100'])
            expect(host + ':range unsatisfiable', s == 416 and h['content-range'] == 'bytes */1024')
            expect(host + ':login enforced', request(host,path,auth=False)[0] == 401)
            expect(host + ':permission enforced', request(host,path.replace('sample','denied'))[0] == 403)
            s, h, _ = request(host, path.replace('sample','escaped'))
            expect(host + ':unexpected redirect blocked', s == 502 and 'location' not in h)
        base = '/api/collaboration/projects/10/files-v2/files/a'
        for suffix in ('/preview-tickets', '/download-tickets', '/revisions/9/download-tickets', '/revisions/9/preview-tickets'):
            s, h, b = request(COLLAB, base + suffix, "POST", ['X-Collaboration-Session: synthetic-workspace'])
            expect(suffix + ':permitted ticket', s == 200 and h['x-fixture-upstream'] == 'primary' and json.loads(b)['grant'] == 'synthetic-workspace')
        for suffix in ('nas-preview','nas-download'):
            s, h, b = request(COLLAB, base + '/' + suffix, headers=['Range: bytes=0-1'])
            expect(suffix + ':origin full response', s == 200 and h['x-fixture-upstream'] == 'nas' and 'content-range' not in h and '中文' in b.decode())
            expect(suffix + ':method boundary', request(COLLAB, base + '/' + suffix, 'POST')[0] == 405)
        zip_root = '/api/collaboration/projects/7/files-v2'
        task = zip_root + '/zip-tasks/00000000-0000-4000-8000-000000000001/download-tickets'
        s, h, body = request(COLLAB, task, 'POST', ['X-Collaboration-Session: synthetic-workspace'])
        expect('ZIP ticket permission forwarded', s == 200 and h['x-fixture-upstream'] == 'primary' and json.loads(body)['grant'] == 'synthetic-workspace')
        expect('ZIP ticket signed in only', request(COLLAB, task, 'POST', auth=False)[0] == 401)
        zip_link = zip_root + '/zip-content/opaque_ticket-5'
        s, h, body = request(COLLAB, zip_link, headers=['Range: bytes=0-9'])
        expect('ZIP bytes and range', s == 206 and h['x-fixture-upstream'] == 'primary' and body == bytes(range(10)))
        expect('ZIP bytes permission', request(COLLAB, zip_link.replace('opaque_ticket-5', 'denied'))[0] == 403)
        expect('ZIP invalid path closed', request(COLLAB, zip_root + '/zip-content/invalid/trailer')[0] == 404)
        expect('DataHub ticket', request(DATAHUB,'/api/data-steward/assets/files/7/access-tickets','POST')[1]['x-fixture-upstream'] == 'primary')
        expect('DataHub preview metadata', request(DATAHUB,'/api/data-steward/assets/files/7/preview-artifacts')[1]['x-fixture-upstream'] == 'primary')
        expect('DataHub preview prepare', request(DATAHUB,'/api/data-steward/assets/files/7/preview-artifacts:prepare','POST')[1]['x-fixture-upstream'] == 'primary')
        for host, path in ((COLLAB, base + '/download-decisions'), (COLLAB, base + '/revisions/9/download-decisions'),
             (DATAHUB, '/api/data-steward/file-delivery/projects/9/files/3/download-decisions'),
             (DATAHUB, '/api/data-steward/assets/files/3/accelerated-download-tickets')):
            s, h, b = request(host, path, 'POST')
            expect('stale tab refresh ' + path, s == 409 and 'x-fixture-upstream' not in h and json.loads(b)['code'] == 'OFFICE_FILE_CLIENT_REFRESH')
        expect('unknown NAS path closed', request(COLLAB,base+'/nas-preview/invalid')[0] == 404)
        expect('wrong HTTP host', request(COLLAB,content,headers=['Host: '+DATAHUB])[0] == 421)
        expect('untrusted incoming certificate', request(COLLAB,content,cert='public-ca.crt',check=False)[0] == 60)
        expect('public origin loop rejected', request(COLLAB,"/api/test",headers=['X-Zhuoyu-Office-Proxy-Hop: 1'])[0] == 508)
        # Validate a large full-body stream and a second read restored from a Range.
        expected = hashlib.sha256()
        block = bytes(range(256)) * 256
        for _ in range(2048):
            expected.update(block)
        s, h, _ = request(COLLAB,content.replace('sample','large'))
        with (results_dir/'content').open('rb') as f:
            actual = hashlib.sha256()
            for part in iter(lambda: f.read(1024*1024), b''):
                actual.update(part)
        expect('128 MiB stream intact', s == 200 and actual.digest() == expected.digest() and h['x-fixture-upstream'] == 'primary')
        # Replace the isolated origin trust file in-place and reload. Employee TLS
        # stays valid while the fallback public-origin fixture becomes untrusted.
        (work / 'public-ca.crt').write_bytes((work / 'employee-ca.crt').read_bytes())
        run('docker', 'exec', GATE, 'nginx', '-s', 'reload')
        deadline = time.monotonic() + 7
        while request(COLLAB, '/api/test')[0] != 502 and time.monotonic() < deadline:
            time.sleep(0.15)
        expect('untrusted upstream TLS rejected', request(COLLAB, '/api/test')[0] == 502 and request(COLLAB, content)[0] == 200)
        log = run('docker', 'logs', GATE)
        expect('private handles absent from container output', b'asset-content/' not in log.stdout + log.stderr)
    finally:
        for name in (GATE, MOCK):
            run("docker", "rm", "-f", name, check=False)
        run("docker", "network", "rm", NET, check=False)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument('--receipt', type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix='office-file-fixture-') as d:
        check(Path(d))
    result = json.dumps({'checks': results, 'total':len(results), 'privateFixture':True,
        'employeeTrustAndOfficeDNSVerified':False}, ensure_ascii=False, indent=2)
    if args.receipt:
        args.receipt.write_text(result + '\n')
    print(result)
