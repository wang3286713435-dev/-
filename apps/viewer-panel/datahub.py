"""Forward the employee login and project viewpoint contracts to the configured DataHub."""
from __future__ import annotations

from contextlib import closing
import http.client
from http.cookies import SimpleCookie, CookieError
import json
import re
from urllib.parse import urlencode, urlsplit

from flask import Response, request
from werkzeug.exceptions import (
    BadGateway, BadRequest, Forbidden, MethodNotAllowed, NotFound,
    RequestEntityTooLarge, Unauthorized,
)

LOBBY = "ZHUOYU_COLLAB_LOBBY"
PANEL_COOKIE = "viewer_panel_lobby"
AUTH = "/api/collaboration/auth/"
PROJECTS = "/api/collaboration/projects/"
UUID = r"[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}"
READ = {"GET", "HEAD"}
AUTH_METHODS = {"me": READ, "password-login": {"POST"}, "csrf:bootstrap": {"POST"}, "logout": {"POST"}}
LIST_ARGS = {"bindingDigest", "offset", "limit", "includeDeleted"}


def session_headers(raw_cookie: str) -> dict:
    headers = {"Accept": "application/json"}
    parsed = SimpleCookie()
    try:
        parsed.load(raw_cookie or "")
    except CookieError:
        return headers
    lobby = parsed.get(PANEL_COOKIE)
    if lobby and lobby.value and re.fullmatch(r"[A-Za-z0-9._~-]+", lobby.value):
        headers["Cookie"] = LOBBY + "=" + lobby.value
    return headers


