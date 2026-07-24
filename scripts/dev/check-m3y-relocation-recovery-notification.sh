#!/usr/bin/env bash
# M3Y relocation recovery: stale-scan release contract and project-admin ambiguity workflow.
set -euo pipefail

INT_BE1_BASE_URL_EXPLICIT="${BASE_URL+x}"
INT_BE1_DB_CONTAINER_EXPLICIT="${DB_CONTAINER+x}"
INT_BE1_DB_NAME_EXPLICIT="${DB_NAME+x}"
INT_BE1_DB_USER_EXPLICIT="${DB_USER+x}"
INT_BE1_DB_PASSWORD_EXPLICIT="${DB_PASSWORD+x}"
ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
SCRIPT_DIR="${ROOT_DIR}/scripts/dev"
BASE_URL="${BASE_URL:-http://127.0.0.1:18184}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"
ROOT_DB_USER="${DB_ROOT_USER:-root}"
ROOT_DB_PASSWORD="${DB_ROOT_PASSWORD:-root123}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
# shellcheck source=scripts/dev/lib/int-be1-candidate-db.sh
source "${SCRIPT_DIR}/lib/int-be1-candidate-db.sh"

# Refuse all fixture SQL unless 18184/18185 is proven to own the retained isolated schema.
int_be1_bind_candidate_db

PASS=0
FAIL=0
RUN_ID="$(date +%Y%m%d%H%M%S)_$$"
PROJECT_CODE="M3Y-RELOCATION-${RUN_ID}"
PROJECT_ADMIN_USER="m3y.relocation.admin.${RUN_ID}"
PROJECT_VIEWER_USER="m3y.relocation.viewer.${RUN_ID}"
TEST_PASSWORD="M3yRelocation-${RUN_ID}"
PROJECT_ID=""
PROJECT_ADMIN_ID=""
PROJECT_VIEWER_ID=""
BATCH_ID=""
SOURCE_FILE_ID=""
CANDIDATE_A_ID=""
CANDIDATE_B_ID=""
ADMIN_TOKEN=""
PROJECT_ADMIN_TOKEN=""
PROJECT_VIEWER_TOKEN=""

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

candidate_exec() {
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_USER}" -N -B "${DB_NAME}" -e "$1"
}

root_exec() {
  docker exec -e MYSQL_PWD="${ROOT_DB_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${ROOT_DB_USER}" -N -B -e "$1"
}

json_value() {
  RESPONSE="$1" EXPR="$2" python3 - <<'PY'
import json
import os

payload = json.loads(os.environ["RESPONSE"])
scope = {
    "__builtins__": {},
    "payload": payload,
    "data": payload.get("data"),
    "len": len,
    "any": any,
    "all": all,
    "str": str,
    "int": int,
    "bool": bool,
}
value = eval(os.environ["EXPR"], scope, scope)
if value is None:
    print("")
elif isinstance(value, bool):
    print("true" if value else "false")
else:
    print(value)
PY
}

assert_ok() {
  local label="$1"
  local response="$2"
  if RESPONSE="${response}" python3 - <<'PY'
import json
import os
payload = json.loads(os.environ["RESPONSE"])
assert payload.get("code") == "OK", payload.get("code")
assert payload.get("traceId"), "traceId missing"
PY
  then
    pass "${label}"
  else
    fail "${label}"
  fi
}

assert_safe_payload() {
  local label="$1"
  local payload="$2"
  if PAYLOAD="${payload}" python3 - <<'PY'
import os
import re

payload = os.environ["PAYLOAD"]
patterns = [
    r"/Volumes(?:/|$)", r"/Users(?:/|$)", r"/private(?:/|$)", r"smb://", r"nas://",
    r'"storage_path"\s*:', r'"storagePath"\s*:', r'"storage_uri"\s*:', r'"storageUri"\s*:',
    r'"object_key"\s*:', r'"objectKey"\s*:', r'"bucket"\s*:', r'"password"\s*:',
    r'"secret"\s*:', r"\bselect\s+.+\s+from\b", r"\binsert\s+into\b",
    r"\bupdate\s+.+\s+set\b", r"\bdelete\s+from\b", r"raw db row", r"raw row",
]
for pattern in patterns:
    if re.search(pattern, payload, re.IGNORECASE | re.DOTALL):
        raise AssertionError(pattern)
PY
  then
    pass "${label}"
  else
    fail "${label}"
  fi
}

