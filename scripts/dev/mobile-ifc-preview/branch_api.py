"""Independent branch tickets, private model assets and grouped team viewpoints (single + multi-model federation)."""
import contextlib
import gzip
import hashlib
import html as html_text
import hmac
import json
import math
import mimetypes
import os
import re
import secrets
import shutil
import sqlite3
import zlib
from copy import deepcopy
from functools import lru_cache
from http.cookies import SimpleCookie, CookieError
from pathlib import Path
from urllib.parse import parse_qs, urlsplit
from branch_cos import asset_url
from team_review import Problem, encode, require, scope_key, validate_snapshot

BRANCH_ID = r'[a-f0-9]{32}'
ARTIFACT = re.compile(r'(?:manifest\.json|model\.frag|component-index\.json|relations\.json|model-metadata\.json|quality-report\.json|properties\.json|thumbnail\.png|preview\.png|properties/component-[1-9][0-9]{0,15}\.json)')
MODEL_ARTIFACT = re.compile(r'models/([-_A-Za-z0-9]{1,64})/assets/(.+)')
SINGLE_PREFIX = re.compile(r'(?:models/[-_A-Za-z0-9]{1,64}/)?assets/(.+)')
STATIC = re.compile(r'(?:assets/)(?:[A-Za-z0-9_.-]+/)*[A-Za-z0-9_.-]+\.(?:js|mjs|css|wasm|png|jpg|jpeg|svg|ico|woff2?)')
COMPRESSIBLE = frozenset({'.json', '.js', '.mjs', '.css', '.frag', '.svg', '.html'})


def accepts_gzip(value):
    qualities = {}
    for entry in value.lower().split(','):
        parts = entry.strip().split(';')
        name = parts[0].strip()
        quality = 1.0
        for parameter in parts[1:]:
            key, separator, raw = parameter.strip().partition('=')
            if key == 'q':
                try:
                    quality = float(raw) if separator else 0.0
                except ValueError:
                    quality = 0.0
        qualities[name] = quality if math.isfinite(quality) and 0 <= quality <= 1 else 0.0
    return qualities.get('gzip', qualities.get('*', 0)) > 0
SQL = """CREATE TABLE IF NOT EXISTS branch_signing_keys(
 scope TEXT PRIMARY KEY, secret BLOB NOT NULL CHECK(length(secret)=32));
CREATE TABLE IF NOT EXISTS branches(
 id TEXT PRIMARY KEY, scope TEXT NOT NULL, view_id TEXT NOT NULL, name TEXT NOT NULL,
 expires INTEGER NOT NULL, status TEXT NOT NULL, error TEXT, UNIQUE(scope,view_id));
CREATE TABLE IF NOT EXISTS branch_sources(branch_id TEXT PRIMARY KEY, payload TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS branch_progress(branch_id TEXT PRIMARY KEY, stage TEXT NOT NULL, completed INTEGER NOT NULL,total INTEGER NOT NULL);"""

def init_branch_schema(db):
    db.executescript(SQL)
    db.execute('''INSERT OR IGNORE INTO branch_sources(branch_id,payload)
        SELECT b.id,v.payload FROM branches b JOIN views v ON v.scope=b.scope AND v.id=b.view_id
        WHERE b.status!='expired' AND NOT EXISTS
        (SELECT 1 FROM branch_sources s WHERE s.branch_id=b.id)''')

DISPLAY = '''SELECT b.*,p.stage,p.completed,p.total,
           (SELECT count(*) FROM views child WHERE child.scope=b.scope || '/branch/' || b.id) AS child_count,
           EXISTS(SELECT 1 FROM views source WHERE source.scope=b.scope AND source.id=b.view_id) AS source_exists
           FROM branches b
           LEFT JOIN branch_progress p ON p.branch_id=b.id '''

def branch_home(config):
    return Path(config['db']).absolute().parent / 'branches'