class DataHub:
    def __init__(self, base_url: str, public_origin: str, project_id=None):
        self.upstream = urlsplit(base_url)
        for origin in (self.upstream, urlsplit(public_origin)):
            if (not origin.hostname or origin.scheme not in ("https", "http") or origin.username is not None
                    or origin.password is not None or origin.path not in ("", "/") or origin.query or origin.fragment):
                raise ValueError("DataHub 和面板地址须为明确的 HTTP(S) 来源")
        if self.upstream.scheme == "http" and self.upstream.hostname not in {"127.0.0.1", "::1", "localhost"}:
            raise ValueError("远程 DataHub 地址须使用 HTTPS")
        self.public_origin = public_origin.rstrip("/")
        self.project_id = str(project_id) if project_id is not None and project_id != "" else None
        if self.project_id and not re.fullmatch(r"[1-9][0-9]{0,18}", self.project_id):
            raise ValueError("DataHub 项目标识无效")

    def _request(self, method, path, headers, body):
        conn_cls = http.client.HTTPSConnection if self.upstream.scheme == "https" else http.client.HTTPConnection
        try:
            with closing(conn_cls(self.upstream.hostname, self.upstream.port, timeout=20)) as conn:
                conn.request(method, path, body=body, headers=headers)
                response = conn.getresponse()
                data = response.read(8 * 1024 * 1024 + 1)
                if len(data) > 8 * 1024 * 1024:
                    raise BadGateway("DataHub 响应超出接口大小限制")
                return response.status, response.getheaders(), data
        except (OSError, http.client.HTTPException) as exc:
            raise BadGateway("DataHub 连接失败") from exc

    def _read_data(self, path, raw_cookie):
        status, _, body = self._request("GET", path, session_headers(raw_cookie), None)
        if status == 401:
            raise Unauthorized("请登录公司账号")
        if status == 403:
            raise Forbidden("当前员工无访问权限")
        if not 200 <= status < 300:
            raise BadGateway("DataHub 员工服务暂不可用")
        try:
            envelope = json.loads(body)
        except (UnicodeError, ValueError) as exc:
            raise BadGateway("DataHub 响应格式无效") from exc
        if not isinstance(envelope, dict) or envelope.get("code") != "OK" or "data" not in envelope:
            raise BadGateway("DataHub 响应格式无效")
        return envelope["data"]

    def employee(self, cookie_header: str) -> dict:
        actor = self._read_data(AUTH + "me", cookie_header)
        if not isinstance(actor, dict):
            raise BadGateway("DataHub 员工资料格式无效")
        if actor.get("accountType") != "COMPANY":
            raise Forbidden("请使用公司员工账号")
        user_id = str(actor.get("userId", ""))
        display = actor.get("displayName") or actor.get("username")
        if not re.fullmatch(r"[1-9][0-9]{0,63}", user_id) or not isinstance(display, str) or not display.strip():
            raise BadGateway("DataHub 员工资料不完整")
        return {"id": user_id, "name": display.strip()}

    def has_project(self, cookie_header: str, project_id: str) -> bool:
        if self.project_id is None or str(project_id) != self.project_id:
            return False
        try:
            records = self._read_data("/api/collaboration/me/projects", cookie_header)
        except (Forbidden, Unauthorized):
            return False
        if not isinstance(records, list):
            raise BadGateway("DataHub 项目列表格式无效")
        return any(isinstance(item, dict) and str(item.get("projectId", item.get("id"))) == self.project_id
                   for item in records)

    def proxy(self, path: str) -> Response:
        methods = None
        records = PROJECTS + (self.project_id or "") + "/viewer-records"
        if path.startswith(AUTH):
            methods = AUTH_METHODS.get(path[len(AUTH):])
        elif self.project_id:
            if path == PROJECTS + self.project_id + ":enter" or path == records + ":authorize":
                methods = {"POST"}
            elif path == records:
                methods = READ | {"POST"}
            elif path.startswith(records + "/"):
                target = re.fullmatch(UUID + r"(:restore|/image)?", path[len(records) + 1:])
                if target:
                    methods = {None: READ | {"PATCH", "DELETE"}, ":restore": {"POST"},
                               "/image": READ | {"PUT"}}[target.group(1)]
        if not methods:
            raise NotFound()
        if request.method not in methods:
            raise MethodNotAllowed(valid_methods=sorted(methods))
        if request.args:
            if path != records or request.method not in READ or not set(request.args).issubset(LIST_ARGS):
                raise BadRequest("该接口不接受此查询参数")
            path += "?" + urlencode(list(request.args.items(multi=True)))

        headers = session_headers(request.headers.get("Cookie", ""))
        body = None
        if request.method not in READ:
            origin = request.headers.get("Origin")
            if origin != self.public_origin:
                raise Forbidden("请求来源与面板地址不符")
            headers["Origin"] = origin
            for name in ("Content-Type", "X-CSRF-Token", "If-Match", "Idempotency-Key"):
                if name in request.headers:
                    headers[name] = request.headers[name]
            body = request.stream.read(4 * 1024 * 1024 + 1)
            if len(body) > 4 * 1024 * 1024:
                raise RequestEntityTooLarge()

        status, received, body = self._request(request.method, path, headers, body)
        if 300 <= status < 400:
            raise BadGateway("DataHub 返回意外重定向")
        mime = next((v.partition(";")[0].lower() for k, v in received if k.lower() == "content-type"), "")
        png = path.endswith("/image") and request.method in READ and 200 <= status < 300
        if status != 204 and mime not in ({"image/png"} if png else {"application/json", "application/problem+json"}):
            raise BadGateway("DataHub 返回意外内容格式")
        result = Response(body, status=status, mimetype=mime or "application/json")
        result.headers["Cache-Control"] = "no-store"
        result.headers["X-Content-Type-Options"] = "nosniff"
        for k, v in received:
            if k.lower() == "set-cookie" and path in (AUTH + "password-login", AUTH + "logout"):
                cookies = SimpleCookie()
                cookies.load(v)
                cookie = cookies.get(LOBBY)
                if cookie:
                    # Use a panel-only browser cookie even on a shared Collab hostname.
                    panel = SimpleCookie()
                    panel[PANEL_COOKIE] = cookie.value
                    local = panel[PANEL_COOKIE]
                    for attr in ("max-age", "expires", "samesite", "secure"):
                        if cookie[attr]:
                            local[attr] = cookie[attr]
                    local["path"] = request.script_root.rstrip("/") + "/"
                    local["httponly"] = True
                    result.headers.add("Set-Cookie", local.OutputString())
        return result