login() {
  local username="$1"
  local password="$2"
  local response
  response="$(curl -fsS --connect-timeout 3 --max-time 30 -X POST \
    "${BASE_URL}/api/core/auth/login" \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"${username}\",\"password\":\"${password}\"}")"
  json_value "${response}" "data['accessToken']"
}

cleanup() {
  if [[ -n "${PROJECT_ID}" ]]; then
    candidate_exec "
      DELETE FROM core_notifications
      WHERE notification_code LIKE 'STORAGE_RELOCATION_AMBIGUITY:PROJECT:${PROJECT_ID}:%';
      DELETE FROM core_audit_logs
      WHERE project_id=${PROJECT_ID}
         OR actor_user_id IN (${PROJECT_ADMIN_ID:-0},${PROJECT_VIEWER_ID:-0});
      DELETE FROM data_storage_reconciliation_items WHERE project_id=${PROJECT_ID};
      DELETE FROM data_storage_reconciliation_batches WHERE project_id=${PROJECT_ID};
      DELETE FROM data_file_resources WHERE project_id=${PROJECT_ID};
      DELETE FROM core_user_project_roles WHERE project_id=${PROJECT_ID};
      DELETE FROM core_projects WHERE id=${PROJECT_ID};
      DELETE FROM core_users WHERE id IN (${PROJECT_ADMIN_ID:-0},${PROJECT_VIEWER_ID:-0});
    " >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT

printf 'M3Y relocation recovery and project-admin notification isolated smoke\n'

OPENAPI="$(curl -fsS --connect-timeout 3 --max-time 30 "${BASE_URL}/v3/api-docs")"
if OPENAPI="${OPENAPI}" python3 - <<'PY'
import json
import os
paths = json.loads(os.environ["OPENAPI"]).get("paths", {})
required = [
    "/api/data-steward/projects/{projectId}/storage-relocation-ambiguities",
    "/api/data-steward/projects/{projectId}/storage-relocation-ambiguities/{batchId}/items/{itemId}:resolve",
]
assert all(path in paths for path in required), [path for path in required if path not in paths]
PY
then
  pass "OpenAPI 包含项目管理员歧义查询和确认接口"
else
  fail "OpenAPI 缺少项目管理员歧义接口"
fi

ADMIN_ID="$(candidate_exec "SELECT id FROM core_users WHERE LOWER(username)='admin' AND deleted=0 LIMIT 1;")"
PROJECT_ADMIN_ROLE_ID="$(candidate_exec "SELECT id FROM core_roles WHERE code='PROJECT_ADMIN' AND deleted=0 LIMIT 1;")"
PROJECT_VIEWER_ROLE_ID="$(candidate_exec "SELECT id FROM core_roles WHERE code='PROJECT_VIEWER' AND deleted=0 LIMIT 1;")"

candidate_exec "
  INSERT INTO core_projects (
    code, name, industry_type, project_stage, status, asset_status, asset_source,
    created_by, updated_by, deleted
  ) VALUES (
    '${PROJECT_CODE}', 'M3Y 文件改名确认隔离项目', 'BUILDING_MEP', 'GOVERNANCE_TEST',
    'ACTIVE', 'ACTIVE', 'TEST_ONLY', ${ADMIN_ID}, ${ADMIN_ID}, 0
  );
  INSERT INTO core_users (
    username, password_hash, display_name, status, created_by, updated_by, deleted
  ) VALUES
    ('${PROJECT_ADMIN_USER}', '{noop}${TEST_PASSWORD}', 'M3Y 项目管理员', 'ACTIVE',
      ${ADMIN_ID}, ${ADMIN_ID}, 0),
    ('${PROJECT_VIEWER_USER}', '{noop}${TEST_PASSWORD}', 'M3Y 项目查看者', 'ACTIVE',
      ${ADMIN_ID}, ${ADMIN_ID}, 0);
"
PROJECT_ID="$(candidate_exec "SELECT id FROM core_projects WHERE code='${PROJECT_CODE}' AND deleted=0;")"
PROJECT_ADMIN_ID="$(candidate_exec "SELECT id FROM core_users WHERE username='${PROJECT_ADMIN_USER}' AND deleted=0;")"
PROJECT_VIEWER_ID="$(candidate_exec "SELECT id FROM core_users WHERE username='${PROJECT_VIEWER_USER}' AND deleted=0;")"

candidate_exec "
  INSERT INTO core_user_project_roles (
    user_id, project_id, role_id, created_by, updated_by, deleted
  ) VALUES
    (${PROJECT_ADMIN_ID}, ${PROJECT_ID}, ${PROJECT_ADMIN_ROLE_ID}, ${ADMIN_ID}, ${ADMIN_ID}, 0),
    (${PROJECT_VIEWER_ID}, ${PROJECT_ID}, ${PROJECT_VIEWER_ROLE_ID}, ${ADMIN_ID}, ${ADMIN_ID}, 0);

  INSERT INTO data_file_resources (
    asset_uuid, project_id, original_name, file_kind, mime_type, size_bytes,
    storage_uri, logical_path, storage_provider, storage_key, source_path_digest,
    checksum, source_type, source_state, source_missing_count, version_no,
    process_status, review_status, created_by, updated_by, deleted
  ) VALUES
    (UUID(), ${PROJECT_ID}, '改名后的模型.rvt', 'MODEL', 'application/octet-stream', 2048,
      'nas://m3y-relocation/${RUN_ID}/old/model.rvt', '旧目录/改名后的模型.rvt',
      'NAS', 'm3y-relocation/${RUN_ID}/old/model.rvt', SHA2('old-${RUN_ID}',256),
      SHA2('content-${RUN_ID}',256), 'NAS_SCAN', 'SOURCE_MISSING_CONFIRMED', 2, 'V1',
      'PENDING', 'PENDING', ${ADMIN_ID}, ${ADMIN_ID}, 0),
    (UUID(), ${PROJECT_ID}, '改名后的模型.rvt', 'MODEL', 'application/octet-stream', 2048,
      'nas://m3y-relocation/${RUN_ID}/candidate-a/model.rvt', '候选目录A/改名后的模型.rvt',
      'NAS', 'm3y-relocation/${RUN_ID}/candidate-a/model.rvt', SHA2('a-${RUN_ID}',256),
      SHA2('content-${RUN_ID}',256), 'NAS_SCAN', 'SOURCE_ACTIVE', 0, 'V1',
      'PENDING', 'PENDING', ${ADMIN_ID}, ${ADMIN_ID}, 0),
    (UUID(), ${PROJECT_ID}, '改名后的模型.rvt', 'MODEL', 'application/octet-stream', 2048,
      'nas://m3y-relocation/${RUN_ID}/candidate-b/model.rvt', '候选目录B/改名后的模型.rvt',
      'NAS', 'm3y-relocation/${RUN_ID}/candidate-b/model.rvt', SHA2('b-${RUN_ID}',256),
      SHA2('content-${RUN_ID}',256), 'NAS_SCAN', 'SOURCE_ACTIVE', 0, 'V1',
      'PENDING', 'PENDING', ${ADMIN_ID}, ${ADMIN_ID}, 0);
"

read -r SOURCE_FILE_ID CANDIDATE_A_ID CANDIDATE_B_ID <<<"$(candidate_exec "
  SELECT GROUP_CONCAT(id ORDER BY id SEPARATOR ' ')
  FROM data_file_resources WHERE project_id=${PROJECT_ID} AND deleted=0;
")"
SOURCE_ASSET_UUID="$(candidate_exec "SELECT asset_uuid FROM data_file_resources WHERE id=${SOURCE_FILE_ID};")"

candidate_exec "
  INSERT INTO data_storage_reconciliation_batches (
    project_id, scan_gate_version, scan_completed_at, evidence_hash, status,
    total_count, unique_count, ambiguous_count, no_match_count, blocked_count,
    created_by, updated_by, deleted
  ) VALUES (
    ${PROJECT_ID}, 'M3Y1_F1', CURRENT_TIMESTAMP, SHA2('batch-${RUN_ID}',256), 'DRAFT',
    1, 0, 1, 0, 0, ${ADMIN_ID}, ${ADMIN_ID}, 0
  );
"
BATCH_ID="$(candidate_exec "
  SELECT id FROM data_storage_reconciliation_batches
  WHERE project_id=${PROJECT_ID} AND deleted=0 ORDER BY id DESC LIMIT 1;
")"
candidate_exec "
  INSERT INTO data_storage_reconciliation_items (
    batch_id, project_id, source_file_id, candidate_file_id,
    candidate_file_ids_json, candidate_count, source_asset_uuid,
    source_file_name, source_size_bytes, source_path_hint, source_path_digest,
    match_status, review_status, block_code,
    ownership_reference_count, delivery_reference_count, model_reference_count,
    active_object_version_count, source_state_before, evidence_hash,
    created_by, updated_by, deleted
  ) VALUES (
    ${BATCH_ID}, ${PROJECT_ID}, ${SOURCE_FILE_ID}, NULL,
    JSON_ARRAY(${CANDIDATE_A_ID},${CANDIDATE_B_ID}), 2, '${SOURCE_ASSET_UUID}',
    '改名后的模型.rvt', 2048, '旧目录/改名后的模型.rvt', SHA2('old-${RUN_ID}',256),
    'AMBIGUOUS', 'PENDING', NULL, 0, 0, 0, 0, 'SOURCE_MISSING_CONFIRMED',
    SHA2('item-${RUN_ID}',256), ${ADMIN_ID}, ${ADMIN_ID}, 0
  );
"
ITEM_ID="$(candidate_exec "
  SELECT id FROM data_storage_reconciliation_items
  WHERE batch_id=${BATCH_ID} AND deleted=0 LIMIT 1;
")"
FILE_SNAPSHOT_BEFORE="$(candidate_exec "
  SELECT SHA2(GROUP_CONCAT(CONCAT_WS('|',id,asset_uuid,original_name,size_bytes,
      storage_uri,logical_path,storage_key,source_state,deleted)
    ORDER BY id SEPARATOR '||'),256)
  FROM data_file_resources WHERE project_id=${PROJECT_ID};
")"

ADMIN_TOKEN="$(login "${ADMIN_USER}" "${ADMIN_PASSWORD}")"
PROJECT_ADMIN_TOKEN="$(login "${PROJECT_ADMIN_USER}" "${TEST_PASSWORD}")"
PROJECT_VIEWER_TOKEN="$(login "${PROJECT_VIEWER_USER}" "${TEST_PASSWORD}")"
pass "隔离环境准备了超级管理员、项目管理员和只读成员"

REFRESH_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 60 -X POST \
  "${BASE_URL}/api/data-steward/notifications/system:refresh" \
  -H "Authorization: Bearer ${ADMIN_TOKEN}" -H 'Content-Type: application/json' -d '{}')"
