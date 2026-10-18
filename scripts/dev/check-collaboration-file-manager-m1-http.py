#!/usr/bin/env python3
"""HTTP acceptance for the Collab M1 file-manager facade.

The caller owns the isolated app, database and object store. This script only
uses a short-lived Collab browser session and opaque handles supplied through
environment variables.
"""

from __future__ import annotations

from hashlib import sha256
from pathlib import Path
from urllib.parse import urlencode, urlsplit
import http.client
import json
import os
import secrets
import time


BASE = urlsplit(os.environ.get("CFM_BASE_URL", "http://127.0.0.1:18184"))
PROJECT_ID = int(os.environ["CFM_PROJECT_ID"])
PARENT_DIRECTORY_ID = os.environ["CFM_PARENT_DIRECTORY_ID"]
PARENT_ROW_VERSION = int(os.environ["CFM_PARENT_ROW_VERSION"])
CSRF = os.environ["CFM_CSRF_TOKEN"]
ORIGIN = os.environ.get("CFM_ORIGIN", "https://collab.zhuoyusmart.top")
COOKIE_FILE = Path(os.environ["CFM_COOKIE_FILE"])
RUN_ID = os.environ.get("CFM_RUN_ID", secrets.token_hex(6))

cookie_pairs = []
for line in COOKIE_FILE.read_text(encoding="utf-8").splitlines():
    if line.startswith("#HttpOnly_"):
        fields = line.split("\t")
        if len(fields) >= 7:
            cookie_pairs.append(f"{fields[5]}={fields[6]}")
    elif line and not line.startswith("#"):
        fields = line.split("\t")
        if len(fields) >= 7:
            cookie_pairs.append(f"{fields[5]}={fields[6]}")
cookie_header = "; ".join(cookie_pairs)
if not cookie_header:
    raise SystemExit("isolated Collab cookie is missing")

passes = 0


def request(method: str, path: str, body=None, headers=None):
    connection = http.client.HTTPConnection(BASE.hostname, BASE.port, timeout=60)
    request_headers = {
        "Accept": "application/json",
        "Cookie": cookie_header,
        "Origin": ORIGIN,
    }
    if method in {"POST", "PUT", "PATCH", "DELETE"}:
        request_headers["X-CSRF-Token"] = CSRF
    if headers:
        request_headers.update(headers)
    payload = body
    if isinstance(body, (dict, list)):
        payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
        request_headers["Content-Type"] = "application/json"
    connection.request(method, path, body=payload, headers=request_headers)
    response = connection.getresponse()
    raw = response.read()
    response_headers = {key.lower(): value for key, value in response.getheaders()}
    connection.close()
    try:
        decoded = json.loads(raw.decode("utf-8"))
    except Exception:
        decoded = {"code": "NON_JSON"}
    return response.status, response_headers, decoded


def require(method: str, path: str, body=None, headers=None, status=200, code="OK"):
    actual_status, response_headers, payload = request(method, path, body, headers)
    actual_code = payload.get("code") if isinstance(payload, dict) else None
    if actual_status != status or actual_code != code:
        raise AssertionError(
            f"{method} {path} expected {status}/{code}, got {actual_status}/{actual_code}"
        )
    if status == 200 and response_headers.get("cache-control") != "no-store":
        raise AssertionError(f"{method} {path} omitted Cache-Control: no-store")
    return payload.get("data")


def passed(label: str):
    global passes
    passes += 1
    print(f"  [PASS] {label}")


def forbidden_fields(value, path="data"):
    forbidden = {
        "id", "databaseid", "internalid", "internalfileid", "directoryrecordid",
        "bucket", "objectkey", "storageuri", "naspath", "logicalpath",
    }
    if isinstance(value, dict):
        for key, child in value.items():
            normalized = "".join(character for character in key.lower() if character.isalnum())
            if normalized in forbidden:
                raise AssertionError(f"forbidden response field at {path}.{key}")
            forbidden_fields(child, f"{path}.{key}")
    elif isinstance(value, list):
        for index, child in enumerate(value):
            forbidden_fields(child, f"{path}[{index}]")


