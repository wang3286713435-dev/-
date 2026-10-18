#!/usr/bin/env python3
"""HTTP acceptance for Collab M2 against an isolated unified backend."""

from __future__ import annotations

from datetime import datetime, timezone
from hashlib import sha256
from pathlib import Path
from urllib.parse import urlencode, urlsplit
import http.client
import json
import os
import secrets


BASE = urlsplit(os.environ.get("CFM_BASE_URL", "http://127.0.0.1:18184"))
PROJECT_ID = int(os.environ["CFM_PROJECT_ID"])
ROOT_DIRECTORY_ID = os.environ["CFM_ROOT_DIRECTORY_ID"]
ROOT_ROW_VERSION = int(os.environ["CFM_ROOT_ROW_VERSION"])
WORKSPACE_TOKEN = os.environ.get("CFM_WORKSPACE_TOKEN", "").strip()
CSRF = os.environ["CFM_CSRF_TOKEN"]
ORIGIN = os.environ.get("CFM_ORIGIN", "https://collab.zhuoyusmart.top")
COOKIE_FILE = Path(os.environ["CFM_COOKIE_FILE"])
RUN_ID = os.environ.get("CFM_RUN_ID", secrets.token_hex(6))


def load_cookie() -> str:
    pairs = []
    for line in COOKIE_FILE.read_text(encoding="utf-8").splitlines():
        if line.startswith("#HttpOnly_"):
            fields = line.split("\t")
        elif line and not line.startswith("#"):
            fields = line.split("\t")
        else:
            continue
        if len(fields) >= 7:
            pairs.append(f"{fields[5]}={fields[6]}")
    if not pairs:
        raise SystemExit("isolated Collab cookie is missing")
    return "; ".join(pairs)


COOKIE = load_cookie()
PASS = 0


def request(method: str, path: str, body=None, headers=None):
    connection = http.client.HTTPConnection(BASE.hostname, BASE.port, timeout=120)
    request_headers = {
        "Accept": "application/json",
        "Cookie": COOKIE,
        "Origin": ORIGIN,
    }
    if WORKSPACE_TOKEN:
        request_headers["X-Collaboration-Session"] = WORKSPACE_TOKEN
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
            f"{method} {path} expected {status}/{code}, got "
            f"{actual_status}/{actual_code}"
        )
    if status == 200 and response_headers.get("cache-control") != "no-store":
        raise AssertionError(f"{method} {path} omitted Cache-Control: no-store")
    return payload.get("data")


def passed(label: str):
    global PASS
    PASS += 1
    print(f"  [PASS] {label}")


def assert_no_coordinates(value, path="data"):
    forbidden = {
        "databaseid", "internalid", "internalfileid", "directoryrecordid",
        "bucket", "objectkey", "storageuri", "naspath", "logicalpath",
    }
    if isinstance(value, dict):
        for key, child in value.items():
            normalized = "".join(character for character in key.lower() if character.isalnum())
            if normalized in forbidden:
                raise AssertionError(f"forbidden response field at {path}.{key}")
            assert_no_coordinates(child, f"{path}.{key}")
    elif isinstance(value, list):
        for index, child in enumerate(value):
            assert_no_coordinates(child, f"{path}[{index}]")


def upload_file(base: str, directory_id: str, directory_version: int, name: str, content: bytes):
    digest = sha256(content).hexdigest()
    session = require(
        "POST", f"{base}/uploads",
        {"entries": [{
            "targetDirectoryId": directory_id,
            "expectedTargetRowVersion": directory_version,
            "requestedRelativePath": "",
            "originalName": name,
            "contentType": "text/plain",
            "declaredSizeBytes": len(content),
            "declaredChecksum": digest,
        }]},
        {"Idempotency-Key": f"upload-{RUN_ID}-{name}"},
    )
    session_id = session["sessionId"]
    require(
        "PUT", f"{base}/uploads/{session_id}/entries/1/parts/1", content,
        {
            "Content-Type": "application/octet-stream",
            "X-Upload-Content-Type": "text/plain",
            "X-Upload-Part-Checksum": digest,
            "Content-Length": str(len(content)),
        },
    )
    final = require("POST", f"{base}/uploads/{session_id}/entries/1:finalize")
    if final["state"] != "AVAILABLE":
        raise AssertionError(f"ordinary upload ended in {final['state']}")


base = f"/api/collaboration/projects/{PROJECT_ID}/files-v2"