assert_ok "系统通知刷新成功" "${REFRESH_RESPONSE}"

ADMIN_NOTIFICATIONS="$(curl -fsS --connect-timeout 3 --max-time 30 \
  "${BASE_URL}/api/core/notifications?limit=50" \
  -H "Authorization: Bearer ${PROJECT_ADMIN_TOKEN}")"
if [[ "$(json_value "${ADMIN_NOTIFICATIONS}" \
  "any(item['type'] == 'FILE_RELOCATION_AMBIGUITY' and item['actionUrl'] == '/data-steward/quality?ambiguityProjectId=${PROJECT_ID}' for item in data['items'])")" == "true" ]]; then
  pass "歧义提醒只投递到对应项目管理员并带受控处理入口"
else
  fail "项目管理员未收到文件位置确认提醒"
fi
assert_safe_payload "项目管理员通知响应禁出字段扫描" "${ADMIN_NOTIFICATIONS}"

VIEWER_NOTIFICATIONS="$(curl -fsS --connect-timeout 3 --max-time 30 \
  "${BASE_URL}/api/core/notifications?limit=50" \
  -H "Authorization: Bearer ${PROJECT_VIEWER_TOKEN}")"
if [[ "$(json_value "${VIEWER_NOTIFICATIONS}" \
  "any(item['type'] == 'FILE_RELOCATION_AMBIGUITY' for item in data['items'])")" == "false" ]]; then
  pass "项目只读成员不会收到项目管理员治理提醒"