@lru_cache(maxsize=16)
def read_index(file, stamp):
    return frozenset(row['sourceStableId'] for row in json.loads(file.read_bytes())['components'])

def guids(directory):
    index = directory / 'component-index.json'
    return read_index(index, index.stat().st_mtime_ns)

def page(query):
    q = parse_qs(query, strict_parsing=True, max_num_fields=2) if query else {}
    require(set(q) <= {'limit', 'offset'} and all(len(v) == 1 and re.fullmatch('[0-9]{1,8}', v[0]) for v in q.values()))
    offset = int(q.get('offset', ['0'])[0])
    limit = int(q.get('limit', ['20'])[0])
    require(1 <= limit <= 100)
    return (limit, offset)

def plane_count(sections):
    return sum(6 if section['kind'] == 'box' else 1 for section in sections)

def child_scope(parent_scope, id):
    return parent_scope + '/branch/' + id

def shift_point(pt, offset):
    return [pt[i] + offset[i] for i in range(3)]

def shift_sections(sections, offset):
    if not offset or all(v == 0 for v in offset):
        return deepcopy(sections)
    shifted = []
    for section in sections:
        s = deepcopy(section)
        kind = s.get('kind')
        if kind == 'plane':
            s['position'] = shift_point(s['position'], offset)
        elif kind == 'line':
            s['start'] = shift_point(s['start'], offset)
            s['end'] = shift_point(s['end'], offset)
        elif kind == 'box':
            s['bounds']['min'] = shift_point(s['bounds']['min'], offset)
            s['bounds']['max'] = shift_point(s['bounds']['max'], offset)
        shifted.append(s)
    return shifted

