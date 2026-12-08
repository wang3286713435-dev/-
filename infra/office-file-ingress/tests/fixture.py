"""Isolated auth, byte and origin stand-ins. No network egress or real employee data."""
import json
import os
import re
import ssl
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BLOCK = bytes(range(256)) * 256
LARGE = 128 * 1024 * 1024


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_):
        pass

    def reply(self, code, body=b"", headers=None):
        self.send_response(code)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("X-Fixture-Upstream", self.server.role)
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def do_request(self):
        role = self.server.role
        if role == "public":
            return self.reply(200, b"original control plane", {
                "X-Fixture-Host": self.headers["Host"],
                "X-Fixture-Proto": self.headers["X-Forwarded-Proto"],
                "X-Fixture-Client": self.headers["X-Forwarded-For"],
                "Set-Cookie": "fixture=session; Secure; HttpOnly; SameSite=Lax"})
        if self.headers.get("Cookie") != "fixture=session":
            return self.reply(401)
        if "denied" in self.path:
            return self.reply(403)
        if "escaped" in self.path:
            return self.reply(302, headers={"Location": "https://external.invalid/private"})
        if self.command == "POST":
            return self.reply(200, json.dumps({"method": self.command, "self": self.path,
                "grant": self.headers.get("X-Collaboration-Session")}).encode())
        local_nas = (os.environ.get("OFFICE_STANDALONE_FIXTURE") and role == "primary" and
                     self.path.endswith(("/nas-preview", "/nas-download")))
        if role == "nas" or local_nas:
            return self.reply(200, "中文预览正文".encode(), {"Content-Type": "text/html; charset=utf-8"})
        size = LARGE if "large" in self.path else 1024
        start, end, code = 0, size - 1, 200
        range_header = self.headers.get("Range")
        if range_header and self.headers.get("If-Range", '"v1"') == '"v1"':
            match = re.fullmatch(r"bytes=(\d+)-(\d+)", range_header)
            if not match or not (0 <= int(match[1]) <= int(match[2]) < size):
                return self.reply(416, headers={"Content-Range": f"bytes */{size}"})
            start, end, code = int(match[1]), int(match[2]), 206
        self.send_response(code)
        self.send_header("X-Fixture-Upstream", role)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Disposition", "attachment; filename=sample.docx")
        self.send_header("Content-Length", str(end - start + 1))
        self.send_header("ETag", '"v1"')
        self.send_header("Accept-Ranges", "bytes")
        if code == 206:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.end_headers()
        if self.command != "HEAD":
            offset = start
            while offset <= end:
                index = offset % len(BLOCK)
                chunk = BLOCK[index:index + min(len(BLOCK) - index, end - offset + 1)]
                self.wfile.write(chunk)
                offset += len(chunk)

    do_GET = do_HEAD = do_POST = do_request


def start(port, role):
    s = ThreadingHTTPServer(("0.0.0.0", port), Handler)
    s.role = role
    if role == "public":
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain("/crt/public.crt", "/crt/public.key")
        s.socket = ctx.wrap_socket(s.socket, server_side=True)
    threading.Thread(target=s.serve_forever, daemon=True).start()


start(8080, "primary")
start(18187, "nas")
if os.environ.get("OFFICE_STANDALONE_FIXTURE"):
    start(18192, "temporary")
start(443, "public")
threading.Event().wait()
