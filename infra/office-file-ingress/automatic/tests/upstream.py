"""In-memory fixture with synthetic bearer tickets. No real identities or files."""
import json
import hashlib
import gzip
import struct
import zlib
import re
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit

BLOCK = bytes(range(256)) * 256
DATAHUB_TICKET = "0123456789abcdef" * 2
WORD_NAME = "filename*=UTF-8''%E8%B0%83%E7%A0%94.docx"


def chinese_pdf():
    """A tiny one-page PDF with Chinese title and actual selectable CJK text."""
    text = '项目调研'.encode('utf-16be').hex().upper()
    stream = f'BT /F1 28 Tf 40 200 Td <{text}> Tj ET'.encode()
    objs = [b'<< /Type /Catalog /Pages 2 0 R >>',
            b'<< /Type /Pages /Count 1 /Kids [3 0 R] >>',
            b'<< /Type /Page /Parent 2 0 R /MediaBox [0 0 400 300] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>',
            b'<< /Length '+str(len(stream)).encode()+b' >>\nstream\n'+stream+b'\nendstream',
            b'<< /Type /Font /Subtype /Type0 /BaseFont /STSong-Light /Encoding /UniGB-UCS2-H /DescendantFonts [6 0 R] >>',
            b'<< /Type /Font /Subtype /CIDFontType0 /BaseFont /STSong-Light /CIDSystemInfo << /Registry (Adobe) /Ordering (GB1) /Supplement 4 >> >>',
            f'<< /Title <FEFF{text}> >>'.encode()]
    out = bytearray(b'%PDF-1.4\n')
    offsets=[]
    for n,o in enumerate(objs,1):
        offsets.append(len(out)); out.extend(f'{n} 0 obj\n'.encode()+o+b'\nendobj\n')
    xref=len(out)
    out.extend(f'xref\n0 {len(objs)+1}\n0000000000 65535 f \n'.encode())
    for offset in offsets:out.extend(f'{offset:010d} 00000 n \n'.encode())
    out.extend(f'trailer\n<< /Size {len(objs)+1} /Root 1 0 R /Info 7 0 R >>\nstartxref\n{xref}\n%%EOF\n'.encode())
    return bytes(out)


def small_png():
    def chunk(kind, data):
        return struct.pack('>I', len(data))+kind+data+struct.pack('>I', zlib.crc32(kind+data))
    dimensions = struct.pack('>IIBBBBB',2,1,8,2,0,0,0)
    return b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', dimensions) + chunk(b'IDAT', zlib.compress(bytes([0,12,180,220,11,90,110]))) + chunk(b'IEND', b'')


class Backend(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_):
        pass

    def reply(self, code, body, headers=None):
        self.send_response(code)
        self.send_header("Content-Length", str(len(body)))
        for key, value in (headers or {}).items():
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(body)

    def do_PUT(self):
        target = re.fullmatch(r'/api/office-upload/v1/projects/7/uploads/upload_test1/entries/1/parts/([1-9]\d*)', self.path)
        if (not target or self.headers.get('Origin') != 'https://collab.zhuoyusmart.top'
                or self.headers.get('X-Zhuoyu-Upload-Grant') != 'fixture-only'
                or self.headers.get('Host') != 'files-lan.zhuoyusmart.top'
                or any(self.headers.get(h) for h in ('Cookie','Authorization','X-Test-Extra'))):
            return self.reply(403, b'grant rejected')
        size = int(self.headers.get('Content-Length', '0'))
        remaining = size
        digest = hashlib.sha256()
        while remaining:
            buf = self.rfile.read(min(remaining, 65536))
            if not buf: return self.reply(400, b'incomplete')
            digest.update(buf)
            remaining -= len(buf)
        if digest.hexdigest() != self.headers.get('X-Upload-Part-Checksum'):
            return self.reply(409, b'checksum mismatch')
        data = {'partNumber':int(target[1]), 'receivedBytes':size,'idempotent':False}
        self.reply(200, json.dumps({'code':'OK','data':data}).encode(),
                   {'Content-Type':'application/json','Set-Cookie':'do_not_forward=true','Access-Control-Allow-Origin':'*'})

    def do_GET(self):
        path = urlsplit(self.path).path
        token = path.rsplit("/", 1)[-1]
        site = "datahub" if path.startswith("/api/data-steward/") else "collab"
        if self.headers.get("Origin") != f"https://{site}.zhuoyusmart.top":
            return self.reply(403, b"wrong origin")
        if self.headers.get("Host") != "files-lan.zhuoyusmart.top":
            return self.reply(403, b"wrong file domain")
        if any(self.headers.get(k) for k in ("Cookie", "Authorization", "X-Collaboration-Session", "X-Test-Extra")):
            return self.reply(403, b"unexpected request header")
        if token in ("forbidden", "expired", "anonymous"):
            code = {"forbidden": 403, "expired": 404, "anonymous": 401}[token]
            return self.reply(code, json.dumps({"code": f"FIXTURE_{code}"}).encode())
        if token == "outside":
            return self.reply(302, b"", {"Location": "https://external.invalid/file"})
        if token in {'pdf', 'png', 'compressed', 'activeHtml', 'activeSvg'}:
            media, data = {
                'pdf': ('application/pdf', chinese_pdf()),
                'png': ('image/png', small_png()),
                'compressed': ('text/plain; charset=utf-8', ('内网解码测试' * 1000).encode()),
                'activeHtml': ('text/html', b'<!doctype html><title>test download</title>'),
                'activeSvg': ('image/svg+xml', b'<svg xmlns="http://www.w3.org/2000/svg"/>')
            }[token]
            hdr = {'Content-Type': media, 'Content-Disposition': "inline; filename*=UTF-8''%E8%B0%83%E7%A0%94.pdf",
                   'Content-Security-Policy': "sandbox; default-src 'none'; base-uri 'none'; form-action 'none'"}
            if token == 'compressed':
                # Defensive case for an application that sends gzip despite identity.
                data = gzip.compress(data); hdr['Content-Encoding'] = 'gzip'
            return self.reply(200, data, hdr)
        if token not in {"granted", "large", DATAHUB_TICKET}:
            return self.reply(404, b"absent")
        length = 128 * 1024 * 1024 if token == "large" else 1024
        start, stop, status = 0, length - 1, 200
        r = self.headers.get("Range")
        if r and self.headers.get("If-Range", '"v1"') == '"v1"':
            match = re.fullmatch(r"bytes=(\d+)-(\d+)", r)
            if not match or not (0 <= int(match[1]) <= int(match[2]) < length):
                return self.reply(416, b"", {"Content-Range": f"bytes */{length}"})
            start, stop, status = int(match[1]), int(match[2]), 206
        self.send_response(status)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Disposition", "attachment; " + WORD_NAME)
        self.send_header("Content-Length", str(stop - start + 1))
        self.send_header("ETag", '"v1"')
        self.send_header("Last-Modified", "Wed, 18 Nov 2026 23:00:00 GMT")
        self.send_header("Accept-Ranges", "bytes")
        # The boundary must override even an over-permissive origin response.
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Credentials", "true")
        self.send_header("Set-Cookie", "must_not_cross=true")
        if status == 206:
            self.send_header("Content-Range", f"bytes {start}-{stop}/{length}")
        self.end_headers()
        offset = start
        while offset <= stop:
            at = offset % len(BLOCK)
            part = BLOCK[at:at + min(len(BLOCK) - at, stop + 1 - offset)]
            self.wfile.write(part)
            offset += len(part)


if __name__ == "__main__":
    ThreadingHTTPServer(("0.0.0.0", 8080), Backend).serve_forever()
