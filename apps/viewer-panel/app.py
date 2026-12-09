"""Standalone Mac Viewer panel. Start with this file on the conversion host."""
from __future__ import annotations

import fcntl
import hashlib
import io
import json
import logging
import os
import secrets
import tempfile
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlencode, urlsplit

import qrcode
from flask import Flask, Response, abort, jsonify, redirect, request, send_from_directory
from qrcode.image.svg import SvgPathFillImage
from werkzeug.exceptions import HTTPException
from werkzeug.middleware.dispatcher import DispatcherMiddleware
from waitress import serve

from catalog import Catalog, Processor
from converter import convert_ifc
from datahub import DataHub
from public_share import COOKIE, ShareGrants, exchange_share, load_share_key
from storage import CosStorage

HERE = Path(__file__).resolve().parent


def utc(stamp):
    return datetime.fromtimestamp(stamp, timezone.utc).isoformat() if stamp is not None else None


def share_grants(catalog):
    configured = os.environ.get('VIEWER_SHARE_KEY_FILE')
    key_path = Path(configured).expanduser() if configured else catalog.root / 'share.key'
    if not configured and not key_path.exists():
        with os.fdopen(os.open(key_path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), 'wb') as key:
            key.write(secrets.token_bytes(32))
    return ShareGrants(load_share_key(key_path))