base = f"/api/collaboration/projects/{PROJECT_ID}/files-v2"
baseline_changes = require("GET", f"{base}/changes?limit=100")
assert baseline_changes["items"] == []
baseline_cursor = baseline_changes["nextCursor"]
directory_key = f"cfm-dir-{RUN_ID}"
create_body = {
    "parentDirectoryId": PARENT_DIRECTORY_ID,
    "name": f"M1-{RUN_ID}",
    "expectedParentRowVersion": PARENT_ROW_VERSION,
}
created = require(
    "POST", f"{base}/directories", create_body,
    {"Idempotency-Key": directory_key},
)
created_repeat = require(
    "POST", f"{base}/directories", create_body,
    {"Idempotency-Key": directory_key},
)
directory_id = created["resource"]["identity"]["directoryId"]
directory_version = int(created["resource"]["rowVersion"])
assert directory_id == created_repeat["resource"]["identity"]["directoryId"]
passed("创建目录幂等重试复用同一 opaque directoryId")

require(
    "POST", f"{base}/directories",
    {**create_body, "name": f"M1-conflict-{RUN_ID}"},
    {"Idempotency-Key": directory_key},
    status=409,
    code="FILE_IDEMPOTENCY_CONFLICT",
)
passed("同一幂等键绑定不同目录请求返回稳定 409")

require(
    "PATCH", f"{base}/directories/{directory_id}/name",
    {"name": f"M1-stale-{RUN_ID}", "expectedRowVersion": directory_version + 1},
    status=409,
    code="FILE_CONCURRENT_MODIFICATION",
)
renamed = require(
    "PATCH", f"{base}/directories/{directory_id}/name",
    {"name": f"M1-renamed-{RUN_ID}", "expectedRowVersion": directory_version},
)
directory_version = int(renamed["resource"]["rowVersion"])
passed("旧 rowVersion 拒绝，当前 rowVersion 完成目录改名")

target = require(
    "POST", f"{base}/directories",
    {
        "parentDirectoryId": PARENT_DIRECTORY_ID,
        "name": f"M1-target-{RUN_ID}",
        "expectedParentRowVersion": PARENT_ROW_VERSION,
    },
    {"Idempotency-Key": f"cfm-target-{RUN_ID}"},
)
target_id = target["resource"]["identity"]["directoryId"]
target_version = int(target["resource"]["rowVersion"])
renamed = require(
    "POST", f"{base}/directories/{directory_id}:move",
    {
        "targetDirectoryId": target_id,
        "expectedRowVersion": directory_version,
        "expectedTargetRowVersion": target_version,
    },
)
directory_version = int(renamed["resource"]["rowVersion"])
passed("目录同项目移动通过共享逻辑目录服务完成")

content = (f"Collab M1 upload {RUN_ID}\n" * 4096).encode("utf-8")
checksum = sha256(content).hexdigest()
prepared = require(
    "POST", f"{base}/uploads",
    {"entries": [{
        "targetDirectoryId": directory_id,
        "expectedTargetRowVersion": directory_version,
        "requestedRelativePath": "",
        "originalName": f"upload-{RUN_ID}.txt",
        "contentType": "text/plain",
        "declaredSizeBytes": len(content),
        "declaredChecksum": checksum,
    }]},
    {"Idempotency-Key": f"cfm-upload-{RUN_ID}"},
)
session_id = prepared["sessionId"]
part_path = f"{base}/uploads/{session_id}/entries/1/parts/1"
part_headers = {
    "Content-Type": "application/octet-stream",
    "X-Upload-Content-Type": "text/plain",
    "X-Upload-Part-Checksum": checksum,
    "Content-Length": str(len(content)),
}
first_part = require("PUT", part_path, content, part_headers)
repeat_part = require("PUT", part_path, content, part_headers)
assert first_part["partNumber"] == 1 and repeat_part["idempotent"] is True
paused = require("POST", f"{base}/uploads/{session_id}:pause")
assert paused["state"] == "PAUSED"
read_back = require("GET", f"{base}/uploads/{session_id}")
assert read_back["entries"][0]["receivedPartNumbers"] == [1]
resumed = require("POST", f"{base}/uploads/{session_id}:resume")
assert resumed["state"] == "UPLOADING"
completed = require("POST", f"{base}/uploads/{session_id}/entries/1:finalize")
for _ in range(60):
    if completed["state"] == "AVAILABLE":
        break
    if completed["state"] in {"FAILED", "CANCELLED", "EXPIRED", "SKIPPED"}:
        raise AssertionError(f"upload reached terminal state {completed['state']}")
    time.sleep(0.5)
    completed = require("GET", f"{base}/uploads/{session_id}")["entries"][0]
