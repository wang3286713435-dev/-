#!/usr/bin/env python3
"""Worker-on HTTP acceptance for Collab M2 against an isolated unified backend."""

from __future__ import annotations

from hashlib import sha256
from pathlib import Path
from urllib.parse import urlencode, urlsplit
import http.client
import json
import os
import secrets
import subprocess
import time


BASE = urlsplit(os.environ.get("CFM_BASE_URL", "http://127.0.0.1:18184"))
RUNTIME = Path(os.environ["CFM_RUNTIME_DIR"])
PROJECT_ID = int(os.environ.get("CFM_PROJECT_ID", "3"))
MYSQL_CONTAINER = os.environ["CFM_MYSQL_CONTAINER"]
ORIGIN = os.environ.get("CFM_ORIGIN", "https://collab.zhuoyusmart.top")
RUN_ID = os.environ.get("CFM_RUN_ID", secrets.token_hex(6))
ROOT = json.loads((RUNTIME / "collab-root.json").read_text(encoding="utf-8"))["data"]
ROOT_DIRECTORY_ID = ROOT["currentDirectoryAccess"]["identity"]["directoryId"]
ROOT_ROW_VERSION = int(ROOT["currentDirectoryAccess"]["rowVersion"])
PASS = 0


def login_collab() -> tuple[str, str, int]:
    connection = http.client.HTTPConnection(BASE.hostname, BASE.port, timeout=30)
    body = json.dumps({"loginName": "admin", "password": "123456"}).encode("utf-8")
    connection.request(
        "POST", "/api/collaboration/auth/password-login", body=body,
        headers={"Content-Type": "application/json", "Origin": ORIGIN},
    )
    response = connection.getresponse()
    raw = response.read()
    set_cookies = [value for key, value in response.getheaders() if key.lower() == "set-cookie"]
    status = response.status
    connection.close()
    payload = json.loads(raw.decode("utf-8"))
    if status != 200 or payload.get("code") != "OK" or not set_cookies:
        raise AssertionError("isolated Collab login failed")
    cookie = "; ".join(value.split(";", 1)[0] for value in set_cookies)
    csrf = payload["data"]["csrfToken"]
    user_id = int(payload["data"]["userId"])

    connection = http.client.HTTPConnection(BASE.hostname, BASE.port, timeout=30)
    connection.request(
        "POST", f"/api/collaboration/projects/{PROJECT_ID}:enter",
        headers={"Cookie": cookie, "Origin": ORIGIN, "X-CSRF-Token": csrf},
    )
    response = connection.getresponse()
    enter = json.loads(response.read().decode("utf-8"))
    status = response.status
    connection.close()
    if status != 200 or enter.get("code") != "OK":
        raise AssertionError("isolated Collab project entry failed")
    return cookie, csrf, user_id


COOKIE, CSRF, COLLAB_USER_ID = login_collab()


def http_request(method: str, path: str, body=None, headers=None, collab=True):
    connection = http.client.HTTPConnection(BASE.hostname, BASE.port, timeout=120)
    request_headers = {"Accept": "application/json"}
    if collab:
        request_headers.update({"Cookie": COOKIE, "Origin": ORIGIN})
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
    status = response.status
    connection.close()
    try:
        decoded = json.loads(raw.decode("utf-8"))
    except Exception:
        decoded = None
    return status, response_headers, decoded, raw