def create_app(catalog, processor, datahub, origin, project_id=None, viewer_dir=None, share_origin=None, grants=None):
    app = Flask(__name__, static_folder=None)
    app.config['MAX_CONTENT_LENGTH'] = int(os.environ.get('VIEWER_MAX_IFC_BYTES', 2 * 1024**3))
    share_origin = share_origin or origin
    for endpoint in (origin, share_origin):
        parts = urlsplit(endpoint)
        if (parts.username or parts.password or parts.path or parts.query or parts.fragment or not parts.hostname
            or not (parts.scheme == 'https' or (parts.scheme == 'http' and parts.hostname in ('127.0.0.1','localhost','::1')))):
            raise ValueError('面板和分享地址必须是完整 HTTPS 来源，本机可使用回环 HTTP')
    secure = urlsplit(share_origin).scheme == 'https'
    viewer_dir = Path(viewer_dir or HERE / 'viewer-dist')
    now = catalog.clock
    grants = grants or share_grants(catalog)

    def employee():
        return datahub.employee(request.headers.get('Cookie',''))

    def owned(model_id):
        actor = employee()
        row = catalog.model(model_id)
        if row is None or row['owner'] != actor['id']:
            abort(404, '模型不存在')
        return row

    def describe(row):
        state = row['status']
        if state == 'ready' and not catalog.ready(row):
            state = 'expired'
        return dict(id=row['id'], name=row['name'], status=state, sizeBytes=row['size'],
                    createdAt=utc(row['created']), expiresAt=utc(row['expires']), error=row['error'])

    def share_data(row, model):
        ticket = grants.issue(model['id'], model['name'], json.loads(model['geometry_unit'] or 'null'),
                              model['expires'], row['expires'], row['token'])
        base = share_origin + request.script_root + '/p/' + row['model'] + '/'
        return dict(id=row['id'], url=base + '?' + urlencode({'share': ticket}),
                    createdAt=utc(row['created']), expiresAt=utc(row['expires']),
                    qrUrl=f"{request.script_root}/api/models/{row['model']}/shares/{row['id']}/qr.svg")

    def preview_access(model_id):
        token = request.cookies.get(COOKIE)
        if token is not None:
            proof = grants.verify(token, model_id, now())
            grant = catalog.grant(model_id, proof['nonce']) if proof else None
            if grant is None:
                abort(403, '分享已失效，请重新打开有效的完整分享链接')
            row = catalog.model(model_id)
        else:
            row = owned(model_id)
            grant = None
        if not catalog.ready(row):
            abort(410, '模型尚未就绪或保留期已结束')
        return row, grant

    @app.before_request
    def verify_origin():
        if request.method not in ('GET','HEAD','OPTIONS') and request.headers.get('Origin') != origin:
            abort(403, '请从当前面板发起操作')

    @app.after_request
    def response_headers(response):
        response.headers['Cache-Control'] = 'private, no-store'
        response.headers['Referrer-Policy'] = 'no-referrer'
        response.headers['X-Content-Type-Options'] = 'nosniff'
        return response

    @app.errorhandler(HTTPException)
    def http_error(exc):
        if request.path.startswith('/p/') and request.accept_mimetypes.best == 'text/html':
            return Response(exc.description, status=exc.code, mimetype='text/plain')
        return jsonify(error=exc.description, message=exc.description), exc.code

    @app.get('/')
    def panel():
        return send_from_directory(HERE/'web', 'index.html')

    @app.get('/<any("panel.css","panel.js","brand.png"):name>')
    def panel_asset(name):
        return send_from_directory(HERE/'web', name)

    @app.get('/viewer-static/<path:name>')
    def viewer_static(name):
        return send_from_directory(viewer_dir, name)

    @app.route('/api/collaboration/<path:path>', methods=['GET','POST','PATCH','PUT','DELETE'])
    def upstream(path):
        return datahub.proxy('/api/collaboration/' + path)

    @app.get('/api/session')
    def session():
        return jsonify(user=employee())

    @app.get('/api/models')
    def list_models():
        return jsonify(models=[describe(row) for row in catalog.models(employee()['id'])])

    @app.post('/api/models')
    def upload():
        owner = employee()['id']
        if processor.storage is None:
            abort(503, 'COS 尚未配置，暂时无法接收模型')
        name = (request.args.get('name') or '').strip()
        if (not name.lower().endswith('.ifc') or len(name)>240 or any(c in name for c in ('/','\\'))
            or any(ord(c)<32 for c in name)):
            abort(400, '请选择 IFC 模型文件')
        if request.mimetype != 'application/octet-stream':
            abort(415, '请上传 IFC 原始文件')
        with tempfile.NamedTemporaryFile(dir=catalog.jobs, prefix='upload-', delete=False) as stream:
            temp = Path(stream.name)
        try:
            digest = hashlib.sha256()
            size = 0
            with temp.open('wb') as out:
                while block := request.stream.read(1024 * 1024):
                    digest.update(block)
                    size += len(block)
                    out.write(block)
            if not size:
                abort(400, 'IFC 文件为空')
            row, added = catalog.add(temp, owner, project_id or '', name, digest.hexdigest(), size)
        finally:
            temp.unlink(missing_ok=True)
        if added:
            processor.wake.set()
        return jsonify(model=describe(row), reused=not added), 202 if added else 200

    @app.get('/api/models/<model_id>/preview')
    def own_preview(model_id):
        if not catalog.ready(owned(model_id)):
            abort(409, '模型尚未就绪或保留期已结束')
        path = request.script_root + '/p/' + model_id + '/'
        res = redirect(path, 303)
        res.delete_cookie(COOKIE, path=path, secure=secure, httponly=True, samesite='Lax')
        return res

    @app.route('/api/models/<model_id>/shares', methods=['GET','POST'])
    def shares(model_id):
        row = owned(model_id)
        if not catalog.ready(row):
            abort(410, '模型尚未就绪或保留期已结束')
        if request.method == 'GET':
            return jsonify(shares=[share_data(s,row) for s in catalog.shares(model_id)])
        opts = request.get_json()
        days = opts.get('days') if isinstance(opts,dict) else None
        if type(days) is not int or not 1<=days<=30 or type(opts.get('qr',False)) is not bool:
            abort(400, '分享期限须为 1 到 30 天的整数')
        result = catalog.create_share(model_id,row['owner'],days)
        if result is None:
            abort(410, '模型保留期已结束')
        return jsonify(share_data(result,row)), 201

    @app.get('/api/models/<model_id>/shares/<share_id>/qr.svg')
    def qr(model_id, share_id):
        model = owned(model_id)
        if not catalog.ready(model):
            abort(410, '模型保留期已结束')
        row = next((r for r in catalog.shares(model_id) if r['id']==share_id), None)
        if row is None:
            abort(404, '分享已失效')
        image = qrcode.make(share_data(row,model)['url'], image_factory=SvgPathFillImage, border=4)
        output = io.BytesIO()
        image.save(output)
        return Response(output.getvalue(),mimetype='image/svg+xml')

    @app.get('/p/<model_id>/')
    def viewer(model_id):
        if 'share' in request.args:
            return exchange_share(grants, model_id, secure, now())
        preview_access(model_id)
        return send_from_directory(viewer_dir,'index.html')

    @app.get('/p/<model_id>/context.json')
    def context(model_id):
        row,grant = preview_access(model_id)
        project = row['project'] if grant is None and row['project'] else None
        if project and not datahub.has_project(request.headers.get('Cookie',''), project):
            project = None
        return jsonify(title=row['name'],projectId=project,geometryUnit=json.loads(row['geometry_unit'] or 'null'),
                       expiresAtUnix=grant['expires'] if grant else row['expires'],serverNowUnix=int(now()))

    @app.get('/p/<model_id>/assets/<path:name>')
    def asset(model_id,name):
        row,grant = preview_access(model_id)
        if not catalog.has_asset(model_id,name):
            abort(404, '模型资源不存在')
        if not processor.storage:
            abort(503, 'COS 暂不可用')
        until = min(row['expires'], grant['expires']) if grant else row['expires']
        return redirect(processor.storage.signed_get(model_id,name,until,method=request.method),307)

    return app


