"""Exercise the dedicated gateway on a disposable internal Docker network."""
import hashlib
import http.client
import ipaddress
import json
import os
from pathlib import Path
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import time
import uuid


HERE = Path(__file__).resolve().parent
ADDRESS = "192.168.231.47"
ORIGIN = f"https://{ADDRESS}:8443"


def client():
    context = ssl.create_default_context(cafile="/crt/office-pilot-ca.pem")
    checks = {}

    def get(name, path, code, *, cookie=True, method="GET", headers=None):
        conn = http.client.HTTPSConnection(ADDRESS, 8443, timeout=30, context=context)
        # Only the isolated container alias is reachable. Verify the pilot IP in TLS.
        conn.sock = context.wrap_socket(socket.create_connection(("gateway", 8443), 10),
                                        server_hostname=ADDRESS)
        req_headers = {"Origin": ORIGIN, **(headers or {})}
        if cookie:
            req_headers["Cookie"] = "fixture=session"
        try:
            conn.request(method, path, headers=req_headers)
            res = conn.getresponse()
            assert res.status == code, (name, res.status, code)
            response = dict((k.lower(), v) for k, v in res.getheaders())
            if name == "large":
                digest = hashlib.sha256()
                for part in iter(lambda: res.read(1024 * 1024), b""):
                    digest.update(part)
                body = digest.digest()
            else:
                body = res.read()
            checks[name] = code
            return response, body
        finally:
            conn.close()

    _, html = get("project deep link", "/p/7/files", 200, cookie=False)
    assert html.count(b'content="office-lan"') == 1
    root = "/api/collaboration/projects/7/files-v2/files"
    content = "/api/collaboration/asset-content/"
    get("protected file", content + "sample", 401, cookie=False)
    _, ticket = get("same-origin download ticket", root + "/sample/access-tickets", 200,
                    method="POST", headers={"X-Collaboration-Session": "synthetic-project"})
    assert json.loads(ticket)["grant"] == "synthetic-project"
    headers, body = get("range", content + "sample", 206, headers={"Range": "bytes=17-63"})
    assert headers.get("content-range") == "bytes 17-63/1024" and body == bytes(range(17, 64))
    _, body = get("large", content + "large", 200)
    expected = hashlib.sha256()
    for _ in range(128):
        expected.update(bytes(range(256)) * 4096)
    assert body == expected.digest()
    for action in ("preview", "download"):
        headers, body = get("NAS " + action, root + "/word/nas-" + action, 200)
        assert headers.get("x-fixture-upstream") == "primary" and "中文" in body.decode()
    headers, _ = get("private temporary workspace", "/api/collaboration/temporary-workspaces/7/objectification-status", 200)
    assert headers.get("x-fixture-upstream") == "temporary"
    get("nonmember", content + "denied", 403)
    get("file redirect stays local", content + "escaped", 502)
    get("stale client", root + "/sample/download-decisions", 409, method="POST")
    print(json.dumps({"isolated": True, "employeeAccount": False, "checks": checks,
                      "fullFileBytes": 128 * 1024 * 1024, "sha256": expected.hexdigest()}, indent=2))


def verify():
    from issue_pilot_certificate import issue

    def docker(*args, check=True):
        return subprocess.run(["docker", *args], check=check, capture_output=True, text=True)

    prefix = "office-standalone-check-" + uuid.uuid4().hex[:12]
    net, mock, gate = [prefix + suffix for suffix in ("-net", "-mock", "-gate")]
    image = (HERE / "compose.yaml").read_text().split("image: ", 1)[1].splitlines()[0]
    with tempfile.TemporaryDirectory(prefix="office-standalone-fixture-") as temp:
        work = Path(temp)
        tls = work / "tls"
        issue(ipaddress.IPv4Address(ADDRESS), tls)
        for original, alias in (("fullchain.pem", "public.crt"), ("privkey.pem", "public.key")):
            shutil.copyfile(tls / original, tls / alias)
        (work / "index.html").write_text("<html><head></head><body>files</body></html>")
        config = (HERE / "nginx.conf.in").read_text()
        for key, value in {"__HOST__": ADDRESS, "__AUTHORITY__": ADDRESS + ":8443",
                           "__HTTPS_PORT__": "8443", "__ORIGIN__": ORIGIN, "__API_PORT__": "8080", "__STATUS_PORT__": "18192",
                           "host.docker.internal": "origin"}.items():
            config = config.replace(key, value)
        (work / "nginx.conf").write_text(config)
        shutil.copyfile(HERE / "private-stream.conf", work / "private-stream.conf")
        shutil.copyfile(HERE.parent / "nginx/refresh-client.conf", work / "refresh-client.conf")
        docker("network", "create", "--internal", net)
        try:
            docker("run", "-d", "--pull=never", "--read-only", "--name", mock, "--network", net,
                   "--network-alias", "origin", "-e", "OFFICE_STANDALONE_FIXTURE=1", "-v", f"{tls}:/crt:ro",
                   "-v", f"{HERE.parent / 'tests/fixture.py'}:/fixture.py:ro",
                   "-v", f"{__file__}:/client.py:ro", "python:3.12-slim", "python", "-B", "/fixture.py")
            docker("run", "-d", "--pull=never", "--read-only", "--tmpfs", "/tmp",
                   "--name", gate, "--network", net, "--network-alias", "gateway",
                   "-v", f"{work}:/etc/office:ro", "-v", f"{tls}:/run/office/tls:ro",
                   "-v", f"{work / 'index.html'}:/srv/office/collab/index.html:ro",
                   "--entrypoint", "nginx", image, "-c", "/etc/office/nginx.conf", "-g", "daemon off;")
            ready = "import socket; socket.create_connection(('gateway',8443),1).close()"
            for _ in range(25):
                if docker("exec", mock, "python", "-c", ready, check=False).returncode == 0:
                    break
                time.sleep(0.2)
            result = docker("exec", mock, "python", "-B", "/client.py", "--client", check=False)
            if result.returncode:
                raise RuntimeError(result.stderr)
            print(result.stdout, end="")
        finally:
            for name in (gate, mock):
                docker("rm", "-f", name, check=False)
            docker("network", "rm", net, check=False)


if __name__ == "__main__":
    os.umask(0o077)
    if sys.argv[1:] == ["--client"]:
        client()
    else:
        verify()