else
  fail "项目只读成员错误收到治理提醒"
fi

AMBIGUITY_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 \
  "${BASE_URL}/api/data-steward/projects/${PROJECT_ID}/storage-relocation-ambiguities?pageNo=1&pageSize=20" \
  -H "Authorization: Bearer ${PROJECT_ADMIN_TOKEN}")"
assert_ok "项目管理员可读取本项目待确认文件" "${AMBIGUITY_RESPONSE}"
if [[ "$(json_value "${AMBIGUITY_RESPONSE}" \
  "len(data['items']) == 1 and len(data['items'][0]['candidates']) == 2")" == "true" ]]; then
  pass "待确认项返回两个冻结候选"
else
  fail "待确认项候选数量不正确"
fi
assert_safe_payload "待确认文件响应禁出字段扫描" "${AMBIGUITY_RESPONSE}"
ROW_VERSION="$(json_value "${AMBIGUITY_RESPONSE}" "data['items'][0]['rowVersion']")"

VIEWER_HTTP="$(curl -sS --connect-timeout 3 --max-time 30 -o /tmp/m3y-relocation-viewer-$$.json \
  -w '%{http_code}' \
  "${BASE_URL}/api/data-steward/projects/${PROJECT_ID}/storage-relocation-ambiguities?pageNo=1&pageSize=20" \
  -H "Authorization: Bearer ${PROJECT_VIEWER_TOKEN}")"
