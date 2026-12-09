"""Isolated HTTP budget boundaries; both servers bind random loopback ports.

No real configuration, credentials, model files, or port 18766 are accessed.
The upstream is deliberately a tiny in-memory test HTTP server.
"""
from functools import partial
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import http.client
import importlib.util
from pathlib import Path
import threading
import unittest
from unittest.mock import patch


SPEC = importlib.util.spec_from_file_location(
    'isolated_review_candidate_proxy', Path(__file__).with_name('serve-review-candidate.py'))
candidate = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(candidate)
REAL_CONNECTION = http.client.HTTPConnection
RECORDS = '/api/collaboration/projects/503/viewer-records'


class Upstream(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def log_message(self, *_args):
        pass

    def reply(self):
        length = int(self.headers.get('Content-Length', '0'))
        self.server.received.append({
            'method': self.command, 'path': self.path,
            'body': self.rfile.read(length), 'headers': self.headers,
        })
        self.send_response(200)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Set-Cookie', 'fixture-cookie=fixture-value; HttpOnly')
        content = self.server.response_body
        if self.server.chunked:
            self.send_header('Transfer-Encoding', 'chunked')
        else:
            self.send_header('Content-Length', str(len(content)))
        self.end_headers()
        if self.command != 'HEAD':
            if self.server.chunked:
                self.wfile.write(('%x\r\n' % len(content)).encode() + content + b'\r\n0\r\n\r\n')
            else:
                self.wfile.write(content)

    do_GET = reply
    do_HEAD = reply
    do_POST = reply
    do_PUT = reply
    do_PATCH = reply


class QuietCandidate(candidate.Handler):
    def log_message(self, *_args):
        pass


class ProxyHttpBoundaryTests(unittest.TestCase):
    JSON_LIMIT = 256
    PNG_LIMIT = 64
    RESPONSE_LIMIT = 128

    def start_server(self, handler):
        server = ThreadingHTTPServer(('127.0.0.1', 0), handler)
        thread = threading.Thread(
            target=lambda: server.serve_forever(poll_interval=.01), daemon=True)
        thread.start()

        def stop():
            server.shutdown()
            server.server_close()
            thread.join(timeout=1)
            self.assertFalse(thread.is_alive(), 'the isolated loopback server must stop')
        self.addCleanup(stop)
        return server

    def setUp(self):
        self.upstream = self.start_server(Upstream)
        self.upstream.received = []
        self.upstream.response_body = b'{"ok":true}'
        self.upstream.chunked = False
        self.proxy = self.start_server(partial(QuietCandidate, state={}))
        configuration = patch.multiple(candidate, UPSTREAM_PORT=self.upstream.server_port,
            JSON_REQUEST_LIMIT=self.JSON_LIMIT, PNG_REQUEST_LIMIT=self.PNG_LIMIT,
            RESPONSE_LIMIT=self.RESPONSE_LIMIT)
        configuration.start()
        self.addCleanup(configuration.stop)
        self.outbound = []

        def loopback_only(host, port=None, **kwargs):
            # Fail before connect if injection breaks; never probe the live team service.
            if host != '127.0.0.1' or port != self.upstream.server_port:
                raise OSError('Test forbids every destination except its own fake upstream')
            self.outbound.append((host, port))
            return REAL_CONNECTION(host, port, **kwargs)
        connections = patch.object(candidate.http.client, 'HTTPConnection', side_effect=loopback_only)
        connections.start()
        self.addCleanup(connections.stop)

    def request(self, path=RECORDS, method='GET', body=None, headers=None):
        # Captured before patching: only the handler's outgoing connection is guarded.
        connection = REAL_CONNECTION('127.0.0.1', self.proxy.server_port, timeout=2)
        try:
            connection.request(method, path, body=body, headers=headers or {})
            response = connection.getresponse()
            return response.status, response.getheaders(), response.read()
        finally:
            connection.close()

    def test_json_larger_than_png_limit_forwards_body_and_conditional_session_headers(self):
        body = b'{"payload":"' + b'x' * 80 + b'"}'
        self.assertGreater(len(body), self.PNG_LIMIT)
        self.assertLess(len(body), self.JSON_LIMIT)
        headers = {'Content-Type': 'application/json; charset=utf-8',
            'Cookie': 'fixture-session=fixture-value', 'If-Match': '"fixture-version-4"',
            'X-Collaboration-Session': 'fixture-session-handle', 'Idempotency-Key': 'fixture-op'}
        status, response_headers, content = self.request(RECORDS + '/fixture-record', 'PUT', body, headers)
        self.assertEqual(status, 200)
        self.assertEqual(content, self.upstream.response_body)
        self.assertEqual(len(self.upstream.received), 1)
        request = self.upstream.received[0]
        self.assertEqual(request['method'], 'PUT')
        self.assertEqual(request['body'], body)
        for name, value in headers.items():
            with self.subTest(header=name):
                self.assertEqual(request['headers'].get(name), value)
        self.assertIn(('Set-Cookie', 'fixture-cookie=fixture-value; HttpOnly'), response_headers)
        self.assertEqual(len(self.outbound), 1)

    def test_png_one_byte_above_its_limit_is_413_before_upstream(self):
        body = b'\x89PNG\r\n\x1a\n' + b'x' * (self.PNG_LIMIT + 1 - 8)
        status, _headers, _content = self.request(RECORDS + '/fixture-record/image', 'POST', body,
            {'Content-Type': 'image/png'})
        self.assertEqual(status, 413)
        self.assertEqual(self.upstream.received, [])
        self.assertEqual(self.outbound, [])

    def test_exact_png_and_json_request_limits_are_accepted_without_truncation(self):
        for limit, content_type, path in [(self.PNG_LIMIT, 'image/png', RECORDS + '/fixture-record/image'),
                (self.JSON_LIMIT, 'application/json', RECORDS)]:
            with self.subTest(content_type=content_type):
                body = b'x' * limit
                self.assertEqual(self.request(path, 'POST', body, {'Content-Type': content_type})[0], 200)
                self.assertEqual(self.upstream.received[-1]['body'], body)

    def test_json_one_byte_above_its_own_limit_is_413_before_upstream(self):
        status, _headers, _content = self.request(RECORDS, 'POST', b'x' * (self.JSON_LIMIT + 1),
            {'Content-Type': 'application/json'})
        self.assertEqual(status, 413)
        self.assertEqual(self.upstream.received, [])
        self.assertEqual(self.outbound, [])

    def test_response_limit_accepts_exact_size_and_rejects_larger_known_length_without_200(self):
        self.upstream.response_body = b'x' * self.RESPONSE_LIMIT
        status, headers, content = self.request()
        self.assertEqual(status, 200)
        self.assertEqual(content, self.upstream.response_body)
        self.assertEqual(dict(headers)['Content-Length'], str(self.RESPONSE_LIMIT))
        self.upstream.response_body += b'x'
        status, _headers, content = self.request()
        self.assertEqual(len(self.upstream.received), 2)
        self.assertIn(status, (413, 502))
        self.assertNotEqual(content, self.upstream.response_body[:self.RESPONSE_LIMIT])

    def test_chunked_response_cannot_bypass_response_budget_or_be_truncated_as_200(self):
        self.upstream.chunked = True
        self.upstream.response_body = b'x' * (self.RESPONSE_LIMIT + 1)
        status, _headers, content = self.request()
        self.assertEqual(len(self.upstream.received), 1)
        self.assertIn(status, (413, 502))
        self.assertNotEqual(content, self.upstream.response_body[:self.RESPONSE_LIMIT])


if __name__ == '__main__':
    unittest.main(verbosity=2)
