"""Serve the existing Viewer and signed, model-scoped COS reads without the Mac."""
from __future__ import annotations

import hashlib
import math
import os
import re
import stat
import time
from pathlib import Path

from flask import Flask, Response, abort, jsonify, redirect, request, send_from_directory
from itsdangerous import BadData, URLSafeSerializer
from werkzeug.exceptions import HTTPException
from werkzeug.middleware.dispatcher import DispatcherMiddleware

from storage import CosStorage, MODEL_ID, artifact_name

COOKIE = 'viewer_panel_share'
HERE = Path(__file__).resolve().parent


def load_share_key(path):
    path = Path(path).expanduser()
    info = path.lstat()
    if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
        raise ValueError('分享签名密钥文件必须为当前用户的私有普通文件')
    key = path.read_bytes()
    if len(key) < 32:
        raise ValueError('分享签名密钥至少需要 32 字节')
    return key


class ShareGrants:
    def __init__(self, key: bytes):
        if not isinstance(key, bytes) or len(key) < 32:
            raise ValueError('分享签名密钥至少需要 32 字节')
        self.serializer = URLSafeSerializer(key, salt='zhuoyu.viewer-panel.public-share.v1',
                                           signer_kwargs={'key_derivation':'hmac', 'digest_method':hashlib.sha256})

    def issue(self, model_id, name, geometry_unit, model_expires, share_expires, nonce) -> str:
        if not isinstance(model_id, str) or not MODEL_ID.fullmatch(model_id):
            raise ValueError('分享的模型标识无效')
        if (not isinstance(name, str) or not 1 <= len(name) <= 240
                or any(char in '/\\' or ord(char) < 32 for char in name)):
            raise ValueError('分享的模型名称无效')
        if (type(model_expires) is not int or type(share_expires) is not int
                or not 0 < share_expires <= model_expires):
            raise ValueError('分享期限应位于模型保留期内')
        if not isinstance(nonce, str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,96}',nonce):
            raise ValueError('分享标识无效')
        unit = None
        if geometry_unit is not None:
            if not isinstance(geometry_unit, dict):
                raise ValueError('几何单位无效')
            scale = geometry_unit.get('metersPerUnit')
            symbol = geometry_unit.get('symbol')
            checksum = geometry_unit.get('fragmentSha256')
            if (geometry_unit.get('evidence') != 'CONVERTER_GEOMETRY_FRAME'
                    or not isinstance(symbol, str) or not re.fullmatch(r'[\w.µμ′″-]{1,24}',symbol)
                    or type(scale) not in (float,int) or not math.isfinite(scale) or scale <= 0
                    or not isinstance(checksum,str) or not re.fullmatch(r'[0-9a-f]{64}',checksum)):
                raise ValueError('几何单位无效')
            # Only conversion evidence is public. Never serialize file paths or a full catalog row.
            unit = dict(evidence='CONVERTER_GEOMETRY_FRAME', symbol=symbol, metersPerUnit=scale,
                        fragmentSha256=checksum)
        return self.serializer.dumps(dict(modelId=model_id, name=name, geometryUnit=unit,
                                          modelExpiresAtUnix=model_expires, expiresAtUnix=share_expires, nonce=nonce))

    def verify(self, token, model_id, now):
        if not isinstance(token,str) or not 0 < len(token) <= 4096:
            return None
        # SHA-256 produces 43 unpadded base64url characters; its last two bits
        # are padding. Reject alternate spellings of the same signed link.
        if not re.fullmatch(r'[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]', token.rpartition('.')[2]):
            return None
        try:
            grant = self.serializer.loads(token)
        except BadData:
            return None
        if (not isinstance(grant,dict) or grant.get('modelId') != model_id
                or type(grant.get('expiresAtUnix')) is not int
                or type(grant.get('modelExpiresAtUnix')) is not int
                or not now < grant['expiresAtUnix'] <= grant['modelExpiresAtUnix']):
            return None
        return grant


def exchange_share(grants, model_id, secure, now):
    """Exchange a signed URL for an HttpOnly cookie on this model's exact path."""
    tokens = request.args.getlist('share')
    token = tokens[0] if len(tokens) == 1 else None
    grant = grants.verify(token, model_id, now)
    if grant is None:
        abort(403, '分享无效或已到期，请联系分享人')
    path = f'{request.script_root}/p/{model_id}/'
    response = redirect(path, 303)
    response.set_cookie(COOKIE, token, max_age=grant['expiresAtUnix']-int(now),
                        path=path, secure=secure, httponly=True, samesite='Lax')
    return response


def create_public_app(storage, grants, viewer_dir, secure=True, clock=time.time):
    app = Flask(__name__, static_folder=None)
    viewer_dir = Path(viewer_dir).resolve()

    def read_grant(model_id):
        grant = grants.verify(request.cookies.get(COOKIE), model_id, clock())
        if grant is None:
            abort(403, '请使用有效的完整分享链接打开模型')
        return grant

    @app.get('/p/<model_id>/')
    def viewer(model_id):
        if 'share' in request.args:
            return exchange_share(grants,model_id,secure,clock())
        read_grant(model_id)
        return send_from_directory(viewer_dir,'index.html')

    @app.get('/p/<model_id>/context.json')
    def context(model_id):
        grant = read_grant(model_id)
        return jsonify(title=grant['name'], projectId=None, geometryUnit=grant['geometryUnit'],
                       serverNowUnix=int(clock()), expiresAtUnix=grant['expiresAtUnix'])

    @app.get('/p/<model_id>/assets/<path:name>')
    def artifact(model_id, name):
        grant = read_grant(model_id)
        if not artifact_name(name):
            abort(404, '模型资源不存在')
        until = grant['expiresAtUnix']
        location = storage.signed_get(model_id,name,until,method=request.method)
        return redirect(location,307)

    @app.get('/viewer-static/<path:name>')
    def viewer_static(name):
        return send_from_directory(viewer_dir,name)

    @app.after_request
    def private_response(response):
        response.headers['Cache-Control'] = 'private, no-store'
        response.headers['Referrer-Policy'] = 'no-referrer'
        response.headers['X-Content-Type-Options'] = 'nosniff'
        return response

    @app.errorhandler(HTTPException)
    def error(err):
        if request.accept_mimetypes.best == 'text/html':
            return Response(err.description, status=err.code, mimetype='text/plain')
        return jsonify(error=err.description), err.code

    return app


if __name__ == '__main__':
    from waitress import serve

    key_file = os.environ.get('VIEWER_SHARE_KEY_FILE')
    if not key_file:
        raise SystemExit('请设置 VIEWER_SHARE_KEY_FILE')
    app = create_public_app(CosStorage.from_env(), ShareGrants(load_share_key(key_file)),
                            os.environ.get('VIEWER_DIST_DIR', HERE/'viewer-dist'))
    prefix = os.environ.get('VIEWER_PANEL_PREFIX','')
    if prefix:
        if not re.fullmatch(r'(?:/[a-zA-Z0-9_-]+)+',prefix):
            raise SystemExit('VIEWER_PANEL_PREFIX 应为不带末尾斜线的路径')
        app = DispatcherMiddleware(Response(status=404), {prefix:app})
    serve(app, host='127.0.0.1', port=int(os.environ.get('VIEWER_SHARE_PORT','18784')))