model_payload = {
    "entries": [{
        "targetDirectoryId": ROOT_DIRECTORY_ID,
        "expectedTargetRowVersion": ROOT_ROW_VERSION,
        "requestedRelativePath": "",
        "originalName": f"model-{RUN_ID}.ifc",
        "contentType": "application/octet-stream",
        "declaredSizeBytes": 16,
        "declaredChecksum": "a" * 64,
    }]
}
require(
    "POST", f"{base}/uploads", model_payload,
    {"Idempotency-Key": f"model-extension-{RUN_ID}"},
    status=422, code="FILE_MODEL_UPLOAD_REQUIRES_MODEL_CONTEXT",
)
model_payload["entries"][0].update({
    "originalName": f"ordinary-{RUN_ID}.txt", "contentType": "application/ifc",
})
require(
    "POST", f"{base}/uploads", model_payload,
    {"Idempotency-Key": f"model-mime-{RUN_ID}"},
    status=422, code="FILE_MODEL_UPLOAD_REQUIRES_MODEL_CONTEXT",
)
passed("普通 Collab 上传按扩展名和权威 MIME 双重拒绝模型")

directory = require(
    "POST", f"{base}/directories",
    {
        "parentDirectoryId": ROOT_DIRECTORY_ID,
        "name": f"M2-{RUN_ID}",
        "expectedParentRowVersion": ROOT_ROW_VERSION,
    },
    {"Idempotency-Key": f"m2-directory-{RUN_ID}"},
)
directory_id = directory["resource"]["identity"]["directoryId"]
directory_version = int(directory["resource"]["rowVersion"])
content_v1 = f"M2 immutable V1 {RUN_ID}\n".encode("utf-8")
file_name = f"versioned-{RUN_ID}.txt"
upload_file(base, directory_id, directory_version, file_name, content_v1)
entries = require("GET", f"{base}/directories/{directory_id}/entries?limit=100")
file_item = next(item for item in entries["items"] if item["name"] == file_name)
file_id = file_item["access"]["identity"]["fileId"]

versions_v1 = require("GET", f"{base}/files/{file_id}/versions")
assert len(versions_v1["items"]) == 1 and versions_v1["items"][0]["current"] is True
first_revision = versions_v1["items"][0]["revisionId"]
file_version = int(versions_v1["fileRowVersion"])
passed("普通文件首个不可变版本可由 Collab 查询")

content_v2 = f"M2 immutable V2 {RUN_ID}\n".encode("utf-8")
checksum_v2 = sha256(content_v2).hexdigest()
version_session = require(
    "POST", f"{base}/files/{file_id}/versions/uploads",
    {
        "expectedFileRowVersion": file_version,
        "contentType": "text/plain",
        "declaredSizeBytes": len(content_v2),
        "declaredChecksum": checksum_v2,
    },
    {"Idempotency-Key": f"version-upload-{RUN_ID}"},
)
version_session_id = version_session["sessionId"]
require(
    "PUT", f"{base}/uploads/{version_session_id}/entries/1/parts/1", content_v2,
    {
        "Content-Type": "application/octet-stream",
        "X-Upload-Content-Type": "text/plain",
        "X-Upload-Part-Checksum": checksum_v2,
        "Content-Length": str(len(content_v2)),
    },
)
version_final = require(
    "POST", f"{base}/uploads/{version_session_id}/entries/1:finalize"
)
assert version_final["state"] == "AVAILABLE"
versions_v2 = require("GET", f"{base}/files/{file_id}/versions")
assert len(versions_v2["items"]) == 2
assert sum(1 for item in versions_v2["items"] if item["current"]) == 1
second_revision = next(item["revisionId"] for item in versions_v2["items"] if item["current"])
assert first_revision != second_revision
passed("上传新版本保留旧修订且只有一个 current")

switched = require(
    "POST", f"{base}/files/{file_id}/revisions/{first_revision}:switch-current",
    {"expectedFileRowVersion": int(versions_v2["fileRowVersion"])},
)
assert switched["resource"]["identity"]["fileId"] == file_id
versions_switched = require("GET", f"{base}/files/{file_id}/versions")
assert versions_switched["currentRevisionId"] == first_revision
assert next(item for item in versions_switched["items"] if item["revisionId"] == first_revision)["current"]
passed("普通文件可用 rowVersion 原子切换 current，旧版本仍不可变")

stale_switch_version = int(versions_v2["fileRowVersion"])
require(
    "POST", f"{base}/files/{file_id}/revisions/{second_revision}:switch-current",
    {"expectedFileRowVersion": stale_switch_version},
    status=409, code="FILE_CONCURRENT_MODIFICATION",
)
passed("迟到版本切换以稳定并发错误关闭失败")