class Branches:

    def __init__(self, config, state):
        self.config, self.state = config, state
        self.home = branch_home(config)
        self.home.mkdir(mode=0o700, exist_ok=True)
        self.static = Path(os.environ['ZHUOYU_BRANCH_STATIC']).resolve(strict=True)
        fed = os.environ.get('ZHUOYU_BRANCH_FEDERATION')
        src = os.environ.get('ZHUOYU_BRANCH_SOURCE')
        if not fed and not src:
            raise KeyError('ZHUOYU_BRANCH_SOURCE or ZHUOYU_BRANCH_FEDERATION')
        self.federation = Path(fed).resolve(strict=True) if fed else None
        self.source = Path(src).resolve(strict=True) if src else None
        self.scope = scope_key(config)
        with contextlib.closing(sqlite3.connect(config['db'])) as db, db:
            init_branch_schema(db)
            db.execute('INSERT OR IGNORE INTO branch_signing_keys(scope,secret) VALUES(?,?)',
                       (self.scope, secrets.token_bytes(32)))
            self.signing_key = db.execute('SELECT secret FROM branch_signing_keys WHERE scope=?',
                                          (self.scope,)).fetchone()[0]

    def ticket(self, id, tag):
        return hmac.new(self.signing_key, f'branch/1/{id}/{tag}/{self.state["expiresAtUnix"]}'.encode(), 'sha256').hexdigest()

    def prefix(self, id):
        return self.state['base_path'] + 'b/' + id + '/'

    def public(self, row):
        id = row['id']
        url = self.config['origin'] + self.prefix(id) + '?share=' + self.ticket(id, 'link') if row['status'] == 'ready' else None
        result = dict(id=id, name=row['name'], viewpointId=row['view_id'], status=row['status'], shareUrl=url,
                      childViewpointCount=row['child_count'], sourceViewpointExists=bool(row['source_exists']))
        stage, done, total = row['stage'] or 'queued', row['completed'] or 0, row['total'] or 0
        if row['status'] == 'ready':
            stage, done, total = 'ready', 1, 1
        if row['status'] == 'failed':
            stage, done, total = 'failed', 0, 0
        if stage == 'geometry':
            percent = 80 * done // total if total else None
        elif stage == 'packaging':
            percent = 80 + 18 * done // total if total else None
        else:
            percent = {'queued': 0, 'verifying': 98, 'uploading': 99, 'ready': 100}.get(stage)
        result['progress'] = dict(stage=stage, completed=done, total=total, percent=percent)
        if row['error']:
            result['error'] = row['error']
        return result

    def entry(self, row):
        file = self.home / row['id'] / 'branch.json'
        require(file.is_file(), 503)
        return json.loads(file.read_bytes())

    def context(self, row):
        data = self.entry(row)
        return {**data, 'id': row['id'], 'name': row['name'], 'scope': child_scope(self.scope, row['id']),
                'expiresAtUnix': row['expires'], 'base': self.prefix(row['id']),
                'cookie_name': '__Secure-viewer-branch-' + row['id'], 'cookie': self.ticket(row['id'], 'session')}

    def action(self, h, db, route, query, now):
        if route == 'branches':
            if h.command == 'POST':
                body = h.body(4096)
                require(set(body) == {'viewpointId'} and isinstance(body['viewpointId'], str) and re.fullmatch(BRANCH_ID, body['viewpointId']))
                db.execute('BEGIN IMMEDIATE')
                row = db.execute(DISPLAY + 'WHERE b.scope=? AND b.view_id=?', (self.scope, body['viewpointId'])).fetchone()
                if not row:
                    view = db.execute('SELECT id,name,payload FROM views WHERE scope=? AND id=?', (self.scope, body['viewpointId'])).fetchone()
                    require(view, 404)
                    payload = json.loads(view['payload'])
                    require(payload['binding'] == self.config['binding'], 403)
                    id = secrets.token_hex(16)
                    db.execute('INSERT INTO branches(id,scope,view_id,name,expires,status) VALUES(?,?,?,?,?,?)',
                               (id, self.scope, view['id'], view['name'], self.state['expiresAtUnix'], 'pending'))
                    db.execute('INSERT INTO branch_sources(branch_id,payload) VALUES(?,?)', (id, view['payload']))
                    row = db.execute(DISPLAY + 'WHERE b.id=?', (id,)).fetchone()
                elif row['status'] == 'failed':
                    db.execute("UPDATE branches SET status='pending',error=NULL WHERE id=?", (row['id'],))
                    db.execute('DELETE FROM branch_progress WHERE branch_id=?', (row['id'],))
                    row = db.execute(DISPLAY + 'WHERE b.id=?', (row['id'],)).fetchone()
                return (200 if row['status'] == 'ready' else 202), self.public(row), None
            require(h.command == 'GET', 405)
            rows = db.execute(DISPLAY + 'WHERE b.scope=? AND b.expires>? ORDER BY b.rowid DESC LIMIT ? OFFSET ?', (self.scope, now, *page(query)))
            return 200, {'branches': [self.public(row) for row in rows]}, None
        route_match = re.fullmatch(r'branches/(' + BRANCH_ID + r')(?:/(source-viewpoint|viewpoints)(?:/(' + BRANCH_ID + r'))?)?', route)
        require(route_match and h.command == 'GET', 404)
        id, collection, child_id = route_match.groups()
        row = db.execute(DISPLAY + 'WHERE b.scope=? AND b.id=? AND b.expires>?', (self.scope, id, now)).fetchone()
        require(row, 404)
        if not collection:
            return 200, self.public(row), None
        if collection == 'source-viewpoint':
            require(not child_id, 404)
            return 200, {'snapshot': self.source_view(db, id)}, None
        if child_id is None:
            rows = db.execute('SELECT id,username,name,created FROM views WHERE scope=? ORDER BY rowid DESC LIMIT ? OFFSET ?',
                              (child_scope(self.scope, id), *page(query)))
            return 200, {'records': [h.record(r) for r in rows]}, None
        child = db.execute('SELECT name,payload FROM views WHERE scope=? AND id=?', (child_scope(self.scope, id), child_id)).fetchone()
        require(child, 404)
        return 200, {'name': child['name'], 'snapshot': self.project(row, json.loads(child['payload']), db)}, None

    def kept_by_source(self, context):
        branch_dir = self.home / context['id']
        fed_file = branch_dir / 'federation.json'
        if fed_file.is_file():
            fed = json.loads(fed_file.read_bytes())
            sources = context['binding']['sources']
            require(len(fed['members']) == len(sources), 503)
            return {
                (src['modelId'], src['revisionId']): guids(branch_dir / 'models' / member['key'] / 'artifacts')
                for member, src in zip(fed['members'], sources)
            }
        src = context['binding']['sources'][0]
        return {(src['modelId'], src['revisionId']): guids(branch_dir / 'artifacts')}

    def validate_child(self, context, payload):
        kept_map = self.kept_by_source(context)
        refs = payload['visibility']['manualHidden'] + [r for x in payload['visibility']['tools'] for r in x['targets']]
        for r in refs:
            kept = kept_map.get((r['modelId'], r['revisionId']))
            require(kept is not None and r['sourceStableId'] in kept, 400)
        if plane_count(payload['sections']) + context['basePlaneCount'] > 24:
            raise Problem(422, 'SECTION_LIMIT')

    def source_view(self, db, branch_id):
        saved = db.execute('SELECT payload FROM branch_sources WHERE branch_id=?', (branch_id,)).fetchone()
        require(saved, 404)
        return json.loads(saved[0])

    def project(self, branch, child, db):
        parent = self.source_view(db, branch['id'])
        ctx = self.entry(branch)
        offset = ctx.get('cameraOffset') or [0, 0, 0]
        project = deepcopy(child)
        project['camera'] = {
            **child['camera'],
            'position': shift_point(child['camera']['position'], offset),
            'target': shift_point(child['camera']['target'], offset),
        }
        project['sections'] = parent['sections'] + shift_sections(child['sections'], offset)
        project['binding'] = parent['binding']

        parent_sources = parent['binding']['sources']
        visibility = project['visibility']
        parent_visibility = parent['visibility']
        parent_hidden = parent_visibility['manualHidden'] + [
            r for op in parent_visibility['tools'] if op['kind'] == 'hide' for r in op['targets']
        ]

        if len(parent_sources) == 1:
            source = parent_sources[0]
            identity = {k: source[k] for k in ('modelId', 'revisionId')}
            for v in visibility['models'] + visibility['manualHidden'] + [t for op in visibility['tools'] for t in op['targets']] + project['floor'].get('sources', []):
                v.update(identity)
            explicit = {r['sourceStableId']: r for r in visibility['manualHidden'] + parent_hidden}
            visibility['manualHidden'] = list(explicit.values())
        else:
            # Multi-model parent: preserve per-source (modelId, revisionId), mark non-surviving parent sources hidden.
            child_models = {(m['modelId'], m['revisionId']): m['visible'] for m in visibility['models']}
            visibility['models'] = [
                {
                    'modelId': s['modelId'],
                    'revisionId': s['revisionId'],
                    'visible': child_models.get((s['modelId'], s['revisionId']), False),
                }
                for s in parent_sources
            ]
            explicit = {}
            for r in visibility['manualHidden'] + parent_hidden:
                explicit[(r['modelId'], r['revisionId'], r['sourceStableId'])] = r
            visibility['manualHidden'] = list(explicit.values())

        if project['floor']['kind'] == 'all':
            project['floor'] = parent['floor']
        validate_snapshot(project, parent['binding'], self.config.get('node', '/usr/bin/node'))
        return project

    def serve(self, h):
        parts = urlsplit(h.path)
        relative = parts.path[len(self.state['base_path']):]
        m = re.fullmatch(r'b/(' + BRANCH_ID + r')/(.*)', relative)
        require(m, 404)
        id, route = m.groups()
        require('%' not in route and '\\' not in route and all(s not in ('.', '..') for s in route.split('/')), 404)
        with contextlib.closing(sqlite3.connect(self.config['db'])) as db:
            db.row_factory = sqlite3.Row
            row = db.execute("SELECT * FROM branches WHERE id=? AND scope=?", (id, self.scope)).fetchone()
        require(row, 404)
        now = int(self.state['clock']())
        require(now < min(row['expires'], self.state['expiresAtUnix']), 410)
        require(row['status'] == 'ready', 404)
        base = self.prefix(id)
        q = parse_qs(parts.query, strict_parsing=True, max_num_fields=16) if parts.query else {}
        if 'share' in q:
            require(h.command in ('GET', 'HEAD') and route in ('', 'index.html') and len(q['share']) == 1 and hmac.compare_digest(q['share'][0].encode(), self.ticket(id, 'link').encode()), 403)
            h.send_response(303)
            h.send_header('Location', base)
            h.send_header('Set-Cookie', f'__Secure-viewer-branch-{id}={self.ticket(id, "session")}; Path={base}; Max-Age={row["expires"] - now}; Secure; HttpOnly; SameSite=Lax')
            h.send_header('Content-Length', '0')
            h.end_headers()
            return
        jar = SimpleCookie()
        try:
            jar.load(h.headers.get('Cookie', ''))
        except CookieError:
            raise Problem(403)
        token = jar.get('__Secure-viewer-branch-' + id)
        require(token and hmac.compare_digest(token.value.encode(), self.ticket(id, 'session').encode()), 403)
        if route == 'team/branch-context' and h.command == 'GET':
            ctx = self.context(row)
            payload = {
                'mode': ctx.get('mode', 'single'),
                'name': ctx['name'],
                'binding': ctx['binding'],
                'initialSnapshot': ctx['initialSnapshot'],
            }
            if 'geometryUnit' in ctx:
                payload['geometryUnit'] = ctx['geometryUnit']
            h.respond(200, payload)
            return
        if route.startswith('team/'):
            require(h.command in ('GET', 'POST', 'DELETE'), 405)
            require(route != 'team/branches' and not route.startswith('team/branches/'), 403)
            h.team(self.context(row))
            return
        require(h.command in ('GET', 'HEAD'), 405)
        if route == 'share-bootstrap.js':
            text = self.state['bootstrap'].decode().replace('const basePath = ' + json.dumps(self.state['base_path']), 'const basePath = ' + json.dumps(base))
            if os.environ.get('ZHUOYU_BRANCH_COS') == '1':
                text += '\n' + Path(__file__).with_name('branch-cos-fallback.js').read_text()
            return self.send(h, text.encode(), 'application/javascript; charset=utf-8')
        if route in ('', 'index.html'):
            html = (self.static / 'index.html').read_text()
            meta = f'<meta name="zhuoyu-viewer-access-expires-at" content="{row["expires"]}"><meta name="zhuoyu-viewer-server-now" content="{now}"><script src="./share-bootstrap.js"></script>'
            require('<head>' in html, 503)
            title = row['name'] if row['name'].endswith('视点') else row['name'] + '视点'
            html = re.sub(r'<title>.*?</title>', lambda _: '<title>' + html_text.escape(title) + '</title>', html, count=1, flags=re.I | re.S)
            return self.send(h, html.replace('<head>', '<head>' + meta, 1).encode(), 'text/html; charset=utf-8')

        branch_dir = self.home / id
        fed_file = branch_dir / 'federation.json'
        is_fed = fed_file.is_file()
        file = None
        if is_fed and route == 'assets/federation.json':
            file = fed_file
        elif is_fed:
            m_fed = MODEL_ARTIFACT.fullmatch(route)
            if m_fed and ARTIFACT.fullmatch(m_fed[2]):
                member_key, asset = m_fed[1], m_fed[2]
                file = branch_dir / 'models' / member_key / 'artifacts' / asset
                cos_name = f'models/{member_key}/assets/{asset}'
                require(file.is_file(), 404)
                local = bool(q.get('delivery') == ['local'])
                if h.command == 'GET' and not local and not h.headers.get('Range'):
                    signed = asset_url(self.config, id, cos_name, now, min(row['expires'], self.state['expiresAtUnix']))
                    if signed:
                        h.send_response(307)
                        h.send_header('Location', signed)
                        h.send_header('Content-Length', '0')
                        h.end_headers()
                        return
        else:
            m_single = SINGLE_PREFIX.fullmatch(route)
            asset = m_single[1] if m_single else ''
            local = bool(ARTIFACT.fullmatch(asset) and q.get('delivery') == ['local'])
            if ARTIFACT.fullmatch(asset):
                file = branch_dir / 'artifacts' / asset
                require(file.is_file(), 404)
                if h.command == 'GET' and not local and not h.headers.get('Range'):
                    signed = asset_url(self.config, id, asset, now, min(row['expires'], self.state['expiresAtUnix']))
                    if signed:
                        h.send_response(307)
                        h.send_header('Location', signed)
                        h.send_header('Content-Length', '0')
                        h.end_headers()
                        return

        if file is None:
            if route == 'fragments-worker.mjs':
                candidate = self.static / 'fragments-worker.mjs'
                file = candidate if candidate.is_file() else (self.static / 'assets/ui/fragments-worker.mjs')
            else:
                require(STATIC.fullmatch(route), 404)
                file = self.static / route

        require(file.is_file(), 404)
        mime = {'.js': 'application/javascript', '.mjs': 'application/javascript', '.frag': 'application/octet-stream', '.json': 'application/json'}.get(file.suffix, mimetypes.guess_type(file)[0] or 'application/octet-stream')
        local_range_allowed = (route != 'assets/federation.json') and q.get('delivery') == ['local']
        compressible = file.suffix.lower() in COMPRESSIBLE
        with file.open('rb') as stream:
            size = os.fstat(stream.fileno()).st_size
            byte_range = h.headers.get('Range') if local_range_allowed else None
            if byte_range:
                start = re.fullmatch(r'bytes=([0-9]{1,16})-', byte_range)
                if not start or int(start[1]) >= size:
                    h.send_response(416)
                    h.send_header('Content-Range', 'bytes */' + str(size))
                    h.send_header('Content-Length', '0')
                    h.end_headers()
                    return
                offset = int(start[1])
                stream.seek(offset)
                h.send_response(206)
                h.send_header('Content-Range', f'bytes {offset}-{size - 1}/{size}')
                size -= offset
                compress = False
            else:
                compress = size >= 512 and compressible and accepts_gzip(h.headers.get('Accept-Encoding', ''))
                h.send_response(200)
            h.send_header('Content-Type', mime)
            if compressible:
                h.send_header('Vary', 'Accept-Encoding')
            if compress:
                h.send_header('Content-Encoding', 'gzip')
            else:
                h.send_header('Content-Length', str(size))
            h.end_headers()
            if h.command != 'HEAD':
                if compress:
                    compressor = zlib.compressobj(4, zlib.DEFLATED, 16 + zlib.MAX_WBITS)
                    while chunk := stream.read(65536):
                        encoded = compressor.compress(chunk)
                        if encoded:
                            h.wfile.write(encoded)
                    flushed = compressor.flush()
                    if flushed:
                        h.wfile.write(flushed)
                else:
                    shutil.copyfileobj(stream, h.wfile, 65536)

    def send(self, h, data, mime):
        compress = len(data) >= 512 and accepts_gzip(h.headers.get('Accept-Encoding', ''))
        payload = gzip.compress(data, compresslevel=4, mtime=0) if compress else data
        h.send_response(200)
        h.send_header('Content-Type', mime)
        h.send_header('Vary', 'Accept-Encoding')
        if compress:
            h.send_header('Content-Encoding', 'gzip')
        h.send_header('Content-Length', str(len(payload)))
        h.end_headers()
        if h.command != 'HEAD':
            h.wfile.write(payload)