assert completed["state"] == "AVAILABLE"
passed("Collab 会话完成分片幂等、暂停、进度读取、恢复和安全提交")

entries = require("GET", f"{base}/directories/{directory_id}/entries?limit=100")
uploaded = next(item for item in entries["items"] if item["name"] == f"upload-{RUN_ID}.txt")
file_id = uploaded["access"]["identity"]["fileId"]
file_version = int(uploaded["access"]["rowVersion"])
assert {"RENAME", "MOVE", "COPY", "TRASH"} <= set(uploaded["access"]["allowedActions"])
passed("上传文件立即从共享台账读取并返回实时 M1 allowedActions")

copied = require(
    "POST", f"{base}/files/{file_id}:copy",
    {
        "targetDirectoryId": target_id,
        "targetName": f"copy-{RUN_ID}.txt",
        "expectedSourceRowVersion": file_version,
        "expectedTargetRowVersion": target_version,
    },
    {"Idempotency-Key": f"cfm-copy-{RUN_ID}"},
)
copy_file_id = copied["resource"]["identity"]["fileId"]
copied_repeat = require(
    "POST", f"{base}/files/{file_id}:copy",
    {
        "targetDirectoryId": target_id,
        "targetName": f"copy-{RUN_ID}.txt",
        "expectedSourceRowVersion": file_version,
        "expectedTargetRowVersion": target_version,
    },
    {"Idempotency-Key": f"cfm-copy-{RUN_ID}"},
)
assert copied_repeat["resource"]["identity"]["fileId"] == copy_file_id
passed("已对象化文件逻辑复制保持新 fileId，弱网重试不重复复制")

copy_version = int(copied["resource"]["rowVersion"])
trashed = require(
    "POST", f"{base}/files/{copy_file_id}:trash",
    {"reason": "M1 isolated acceptance", "expectedRowVersion": copy_version},
)
trash_entry_id = trashed["resource"]["identity"]["trashEntryId"]
trash_version = int(trashed["resource"]["rowVersion"])
trash_page = require("GET", f"{base}/trash?limit=50")
assert any(item["trashEntryId"] == trash_entry_id for item in trash_page["items"])
restored = require(
    "POST", f"{base}/trash/{trash_entry_id}:restore",
    {"expectedRowVersion": trash_version},
)
assert restored["resource"]["identity"]["fileId"] == copy_file_id
passed("文件回收、回收站分页与恢复闭环保持 opaque 身份")

changes_query = urlencode({"afterCursor": baseline_cursor, "limit": 100})
changes = require("GET", f"{base}/changes?{changes_query}")
assert changes["items"]
forbidden_fields(changes)
passed("项目变化游标返回脱敏事件，不包含数据库或存储定位")

require(
    "GET", f"/api/collaboration/projects/{PROJECT_ID + 99999}/files-v2/root",
    status=401,
    code="COLLAB_SESSION_EXPIRED",
)
passed("绑定工作区用于其他项目时以稳定会话错误关闭失败")

print(f"COLLAB-FILE-MANAGER-M1 HTTP result: PASS={passes} FAIL=0")
