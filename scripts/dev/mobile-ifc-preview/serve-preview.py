#!/usr/bin/env python3
"""Serve one built Viewer and one immutable local candidate, never a repository."""

import argparse
import re
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import unquote, urlsplit


MODEL_FILES = frozenset({
    'model.frag', 'component-index.json', 'relations.json', 'model-metadata.json',
    'quality-report.json', 'manifest.json', 'thumbnail.png', 'preview.png',
    'properties.json',
})


class PreviewHandler(SimpleHTTPRequestHandler):
    def __init__(self, *args, dist, artifacts, sidecars=None, **kwargs):
        self.dist = Path(dist).resolve(strict=True)
        self.artifacts = Path(artifacts).resolve(strict=True)
        self.sidecars = sidecars or {}
        super().__init__(*args, directory=str(self.dist), **kwargs)

    def translate_path(self, path):
        relative = unquote(urlsplit(path).path).lstrip('/') or 'index.html'
        segments = relative.split('/')
        if any(part.startswith('.') or part == '' for part in segments):
            return str(self.dist / '.denied')
        if relative in self.sidecars:
            return str(self.sidecars[relative])
        if len(segments) == 2 and segments[0] == 'assets' and segments[1] in MODEL_FILES:
            base, target = self.artifacts, self.artifacts / segments[1]
        elif (len(segments) == 3 and segments[:2] == ['assets', 'properties']
              and re.fullmatch(r'component-[1-9][0-9]{0,15}\.json', segments[2])):
            base, target = self.artifacts, self.artifacts / 'properties' / segments[2]
        else:
            base, target = self.dist, self.dist / relative
        try:
            target.resolve().relative_to(base)
        except (ValueError, OSError):
            return str(self.dist / '.denied')
        return str(target)

    def list_directory(self, path):
        self.send_error(404, 'Not found')
        return None

    def end_headers(self):
        self.send_header('X-Content-Type-Options', 'nosniff')
        self.send_header('Referrer-Policy', 'no-referrer')
        self.send_header('Cache-Control', 'no-cache')
        super().end_headers()

    def log_message(self, format, *args):
        # Do not log query values, including anything pasted into a preview URL.
        print('%s %s %s' % (self.log_date_time_string(), self.command,
                            urlsplit(self.path).path), flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dist', type=Path, required=True)
    parser.add_argument('--artifacts', type=Path, required=True)
    parser.add_argument('--classification', type=Path,
                        help='Serve one verified classification sidecar at its fixed asset path')
    parser.add_argument('--classification-v2', type=Path,
                        help='Serve the enriched classification at its separate fixed asset path')
    parser.add_argument('--material', type=Path,
                        help='Serve one verified source-opacity sidecar at its fixed asset path')
    parser.add_argument('--bind', default='127.0.0.1')
    parser.add_argument('--port', type=int, default=15443)
    options = parser.parse_args()
    if not (options.dist / 'index.html').is_file():
        parser.error('--dist must contain the production-built index.html')
    if not all((options.artifacts / name).is_file()
               for name in ('model.frag', 'component-index.json', 'relations.json')):
        parser.error('--artifacts must contain the actual converted model and indexes')
    sidecars = {}
    for option, route in [('classification', 'assets/engineering-classification.json'),
                          ('classification_v2', 'assets/engineering-classification-v2.json'),
                          ('material', 'assets/model-appearance.json')]:
        supplied = getattr(options, option)
        if supplied is not None:
            try:
                resolved = supplied.resolve(strict=True)
            except OSError:
                parser.error('--%s must name an existing JSON file' % option)
            if not resolved.is_file() or resolved.suffix != '.json' or resolved.stat().st_size > 16 * 1024 * 1024:
                parser.error('--%s must name a regular JSON file up to 16 MiB' % option)
            sidecars[route] = resolved
    handler = partial(PreviewHandler, dist=options.dist, artifacts=options.artifacts, sidecars=sidecars)
    with ThreadingHTTPServer((options.bind, options.port), handler) as server:
        print('Viewer listening on %s:%s' % server.server_address, flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == '__main__':
    main()