copy_task = require(
    "POST", f"{base}/directories/{directory_id}:copy",
    {
        "targetDirectoryId": ROOT_DIRECTORY_ID,
        "targetName": f"M2-copy-{RUN_ID}",
        "expectedSourceRowVersion": directory_version,
        "expectedTargetRowVersion": ROOT_ROW_VERSION,
    },
    {"Idempotency-Key": f"directory-copy-{RUN_ID}"},
)
assert copy_task["taskType"] == "DIRECTORY_COPY" and copy_task["state"] == "PENDING"
copy_polled = require("GET", f"{base}/tasks/{copy_task['taskId']}")
assert copy_polled["action"] == "COPY" and copy_polled["cancellable"] is True
copy_cancelled = require(
    "POST", f"{base}/tasks/{copy_task['taskId']}:cancel",
    {"expectedRowVersion": copy_polled["rowVersion"]},
)
assert copy_cancelled["state"] == "CANCELLED"
passed("目录后台复制冻结源快照，Worker 关闭时可安全取消")

batch = require(
    "POST", f"{base}/batch",
    {
        "action": "MOVE",
        "targetDirectoryId": ROOT_DIRECTORY_ID,
        "expectedTargetRowVersion": ROOT_ROW_VERSION,
        "items": [{
            "resourceType": "FILE",
            "resourceId": file_id,
            "targetName": None,
            "expectedRowVersion": int(versions_switched["fileRowVersion"]),
        }],
    },
    {"Idempotency-Key": f"batch-move-{RUN_ID}"},
)
assert batch["action"] == "MOVE" and len(batch["items"]) == 1
assert batch["items"][0]["state"] == "PENDING"
batch_task = require("GET", f"{base}/tasks/{batch['taskId']}")
assert batch_task["action"] == "MOVE" and len(batch_task["items"]) == 1
assert batch_task["items"][0]["state"] == "PENDING"
batch_cancelled = require(
    "POST", f"{base}/tasks/{batch['taskId']}:cancel",
    {"expectedRowVersion": batch_task["rowVersion"]},
)
assert batch_cancelled["state"] == "CANCELLED"
passed("批量任务返回逐项状态，并按冻结动作权限取消")

zip_task = require(
    "POST", f"{base}/zip-tasks",
    {"selections": [{
        "resourceType": "FILE",
        "resourceId": file_id,
        "revisionId": first_revision,
        "expectedRowVersion": int(versions_switched["fileRowVersion"]),
    }]},
    {"Idempotency-Key": f"zip-{RUN_ID}"},
)
assert zip_task["taskType"] == "ZIP" and zip_task["state"] == "PENDING"
expires_at = datetime.fromisoformat(zip_task["expiresAt"].replace("Z", "+00:00"))
assert 23 * 3600 < (expires_at - datetime.now(timezone.utc)).total_seconds() <= 24 * 3600
require(
    "POST", f"{base}/zip-tasks/{zip_task['taskId']}/download-tickets",
    status=409, code="FILE_ZIP_NOT_READY",
)
zip_cancelled = require(
    "POST", f"{base}/tasks/{zip_task['taskId']}:cancel",
    {"expectedRowVersion": zip_task["rowVersion"]},
)
assert zip_cancelled["state"] == "CANCELLED"
passed("ZIP 固定 revision、24 小时保留且未完成不能签发下载票据")

changes = require("GET", f"{base}/changes?{urlencode({'limit': 100})}")
cursor_expiry = datetime.fromisoformat(changes["cursorExpiresAt"].replace("Z", "+00:00"))
assert (cursor_expiry - datetime.now(timezone.utc)).total_seconds() >= 7 * 24 * 3600 - 60
assert changes["requiresFullRefresh"] is False
passed("项目变化游标至少保留七天并显式返回全量刷新信号")

require(
    "GET", f"/api/collaboration/projects/{PROJECT_ID + 99999}/files-v2/root",
    status=401, code="COLLAB_SESSION_EXPIRED",
)
passed("同一 workspace token 跨项目使用关闭失败")

for value in (
    versions_switched, copy_task, batch, batch_task, zip_task, changes,
):
    assert_no_coordinates(value)
passed("M2 响应保持 opaque 身份且不泄露 NAS/对象存储/数据库定位")

print(f"COLLAB-FILE-MANAGER-M2 HTTP result: PASS={PASS} FAIL=0")