def mount(app, prefix):
    if not prefix:
        return app
    import re
    if not re.fullmatch(r'(?:/[a-zA-Z0-9_-]+)+',prefix):
        raise ValueError('面板路径格式无效')
    dispatcher = DispatcherMiddleware(Response('页面不存在',status=404), {prefix: app})
    def route(environ, start_response):
        if environ.get('PATH_INFO') == prefix:
            return redirect(prefix + '/',308)(environ,start_response)
        return dispatcher(environ,start_response)
    return route


if __name__ == '__main__':
    os.umask(0o077)
    port = int(os.environ.get('VIEWER_PANEL_PORT', '18783'))
    origin = os.environ.get('VIEWER_PANEL_ORIGIN', f'http://127.0.0.1:{port}').rstrip('/')
    project = os.environ.get('VIEWER_DATAHUB_PROJECT_ID') or None
    root = Path(os.environ.get('VIEWER_PANEL_STATE', '~/Library/Application Support/Zhuoyu/viewer-panel')).expanduser()
    root.mkdir(mode=0o700, parents=True, exist_ok=True)
    lock = (root/'service.lock').open('a')
    try:
        fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
    except BlockingIOError:
        raise SystemExit('该面板状态目录已有服务运行')
    try:
        storage = CosStorage.from_env()
    except ValueError as err:
        logging.warning('%s',err)
        storage = None
    upstream = DataHub(os.environ.get('VIEWER_DATAHUB_URL','http://127.0.0.1:8080'), origin, project)
    catalog = Catalog(root)
    processor = Processor(catalog,storage,convert_ifc)
    app = create_app(catalog,processor,upstream,origin,project,share_origin=os.environ.get('VIEWER_SHARE_ORIGIN'))
    if storage:
        processor.start()
    serve(mount(app,os.environ.get('VIEWER_PANEL_PREFIX','')), host=os.environ.get('VIEWER_PANEL_BIND','127.0.0.1'),
          port=port, threads=8, max_request_body_size=app.config['MAX_CONTENT_LENGTH'])