if [[ "${VIEWER_HTTP}" == "403" ]]; then
  pass "项目只读成员不能读取或提交文件位置治理"
else
  fail "项目只读成员访问治理接口未被拒绝"
fi
rm -f /tmp/m3y-relocation-viewer-$$.json

UNCONFIRMED_RESPONSE="$(curl -sS --connect-timeout 3 --max-time 30 -X PUT \
  "${BASE_URL}/api/data-steward/projects/${PROJECT_ID}/storage-relocation-ambiguities/${BATCH_ID}/items/${ITEM_ID}:resolve" \
  -H "Authorization: Bearer ${PROJECT_ADMIN_TOKEN}" -H 'Content-Type: application/json' \
  -d "{\"confirmed\":false,\"candidateFileId\":${CANDIDATE_A_ID},\"rowVersion\":${ROW_VERSION}}")"
if [[ "$(json_value "${UNCONFIRMED_RESPONSE}" "payload['code']")" == "CONFIRMATION_REQUIRED" ]]; then
  pass "未二次确认的提交被后端拒绝"
else
  fail "未确认提交没有 fail-closed"
fi

OUTSIDE_FILE_ID="$(candidate_exec "
  SELECT id FROM data_file_resources
  WHERE project_id<>${PROJECT_ID} AND deleted=0 AND source_state='SOURCE_ACTIVE'
  ORDER BY id LIMIT 1;
