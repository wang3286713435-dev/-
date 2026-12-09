import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

from flask import Flask, Response
from werkzeug.test import Client
from werkzeug.exceptions import Forbidden, Unauthorized

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from datahub import DataHub

AUTH = "/api/collaboration/auth/"
PROJECT = "/api/collaboration/projects/31"
ORIGIN = "https://panel.example.test"
LOBBY = "ZHUOYU_COLLAB_LOBBY"


class DataHubTest(unittest.TestCase):
    def setUp(self):
        self.app = Flask(__name__)
        self.hub = DataHub("https://datahub.example.test", ORIGIN, "31")
        self.client = Client(self.app, Response)
        @self.app.route("/api/collaboration/<path:tail>", methods=["GET", "HEAD", "POST", "PUT", "PATCH", "DELETE"])
        def proxy(tail):
            return self.hub.proxy("/api/collaboration/" + tail)

    def mock_upstream(self, data, status=200, extra_headers=()):
        return patch.object(self.hub, "_request", return_value=(
            status, [("Content-Type", "application/json"), *extra_headers],
            json.dumps({"code": "OK", "data": data}).encode(),
        ))

    def test_me_and_memberships_are_obtained_from_server(self):
        cookie = f"viewer_panel_lobby=employee-lobby; {LOBBY}=other-host-login; viewer-share=private-link"
        employee = {"userId":31,"username":"bob","displayName":"Bob","accountType":"COMPANY"}
        with self.mock_upstream(employee) as upstream:
            self.assertEqual(self.hub.employee(cookie), {"id":"31","name":"Bob"})
            method,path,headers,body=upstream.call_args.args
            self.assertEqual((method,path,headers["Cookie"],body),("GET",AUTH+"me",f"{LOBBY}=employee-lobby",None))
        with self.mock_upstream([{"projectId": "31"}]):
            self.assertTrue(self.hub.has_project(cookie, "31"))
        with self.mock_upstream([{"id": 44}]):
            self.assertFalse(self.hub.has_project(cookie, "31"))
        with self.mock_upstream([], status=403):
            self.assertFalse(self.hub.has_project(cookie, "31"))
        with self.mock_upstream({**employee, "accountType":"GUEST"}), self.assertRaises(Forbidden):
            self.hub.employee(cookie)
        with self.mock_upstream({},status=401), self.assertRaises(Unauthorized):
            self.hub.employee(cookie)

    def test_login_preserves_origin_cookie_flags_and_scope(self):
        flags="; Path=/api/collaboration; HttpOnly; Secure; SameSite=Lax; Max-Age=600"
        with self.mock_upstream({}, extra_headers=[("Set-Cookie",LOBBY+"=staff"+flags),("Set-Cookie","unrelated=text")]) as upstream:
            response=self.client.post(AUTH+"password-login",base_url=ORIGIN,headers={"Origin":ORIGIN,"Authorization":"Bearer ignore"},json={"loginName":"x","password":"y"})
            self.assertEqual(response.status_code,200)
            method,path,headers,body=upstream.call_args.args
            self.assertEqual((method,path,headers["Origin"]),("POST",AUTH+"password-login",ORIGIN))
            self.assertNotIn("Authorization",headers)
            cookie,=response.headers.getlist("Set-Cookie")
            for required in ("viewer_panel_lobby=staff","Path=/;","HttpOnly","Secure","SameSite=Lax","Max-Age=600"):
                self.assertIn(required,cookie)
            self.assertNotIn("Domain=",cookie)
        for action in ("password-login", "logout"):
            deleted = action == "logout"
            upstream_cookie = f"{LOBBY}={'gone' if deleted else 'staff'}; Path=/api/collaboration; Max-Age={0 if deleted else 123}; HttpOnly; Secure"
            with self.mock_upstream({}, extra_headers=[("Set-Cookie",upstream_cookie)]), self.app.test_request_context(AUTH+action, method="POST", headers={"Origin":ORIGIN}, environ_overrides={"SCRIPT_NAME":"/viewer-panel"}):
                saved = self.hub.proxy(AUTH+action).headers.get("Set-Cookie")
                self.assertIn("viewer_panel_lobby=",saved)
                self.assertIn("Path=/viewer-panel/",saved)
                self.assertNotIn(LOBBY,saved)
                if deleted: self.assertIn("Max-Age=0",saved)
        with self.mock_upstream({}) as upstream:
            for supplied in ("https://datahub.example.test","https://outside.example","null",""):
                self.assertEqual(self.client.post(AUTH+"password-login",base_url=ORIGIN,headers={"Origin":supplied}).status_code,403)
            upstream.assert_not_called()

    def test_project_records_only_with_expected_scope_csrf_and_selected_query(self):
        uuid="264729da-9fa0-432f-895b-9aef5bd3f429"
        cookie=f"viewer_panel_lobby=real; {LOBBY}=host; share=private-link"
        for method,path in [("POST",PROJECT+":enter"),("POST",PROJECT+"/viewer-records:authorize"),("PATCH",PROJECT+"/viewer-records/"+uuid),("PUT",PROJECT+"/viewer-records/"+uuid+"/image")]:
            with self.mock_upstream({}) as upstream, self.app.test_request_context(path,method=method,headers={"Origin":ORIGIN,"Cookie":cookie,"X-CSRF-Token":"key","If-Match":"2","X-Collaboration-Session":"forged"}):
                self.hub.proxy(path)
                forwarded=upstream.call_args.args[2]
                self.assertEqual(forwarded["Cookie"],LOBBY+"=real")
                self.assertEqual(forwarded["X-CSRF-Token"],"key")
                self.assertNotIn("X-Collaboration-Session",forwarded)
        with self.mock_upstream([]) as upstream:
            self.assertEqual(self.client.get(PROJECT+"/viewer-records?offset=1&limit=2").status_code,200)
            self.assertTrue(upstream.call_args.args[1].endswith("?offset=1&limit=2"))
            upstream.reset_mock()
            self.assertEqual(self.client.get(PROJECT+"/viewer-records?share=secret").status_code,400)
            for path in (PROJECT+"/members",PROJECT+"/viewer-records/id-not-uuid","/api/collaboration/projects/42/viewer-records",AUTH+"exchange"):
                self.assertEqual(self.client.get(path).status_code,404)
            self.assertEqual(self.client.get(AUTH+"password-login").status_code,405)
            upstream.assert_not_called()

    def test_upstream_redirect_and_html_are_never_embedded(self):
        for response in [(302,[("Location","https://outside.example")],b""),(200,[("Content-Type","text/html")],b"<html>")]:
            with patch.object(self.hub,"_request",return_value=response):
                self.assertEqual(self.client.get(AUTH+"me").status_code,502)