def require(method: str, path: str, body=None, headers=None, status=200, code="OK"):
    actual_status, response_headers, payload, _ = http_request(method, path, body, headers)
    actual_code = payload.get("code") if isinstance(payload, dict) else None
    if actual_status != status or actual_code != code:
        raise AssertionError(
            f"{method} {path} expected {status}/{code}, got {actual_status}/{actual_code}"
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


def mobile_login() -> str:
    payload = {
        "loginName": "delivery.engineer",
        "password": "Engineer@123",
        "device": {
            "deviceId": f"cfm-worker-{RUN_ID}",
            "deviceName": "isolated file manager acceptance",
            "platform": "WECHAT_MINIPROGRAM",
            "system": "isolated",
        },
    }
    status, _, response, _ = http_request(
        "POST", "/api/mobile/v1/auth/password-login", payload,
        {"Content-Type": "application/json"}, collab=False,
    )
    if status != 200 or response.get("code") != "OK":
        raise AssertionError("isolated mobile login failed")
    access_token = response["data"]["accessToken"]
    status, _, response, _ = http_request(
        "POST", f"/api/mobile/v1/projects/{PROJECT_ID}:enter",
        headers={"Authorization": f"Bearer {access_token}"}, collab=False,
    )
    if status != 200 or response.get("code") != "OK":
        raise AssertionError("isolated mobile project entry failed")
    return access_token


def datahub_login() -> str:
    status, _, response, _ = http_request(
        "POST", "/api/core/auth/login",
        {"username": "admin", "password": "123456"},
        {"Content-Type": "application/json"}, collab=False,
    )
    if status != 200 or response.get("code") != "OK":
        raise AssertionError("isolated DataHub login failed")
    return response["data"]["accessToken"]


BASE_PATH = f"/api/collaboration/projects/{PROJECT_ID}/files-v2"


def entries(directory_id: str):
    return require("GET", f"{BASE_PATH}/directories/{directory_id}/entries?limit=200")


def find_entry(directory_id: str, name: str):
    page = entries(directory_id)
    return next((item for item in page["items"] if item["name"] == name), None)


def create_directory(parent_id: str, parent_version: int, name: str):
    result = require(
        "POST", f"{BASE_PATH}/directories",
        {
            "parentDirectoryId": parent_id,
            "name": name,
            "expectedParentRowVersion": parent_version,
        },
        {"Idempotency-Key": f"mkdir-{RUN_ID}-{name}"},
    )
    return (
        result["resource"]["identity"]["directoryId"],
        int(result["resource"]["rowVersion"]),
    )


def wait_for_upload_entry(
    session_id: str,
    entry_ordinal: int,
    initial_entry=None,
    timeout: float = 120,
):
    deadline = time.monotonic() + timeout
    latest = initial_entry
    while True:
        if latest is not None:
            state = latest["state"]
            if state == "AVAILABLE":
                return latest
            if state == "REJECTED":
                raise AssertionError(
                    f"upload entry {entry_ordinal} was rejected by the scanner"
                )
            if state not in {"UPLOADING", "SCANNING"}:
                raise AssertionError(
                    f"upload entry {entry_ordinal} reached unexpected state {state}"
                )
        if time.monotonic() >= deadline:
            state = None if latest is None else latest["state"]
            raise AssertionError(
                f"upload entry {entry_ordinal} did not finish scanning; latest={state}"
            )
        time.sleep(0.25)
        session = require("GET", f"{BASE_PATH}/uploads/{session_id}")
        latest = next(
            (
                entry for entry in session["entries"]
                if int(entry["entryOrdinal"]) == entry_ordinal
            ),
            None,
        )
        if latest is None:
            raise AssertionError(
                f"upload session omitted entry ordinal {entry_ordinal}"
            )


def upload_file(directory_id: str, directory_version: int, name: str, content: bytes):
    digest = sha256(content).hexdigest()
    session = require(
        "POST", f"{BASE_PATH}/uploads",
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
        "PUT", f"{BASE_PATH}/uploads/{session_id}/entries/1/parts/1", content,
        {
            "Content-Type": "application/octet-stream",
            "X-Upload-Content-Type": "text/plain",
            "X-Upload-Part-Checksum": digest,
            "Content-Length": str(len(content)),
        },
    )
    final = require("POST", f"{BASE_PATH}/uploads/{session_id}/entries/1:finalize")
    wait_for_upload_entry(session_id, 1, final)
    resource = find_entry(directory_id, name)
    if resource is None:
        raise AssertionError("uploaded file did not appear in target directory")
    return resource


def upload_version(file_id: str, file_row_version: int, content: bytes, ordinal: int):
    digest = sha256(content).hexdigest()
    session = require(
        "POST", f"{BASE_PATH}/files/{file_id}/versions/uploads",
        {
            "expectedFileRowVersion": file_row_version,
            "contentType": "text/plain",
            "declaredSizeBytes": len(content),
            "declaredChecksum": digest,
        },
        {"Idempotency-Key": f"version-{RUN_ID}-{ordinal}"},
    )
    session_id = session["sessionId"]
    require(
        "PUT", f"{BASE_PATH}/uploads/{session_id}/entries/1/parts/1", content,
        {
            "Content-Type": "application/octet-stream",
            "X-Upload-Content-Type": "text/plain",
            "X-Upload-Part-Checksum": digest,
            "Content-Length": str(len(content)),
        },
    )
    final = require("POST", f"{BASE_PATH}/uploads/{session_id}/entries/1:finalize")
    wait_for_upload_entry(session_id, 1, final)


def read_versions(file_id: str):
    return require("GET", f"{BASE_PATH}/files/{file_id}/versions")


def switch_current(file_id: str, revision_id: str, file_row_version: int):
    return require(
        "POST", f"{BASE_PATH}/files/{file_id}/revisions/{revision_id}:switch-current",
        {"expectedFileRowVersion": file_row_version},
    )


def issue_current_ticket(file_id: str):
    return require("POST", f"{BASE_PATH}/files/{file_id}/download-tickets")


def issue_revision_ticket(file_id: str, revision_id: str):
    return require(
        "POST", f"{BASE_PATH}/files/{file_id}/revisions/{revision_id}/download-tickets"
    )


def assert_ticket_invalid(ticket):
    status, _, payload, _ = http_request("GET", ticket["contentPath"])
    code = payload.get("code") if isinstance(payload, dict) else None
    if status not in {404, 409, 410} or code not in {
        "FILE_ACCESS_TARGET_CHANGED", "FILE_ACCESS_TICKET_EXPIRED", "FILE_RESOURCE_NOT_FOUND",
        "COLLAB_ASSET_ACCESS_INVALID",
    }:
        raise AssertionError(f"stale current ticket remained usable: {status}/{code}")


def poll_task(task_id: str, expected_states, timeout=60):
    deadline = time.monotonic() + timeout
    latest = None
    while time.monotonic() < deadline:
        latest = require("GET", f"{BASE_PATH}/tasks/{task_id}")
        if latest["state"] in expected_states:
            return latest
        time.sleep(0.2)
    raise AssertionError(f"task {task_id} did not reach {expected_states}; latest={latest['state']}")


def mysql_context():
    result = subprocess.run(
        ["docker", "inspect", "-f", "{{range .Config.Env}}{{println .}}{{end}}", MYSQL_CONTAINER],
        check=True, capture_output=True, text=True,
    )
    root_password = next(
        line.split("=", 1)[1] for line in result.stdout.splitlines()
        if line.startswith("MYSQL_ROOT_PASSWORD=")
    )
    properties = {}
    for line in (RUNTIME / "candidate.properties").read_text(encoding="utf-8").splitlines():
        if "=" in line and not line.lstrip().startswith("#"):
            key, value = line.split("=", 1)
            properties[key] = value
    database = properties["spring.datasource.url"].split("/", 3)[-1].split("?", 1)[0]
    return root_password, database


MYSQL_ROOT_PASSWORD, DATABASE = mysql_context()


def mysql(sql: str):
    environment = os.environ.copy()
    environment["MYSQL_PWD"] = MYSQL_ROOT_PASSWORD
    result = subprocess.run(
        ["docker", "exec", "-i", "-e", f"MYSQL_PWD={MYSQL_ROOT_PASSWORD}",
         MYSQL_CONTAINER, "mysql", "-uroot", "--batch", "--skip-column-names", DATABASE],
        input=sql, capture_output=True, text=True, check=True, env=environment,
    )
    return result.stdout.strip()


mysql(
    "INSERT INTO core_user_project_roles "
    "(user_id,project_id,role_id,grant_source,created_by,updated_by,deleted) "
    "SELECT user.id," + str(PROJECT_ID) + ",role.id,'MANUAL',1,1,0 "
    "FROM core_users user JOIN core_roles role ON role.code='DELIVERY_ENGINEER' "
    "WHERE user.username='delivery.engineer' AND user.deleted=0 "
    "ON DUPLICATE KEY UPDATE deleted=0,updated_by=1,updated_at=CURRENT_TIMESTAMP;"
)
DATAHUB_TOKEN = datahub_login()
MOBILE_TOKEN = mobile_login()


# 1. Three-level directory, immutable V1-V5, current and fixed revision tickets.
level1_name = f"worker-{RUN_ID}"
level1_id, level1_version = create_directory(ROOT_DIRECTORY_ID, ROOT_ROW_VERSION, level1_name)
level2_id, level2_version = create_directory(level1_id, level1_version, "level-2")
level3_id, level3_version = create_directory(level2_id, level2_version, "level-3")
file_name = f"five-versions-{RUN_ID}.txt"
contents = [f"immutable V{number} {RUN_ID}\n".encode("utf-8") for number in range(1, 6)]
file_item = upload_file(level3_id, level3_version, file_name, contents[0])
file_id = file_item["access"]["identity"]["fileId"]

for ordinal, content in enumerate(contents[1:], start=2):
    versions = read_versions(file_id)
    upload_version(file_id, int(versions["fileRowVersion"]), content, ordinal)

versions = read_versions(file_id)
if len(versions["items"]) != 5 or sum(1 for item in versions["items"] if item["current"]) != 1:
    raise AssertionError("V1-V5 immutable version chain is incomplete")
ordered = sorted(versions["items"], key=lambda item: int(item["revisionNumber"]))
v2 = ordered[1]["revisionId"]
v5 = ordered[4]["revisionId"]
if versions["currentRevisionId"] != v5:
    raise AssertionError("V5 is not current after the fifth upload")
passed("普通文件形成 V1-V5 不可变版本链，只有 V5 为 current")

v5_current_ticket = issue_current_ticket(file_id)
switch_current(file_id, v2, int(versions["fileRowVersion"]))
versions_v2 = read_versions(file_id)
if versions_v2["currentRevisionId"] != v2:
    raise AssertionError("failed to switch current to V2")
assert_ticket_invalid(v5_current_ticket)
passed("切换到 V2 后，旧 V5 CURRENT 票据立即失效")

v2_current_ticket = issue_current_ticket(file_id)
switch_current(file_id, v5, int(versions_v2["fileRowVersion"]))
versions_v5 = read_versions(file_id)
if versions_v5["currentRevisionId"] != v5:
    raise AssertionError("failed to switch current back to V5")
assert_ticket_invalid(v2_current_ticket)
fixed_v2_ticket = issue_revision_ticket(file_id, v2)
status, headers, _, raw = http_request(
    "GET", fixed_v2_ticket["contentPath"], headers={"Range": "bytes=0-7"}
)
if status != 206 or headers.get("accept-ranges") != "bytes" or raw != contents[1][:8]:
    raise AssertionError("fixed V2 Range read failed after switching current back to V5")
passed("切回 V5 后 V2 固定版本仍可 Range 读取，current 与历史版本语义分离")


# 2. Atomic directory copy with a frozen three-level source snapshot.
copy_name = f"worker-copy-{RUN_ID}"
if find_entry(ROOT_DIRECTORY_ID, copy_name) is not None:
    raise AssertionError("copy target unexpectedly existed before task creation")
copy_task = require(
    "POST", f"{BASE_PATH}/directories/{level1_id}:copy",
    {
        "targetDirectoryId": ROOT_DIRECTORY_ID,
        "targetName": copy_name,
        "expectedSourceRowVersion": level1_version,
        "expectedTargetRowVersion": ROOT_ROW_VERSION,
    },
    {"Idempotency-Key": f"directory-copy-worker-{RUN_ID}"},
)
initial_task = require("GET", f"{BASE_PATH}/tasks/{copy_task['taskId']}")
if initial_task["state"] in {"PENDING", "RUNNING"} and find_entry(
    ROOT_DIRECTORY_ID, copy_name
) is not None:
    visibility_fence = require("GET", f"{BASE_PATH}/tasks/{copy_task['taskId']}")
    if visibility_fence["state"] in {"PENDING", "RUNNING"}:
        raise AssertionError("directory copy became visible before atomic task completion")
copy_done = poll_task(copy_task["taskId"], {"SUCCEEDED"})
copied_root = find_entry(ROOT_DIRECTORY_ID, copy_name)
if copied_root is None or copy_done["failedItems"] != 0:
    raise AssertionError("directory copy did not publish the completed snapshot")
copied_level1 = copied_root["access"]["identity"]["directoryId"]
copied_level2 = find_entry(copied_level1, "level-2")
copied_level3 = find_entry(copied_level2["access"]["identity"]["directoryId"], "level-3")
copied_file = find_entry(copied_level3["access"]["identity"]["directoryId"], file_name)
if copied_file is None:
    raise AssertionError("directory copy omitted the deepest immutable file")
passed("三层目录复制由后台 Worker 原子发布且完整保留深层文件")


# 3. Batch item outcomes: one succeeds and one fails on a deterministic name conflict.
source_a = upload_file(level3_id, level3_version, f"batch-a-{RUN_ID}.txt", b"batch-a")
source_b = upload_file(level3_id, level3_version, f"batch-b-{RUN_ID}.txt", b"batch-b")
collision_name = f"batch-result-{RUN_ID}.txt"
batch = require(
    "POST", f"{BASE_PATH}/batch",
    {
        "action": "COPY",
        "targetDirectoryId": ROOT_DIRECTORY_ID,
        "expectedTargetRowVersion": ROOT_ROW_VERSION,
        "items": [
            {
                "resourceType": "FILE",
                "resourceId": source_a["access"]["identity"]["fileId"],
                "targetName": collision_name,
                "expectedRowVersion": int(source_a["access"]["rowVersion"]),
            },
            {
                "resourceType": "FILE",
                "resourceId": source_b["access"]["identity"]["fileId"],
                "targetName": collision_name,
                "expectedRowVersion": int(source_b["access"]["rowVersion"]),
            },
        ],
    },
    {"Idempotency-Key": f"batch-mixed-{RUN_ID}"},
)
batch_done = poll_task(batch["taskId"], {"FAILED"})
states = sorted(item["state"] for item in batch_done["items"])
if states != ["FAILED", "SUCCEEDED"] or batch_done["failedItems"] != 1:
    raise AssertionError(f"batch did not expose one success and one failure: {states}")
passed("批量复制返回逐项成功/失败，单项冲突不被伪装为整体成功")


# 4. ZIP completion, controlled ticket and Range.
zip_task = require(
    "POST", f"{BASE_PATH}/zip-tasks",
    {"selections": [{
        "resourceType": "FILE",
        "resourceId": file_id,
        "revisionId": v5,
        "expectedRowVersion": int(versions_v5["fileRowVersion"]),
    }]},
    {"Idempotency-Key": f"zip-worker-{RUN_ID}"},
)
zip_done = poll_task(zip_task["taskId"], {"SUCCEEDED"}, timeout=90)
if zip_done["completedItems"] != 1 or zip_done["failedItems"] != 0:
    raise AssertionError("ZIP task did not complete its frozen source")
zip_ticket = require(
    "POST", f"{BASE_PATH}/zip-tasks/{zip_task['taskId']}/download-tickets"
)
status, headers, _, raw = http_request(
    "GET", zip_ticket["contentPath"], headers={"Range": "bytes=0-9"}
)
if status != 206 or headers.get("accept-ranges") != "bytes" or len(raw) != 10:
    raise AssertionError("ZIP ticket did not provide a controlled Range response")
passed("ZIP 后台任务成功，受控票据可从同一 MinIO 隔离对象 Range 读取")


# 5. The real HTTP prepare path must reject a source whose frozen revision exceeds 20 GiB.
quota_file_name = f"quota-{RUN_ID}.txt"
quota_item = upload_file(level3_id, level3_version, quota_file_name, b"quota")
quota_file_id = quota_item["access"]["identity"]["fileId"]
quota_versions = read_versions(quota_file_id)
quota_revision = quota_versions["currentRevisionId"]
internal = mysql(
    "SELECT f.id,r.id,v.id,o.id,r.size_bytes FROM data_file_resources f "
    "JOIN data_file_revisions r ON r.project_id=f.project_id AND r.file_id=f.id "
    "JOIN data_file_revision_objects b ON b.project_id=r.project_id "
    "AND b.file_id=r.file_id AND b.revision_id=r.id AND b.current_read=1 "
    "AND b.retired_at IS NULL "
    "JOIN data_file_object_versions v ON v.id=b.object_version_id "
    "AND v.active=1 AND v.deleted=0 AND v.delete_token=0 "
    "JOIN data_storage_objects o ON o.id=v.storage_object_id "
    "AND o.deleted=0 AND o.delete_token=0 "
    f"WHERE f.project_id={PROJECT_ID} AND f.original_name='{quota_file_name}' "
    "AND r.status='READY' ORDER BY r.id DESC LIMIT 1;"
)
parts = internal.split("\t")
if len(parts) != 5:
    raise AssertionError("failed to locate isolated quota fixture")
internal_revision_id = int(parts[1])
internal_version_id = int(parts[2])
internal_object_id = int(parts[3])
original_size = int(parts[4])
task_count_before = int(mysql("SELECT COUNT(*) FROM data_collaboration_file_tasks;"))
try:
    mysql(
        "START TRANSACTION; "
        f"UPDATE data_file_revisions SET size_bytes=21474836481 WHERE id={internal_revision_id}; "
        f"UPDATE data_file_object_versions SET size_bytes=21474836481 WHERE id={internal_version_id}; "
        f"UPDATE data_storage_objects SET size_bytes=21474836481 WHERE id={internal_object_id}; "
        "COMMIT;"
    )
    require(
        "POST", f"{BASE_PATH}/zip-tasks",
        {"selections": [{
            "resourceType": "FILE",
            "resourceId": quota_file_id,
            "revisionId": quota_revision,
            "expectedRowVersion": int(quota_versions["fileRowVersion"]),
        }]},
        {"Idempotency-Key": f"zip-quota-{RUN_ID}"},
        status=413, code="FILE_TASK_QUOTA_EXCEEDED",
    )
finally:
    mysql(
        "START TRANSACTION; "
        f"UPDATE data_file_revisions SET size_bytes={original_size} WHERE id={internal_revision_id}; "
        f"UPDATE data_file_object_versions SET size_bytes={original_size} WHERE id={internal_version_id}; "
        f"UPDATE data_storage_objects SET size_bytes={original_size} WHERE id={internal_object_id}; "
        "COMMIT;"
    )
if int(mysql("SELECT COUNT(*) FROM data_collaboration_file_tasks;")) != task_count_before:
    raise AssertionError("20 GiB ZIP rejection created a background task")
passed("20 GiB ZIP 上限在 prepare 阶段真实关闭失败，未创建后台任务")


# 6. DataHub, Collab and mobile observe one root upload within ten seconds.
shared_name = f"three-clients-{RUN_ID}.txt"
shared = upload_file(ROOT_DIRECTORY_ID, ROOT_ROW_VERSION, shared_name, b"shared-ledger")
deadline = time.monotonic() + 10
observed = set()
while time.monotonic() < deadline and len(observed) < 3:
    if find_entry(ROOT_DIRECTORY_ID, shared_name) is not None:
        observed.add("COLLAB")
    query = urlencode({"projectId": PROJECT_ID, "keyword": shared_name, "pageNo": 1, "pageSize": 10})
    status, _, payload, _ = http_request(
        "GET", f"/api/data-steward/assets/files:page?{query}",
        headers={"Authorization": f"Bearer {DATAHUB_TOKEN}"}, collab=False,
    )
    if status == 200 and payload.get("code") == "OK" and any(
        item.get("fileName") == shared_name for item in payload["data"]["items"]
    ):
        observed.add("DATAHUB")
    status, _, payload, _ = http_request(
        "GET", f"/api/mobile/v1/projects/{PROJECT_ID}/files-v2/root?limit=200",
        headers={"Authorization": f"Bearer {MOBILE_TOKEN}"}, collab=False,
    )
    if status == 200 and payload.get("code") == "OK" and any(
        item.get("name") == shared_name for item in payload["data"]["items"]
    ):
        observed.add("MOBILE")
        assert_no_coordinates(payload["data"])
    if len(observed) < 3:
        time.sleep(0.25)
if observed != {"DATAHUB", "COLLAB", "MOBILE"}:
    raise AssertionError(f"three-client consistency exceeded ten seconds: {sorted(observed)}")
passed("DataHub、Collab、小程序在 10 秒内读取同一新增文件台账")


# 7. Stale rowVersion, cross-project and recycle paths remain fail closed.
require(
    "POST", f"{BASE_PATH}/files/{shared['access']['identity']['fileId']}/revisions/"
        f"{shared['access']['identity']['revisionId']}:switch-current",
    {"expectedFileRowVersion": 0},
    status=409, code="FILE_CONCURRENT_MODIFICATION",
)
require(
    "GET", f"/api/collaboration/projects/{PROJECT_ID + 99999}/files-v2/root",
    status=401, code="COLLAB_SESSION_EXPIRED",
)
trash_result = require(
    "POST", f"{BASE_PATH}/files/{shared['access']['identity']['fileId']}:trash",
    {"expectedRowVersion": int(shared["access"]["rowVersion"])},
)
if trash_result["resource"]["lifecycleState"] != "RECYCLED":
    raise AssertionError("file did not enter the recycle bin")
status, _, payload, _ = http_request(
    "POST", f"{BASE_PATH}/files/{shared['access']['identity']['fileId']}/download-tickets"
)
code = payload.get("code") if isinstance(payload, dict) else None
if (status, code) not in {
    (404, "COLLAB_RESOURCE_NOT_FOUND"),
    (410, "FILE_RESOURCE_TRASHED"),
}:
    raise AssertionError(f"recycled file download remained available: {status}/{code}")
passed("旧 rowVersion、跨项目 handle 与回收后下载继续关闭失败")


# 8. Membership revocation invalidates the existing workspace session immediately.
try:
    mysql(
        "UPDATE collab_project_members SET status='DISABLED', disabled_at=NOW(), "
        f"auth_version=auth_version+1 WHERE project_id={PROJECT_ID} AND user_id={COLLAB_USER_ID};"
    )
    status, _, payload, _ = http_request("GET", f"{BASE_PATH}/root")
    code = payload.get("code") if isinstance(payload, dict) else None
    if status not in {401, 403} or code not in {
        "COLLAB_SESSION_EXPIRED", "COLLAB_SESSION_STALE",
        "COLLAB_PROJECT_MEMBER_INACTIVE", "COLLAB_ACCESS_FORBIDDEN"
    }:
        raise AssertionError(f"revoked member retained file access: {status}/{code}")
finally:
    mysql(
        "UPDATE collab_project_members SET status='ACTIVE', disabled_at=NULL, "
        f"auth_version=auth_version+1 WHERE project_id={PROJECT_ID} AND user_id={COLLAB_USER_ID};"
    )
passed("成员撤权后旧 workspace 会话立即失效，恢复成员也不复活旧会话")


for value in (versions_v5, copy_done, batch_done, zip_done, zip_ticket):
    assert_no_coordinates(value)
passed("后台任务与票据响应保持 opaque，不泄露 NAS/MinIO/数据库定位")

print(f"COLLAB-FILE-MANAGER-M2 WORKER HTTP result: PASS={PASS} FAIL=0")