")"
if [[ -n "${OUTSIDE_FILE_ID}" ]]; then
  OUTSIDE_RESPONSE="$(curl -sS --connect-timeout 3 --max-time 30 -X PUT \
    "${BASE_URL}/api/data-steward/projects/${PROJECT_ID}/storage-relocation-ambiguities/${BATCH_ID}/items/${ITEM_ID}:resolve" \
    -H "Authorization: Bearer ${PROJECT_ADMIN_TOKEN}" -H 'Content-Type: application/json' \
    -d "{\"confirmed\":true,\"candidateFileId\":${OUTSIDE_FILE_ID},\"rowVersion\":${ROW_VERSION}}")"
  if [[ "$(json_value "${OUTSIDE_RESPONSE}" "payload['code']")" == "STORAGE_RELOCATION_CANDIDATE_NOT_ALLOWED" ]]; then
    pass "冻结候选之外及跨项目文件不能被提交"
  else
    fail "非法候选未被后端拒绝"
  fi
else
  fail "隔离快照缺少跨项目负向样本"
fi

RESOLVE_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -X PUT \
  "${BASE_URL}/api/data-steward/projects/${PROJECT_ID}/storage-relocation-ambiguities/${BATCH_ID}/items/${ITEM_ID}:resolve" \
  -H "Authorization: Bearer ${PROJECT_ADMIN_TOKEN}" -H 'Content-Type: application/json' \
  -d "{\"confirmed\":true,\"candidateFileId\":${CANDIDATE_A_ID},\"rowVersion\":${ROW_VERSION}}")"
assert_ok "项目管理员可人工确认正确候选" "${RESOLVE_RESPONSE}"
assert_safe_payload "确认结果响应禁出字段扫描" "${RESOLVE_RESPONSE}"

if [[ "$(candidate_exec "
  SELECT CONCAT(match_status,':',candidate_file_id,':',candidate_count,':',reviewed_by)
  FROM data_storage_reconciliation_items WHERE id=${ITEM_ID};
")" == "UNIQUE:${CANDIDATE_A_ID}:1:${PROJECT_ADMIN_ID}" ]]; then
  pass "人工选择已进入唯一候选治理状态并记录操作者"
else
  fail "人工选择未正确写入治理台账"
fi

if [[ "$(candidate_exec "
  SELECT COUNT(1) FROM core_notifications
  WHERE notification_code LIKE 'STORAGE_RELOCATION_AMBIGUITY:PROJECT:${PROJECT_ID}:%'
    AND active=1 AND deleted=0;
")" == "0" ]]; then
  pass "全部歧义确认后项目管理员提醒自动收起"
else
  fail "歧义清零后通知仍处于活跃状态"
fi

FILE_SNAPSHOT_AFTER="$(candidate_exec "
  SELECT SHA2(GROUP_CONCAT(CONCAT_WS('|',id,asset_uuid,original_name,size_bytes,
      storage_uri,logical_path,storage_key,source_state,deleted)
    ORDER BY id SEPARATOR '||'),256)
  FROM data_file_resources WHERE project_id=${PROJECT_ID};
")"
if [[ "${FILE_SNAPSHOT_BEFORE}" == "${FILE_SNAPSHOT_AFTER}" ]]; then
  pass "确认过程只改治理关系，不移动、删除、改名或覆盖文件台账"
else
  fail "确认过程意外修改了文件台账"
fi

FORMAL_FIXTURE_COUNT="$(root_exec "
  SELECT
    (SELECT COUNT(1) FROM ${FORMAL_DB}.core_projects WHERE code='${PROJECT_CODE}')
    + (SELECT COUNT(1) FROM ${FORMAL_DB}.core_users
        WHERE username IN ('${PROJECT_ADMIN_USER}','${PROJECT_VIEWER_USER}'))
    + (SELECT COUNT(1) FROM ${FORMAL_DB}.core_notifications
        WHERE notification_code LIKE 'STORAGE_RELOCATION_AMBIGUITY:PROJECT:${PROJECT_ID}:%');
")"
if [[ "${FORMAL_FIXTURE_COUNT}" == "0" ]]; then
  pass "隔离项目、账号和通知夹具未写入正式数据库"
else
  fail "隔离夹具错误写入正式数据库"
fi

printf '\nM3Y RELOCATION RECOVERY RESULT: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
