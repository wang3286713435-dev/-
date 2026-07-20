#!/usr/bin/env bash
# M3Y-1: read-only NAS ledger reconciliation and source-state smoke.
set -euo pipefail

INT_BE1_BASE_URL_EXPLICIT="${BASE_URL+x}"
INT_BE1_DB_CONTAINER_EXPLICIT="${DB_CONTAINER+x}"
INT_BE1_DB_NAME_EXPLICIT="${DB_NAME+x}"
INT_BE1_DB_USER_EXPLICIT="${DB_USER+x}"
INT_BE1_DB_PASSWORD_EXPLICIT="${DB_PASSWORD+x}"
BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
VIEWER_USER="${VIEWER_USER:-phase2.viewer}"
VIEWER_PASSWORD="${VIEWER_PASSWORD:-Viewer@123}"
PROJECT_ID="${PROJECT_ID:-518}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"
MANIFEST_DIR="${MANIFEST_DIR:-tmp/m3y}"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=scripts/dev/lib/int-be1-candidate-db.sh
source "${SCRIPT_DIR}/lib/int-be1-candidate-db.sh"
int_be1_bind_candidate_db

PASS=0
FAIL=0
ADMIN_TOKEN=""
VIEWER_TOKEN=""
FIXTURE_WORK=""
FIXTURE_ROOT=""
FIXTURE_PROJECT_ID=""
FIXTURE_OBJECT_ID=""
LAST_SCAN_RESPONSE=""

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

mysql_exec() {
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_USER}" "${DB_NAME}" -N -B -e "$1"
}

json_value() {
  local response="$1"
  local expression="$2"
  RESPONSE="${response}" EXPR="${expression}" python3 - <<'PY'
import json
import os

payload = json.loads(os.environ["RESPONSE"])
data = payload.get("data")
scope = {
    "__builtins__": {},
    "payload": payload,
    "data": data,
    "len": len,
    "all": all,
    "any": any,
    "bool": bool,
    "int": int,
    "str": str,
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
assert payload.get("code") == "OK", payload
assert payload.get("traceId"), payload
PY
  then
    pass "${label}"
  else
    fail "${label}"
  fi
}

assert_data() {
  local label="$1"
  local response="$2"
  local expression="$3"
  if RESPONSE="${response}" EXPR="${expression}" python3 - <<'PY'
import json
import os
payload = json.loads(os.environ["RESPONSE"])
data = payload.get("data")
scope = {
    "__builtins__": {},
    "payload": payload,
    "data": data,
    "len": len,
    "all": all,
    "any": any,
    "bool": bool,
    "int": int,
    "str": str,
    "set": set,
    "json": json,
}

assert eval(os.environ["EXPR"], scope, scope), payload
PY
  then
    pass "${label}"
  else
    fail "${label}"
  fi
}

assert_m3y2_gate_consistency() {
  local label="$1"
  local response="$2"
  if RESPONSE="${response}" python3 - <<'PY'
import json
import os
import sys

payload = json.loads(os.environ["RESPONSE"])
data = payload.get("data") or {}
scan = data.get("scan") or {}
enabled = int(scan.get("enabledMappingCount") or 0)
reachable = int(scan.get("reachableMappingCount") or 0)
verified = int(scan.get("sourceStateGateVerifiedMappingCount") or 0)
version = scan.get("sourceStateGateVersion")
status = scan.get("status")
actual = data.get("m3y2Eligible") is True
expected = (
    enabled > 0
    and status == "COMPLETE_SUCCESS"
    and reachable == enabled
    and verified == enabled
    and version == "M3Y1_F1"
)
if actual != expected:
    summary = {
        "enabledMappingCount": enabled,
        "reachableMappingCount": reachable,
        "sourceStateGateVerifiedMappingCount": verified,
        "sourceStateGateVersion": version,
        "status": status,
        "m3y2Eligible": actual,
        "expectedEligible": expected,
        "traceId": payload.get("traceId"),
    }
    print(json.dumps(summary, ensure_ascii=False), file=sys.stderr)
    raise SystemExit(1)
PY
  then
    pass "${label}"
  else
    fail "${label}"
  fi
}

assert_forbidden_free() {
  local label="$1"
  local payload="$2"
  if PAYLOAD="${payload}" python3 - <<'PY'
import os
import re

payload = os.environ["PAYLOAD"]
patterns = [
    r"/Volumes(?:/|$)",
    r"/Users(?:/|$)",
    r"/private(?:/|$)",
    r"smb://",
    r"nas://",
    r"storage_path",
    r"storagePath",
    r"storage_uri",
    r"storageUri",
    r"object_key",
    r"objectKey",
    r'"bucket"\s*:',
    r"raw db row",
    r"raw row",
    r"\bselect\s+.+\s+from\b",
    r"\binsert\s+into\b",
    r"\bupdate\s+.+\s+set\b",
    r"\bdelete\s+from\b",
    r"\bpassword\b",
    r"\bsecret\b",
]
for pattern in patterns:
    if re.search(pattern, payload, flags=re.IGNORECASE | re.DOTALL):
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
  curl -sS --connect-timeout 3 --max-time 30 -X POST "${BASE_URL}/api/core/auth/login" \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"${username}\",\"password\":\"${password}\"}"
}

api_get() {
  local token="$1"
  local endpoint="$2"
  curl -sS --connect-timeout 3 --max-time 180 "${BASE_URL}${endpoint}" \
    -H "Authorization: Bearer ${token}"
}

api_post() {
  local token="$1"
  local endpoint="$2"
  curl -sS --connect-timeout 3 --max-time 300 -X POST "${BASE_URL}${endpoint}" \
    -H "Authorization: Bearer ${token}" \
    -H 'Content-Type: application/json' \
    -d '{}'
}

api_post_json() {
  local token="$1"
  local endpoint="$2"
  local body="$3"
  curl -sS --connect-timeout 3 --max-time 300 -X POST "${BASE_URL}${endpoint}" \
    -H "Authorization: Bearer ${token}" \
    -H 'Content-Type: application/json' \
    -d "${body}"
}

cleanup_fixture() {
  if [[ -n "${FIXTURE_PROJECT_ID}" ]]; then
    if [[ "$(mysql_exec "SELECT COUNT(1) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='data_objectification_autopilot';" 2>/dev/null || true)" == "1" ]]; then
      mysql_exec "UPDATE data_objectification_autopilot
SET last_scan_task_id = NULL,
    last_scan_project_id = NULL,
    last_project_id = CASE WHEN last_project_id=${FIXTURE_PROJECT_ID} THEN NULL ELSE last_project_id END
WHERE last_scan_project_id=${FIXTURE_PROJECT_ID} OR last_project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    fi
    if [[ "$(mysql_exec "SELECT COUNT(1) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='data_objectification_scan_observations';" 2>/dev/null || true)" == "1" ]]; then
      mysql_exec "DELETE FROM data_objectification_scan_observations WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    fi
    mysql_exec "DELETE version FROM data_file_object_versions version JOIN data_file_resources file ON file.id=version.file_id WHERE file.project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    if [[ -n "${FIXTURE_OBJECT_ID}" ]]; then
      mysql_exec "DELETE FROM data_storage_objects WHERE id=${FIXTURE_OBJECT_ID};" >/dev/null 2>&1 || true
    fi
    mysql_exec "DELETE candidate FROM data_asset_scan_candidates candidate JOIN data_asset_scan_tasks task ON task.id=candidate.scan_task_id WHERE task.project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM data_asset_scan_tasks WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM data_file_resources WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM data_asset_project_path_mappings WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM core_audit_logs WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM data_asset_events WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM core_user_project_roles WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM core_projects WHERE id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
  fi
  [[ -n "${FIXTURE_WORK}" ]] && rm -rf "${FIXTURE_WORK}" >/dev/null 2>&1 || true
}
trap cleanup_fixture EXIT

create_and_run_scan() {
  local root_code="$1"
  local root_path="$2"
  local recursive="$3"
  local create_response scan_id
  create_response="$(api_post_json "${ADMIN_TOKEN}" "/api/data-steward/assets/nas-scans" \
    "{\"rootCode\":\"${root_code}\",\"rootPath\":\"${root_path}\",\"projectId\":${FIXTURE_PROJECT_ID},\"projectCode\":\"M3Y1_F1_FIXTURE\",\"recursive\":${recursive},\"extensions\":[\".pdf\"],\"skipLowValueDirectories\":false}")"
  assert_ok "隔离扫描任务创建：${root_code}" "${create_response}"
  scan_id="$(json_value "${create_response}" "data['id']")"
  LAST_SCAN_RESPONSE="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/assets/nas-scans/${scan_id}:run")"
  assert_ok "隔离扫描任务执行：${root_code}" "${LAST_SCAN_RESPONSE}"
}

snapshot() {
  mysql_exec "
    SELECT
      SUM(CASE WHEN deleted = 0 THEN 1 ELSE 0 END),
      SUM(CASE WHEN deleted = 1 THEN 1 ELSE 0 END)
    FROM data_file_resources
    WHERE project_id = ${PROJECT_ID};
    SELECT COUNT(1) FROM data_objectification_jobs;
    SELECT COUNT(1)
    FROM data_file_object_versions version
    JOIN data_file_resources file ON file.id = version.file_id
    WHERE file.project_id = ${PROJECT_ID}
      AND file.deleted = 0
      AND version.deleted = 0
      AND version.active = 1;
  " 2>/dev/null | tr '\n' '|'
}

write_manifest() {
  mkdir -p "${MANIFEST_DIR}"
  local timestamp manifest
  timestamp="$(date '+%Y%m%d-%H%M%S')"
  manifest="${MANIFEST_DIR}/m3y1-project-${PROJECT_ID}-rollback-${timestamp}.tsv"
  {
    printf 'file_id\tasset_uuid\tfile_name_digest\tsize_bytes\tsource_state\tsource_missing_count\tpath_digest\tdeleted\tupdated_at\n'
    mysql_exec "
      SELECT id,
             asset_uuid,
             SHA2(CONCAT_WS('|', id, asset_uuid, original_name), 256),
             size_bytes,
             source_state,
             source_missing_count,
             COALESCE(NULLIF(source_path_digest, ''), SHA2(COALESCE(storage_key, storage_uri, ''), 256)),
             deleted,
             updated_at
      FROM data_file_resources
      WHERE project_id = ${PROJECT_ID}
      ORDER BY id;
    " 2>/dev/null
  } > "${manifest}"
  printf '%s' "${manifest}"
}

printf 'M3Y-1 NAS ledger reconciliation smoke\n'
printf 'Project: %s\n' "${PROJECT_ID}"

if [[ "$(mysql_exec "
  SELECT COUNT(1)
  FROM information_schema.columns
  WHERE table_schema = DATABASE()
    AND table_name = 'data_file_resources'
    AND column_name IN ('source_state', 'source_missing_count', 'source_state_updated_at');
" 2>/dev/null)" == "3" ]]; then
  pass "来源状态三个字段已由追加迁移创建"
else
  fail "来源状态字段不完整"
fi

if [[ "$(mysql_exec "SELECT COUNT(1) FROM data_file_resources WHERE source_missing_count < 0;" 2>/dev/null)" == "0" ]]; then
  pass "连续缺失次数不存在负值"
else
  fail "连续缺失次数存在负值"
fi

BEFORE="$(snapshot)"

ADMIN_LOGIN="$(login "${ADMIN_USER}" "${ADMIN_PASSWORD}")"
assert_ok "超级管理员登录" "${ADMIN_LOGIN}"
ADMIN_TOKEN="$(json_value "${ADMIN_LOGIN}" "data['accessToken']")"

VIEWER_LOGIN="$(login "${VIEWER_USER}" "${VIEWER_PASSWORD}")"
assert_ok "普通查看者登录" "${VIEWER_LOGIN}"
VIEWER_TOKEN="$(json_value "${VIEWER_LOGIN}" "data['accessToken']")"

printf '\n隔离状态机与来源分类返工验证：\n'
RUN_ID="$(date +%s)-$$"
FIXTURE_WORK="$(mktemp -d "/tmp/m3y1-f1-${RUN_ID}-XXXX")"
FIXTURE_ROOT="${FIXTURE_WORK}/nas-root"
FIXTURE_FILE="${FIXTURE_ROOT}/unreadable.pdf"
HELD_FILE="${FIXTURE_WORK}/unreadable.pdf.held"
mkdir -p "${FIXTURE_ROOT}"
printf 'M3Y1-F1 isolated fixture only\n' > "${FIXTURE_FILE}"
chmod 000 "${FIXTURE_FILE}"

ADMIN_ID="$(mysql_exec "SELECT id FROM core_users WHERE username='${ADMIN_USER}' AND deleted=0 ORDER BY id LIMIT 1;")"
mysql_exec "
  INSERT INTO core_projects (
    code, name, industry_type, project_stage, project_manager_name,
    asset_status, asset_source, status, created_by, updated_by
  ) VALUES (
    'M3Y1_F1_FIXTURE_${RUN_ID}', 'M3Y1-F1 隔离夹具', 'BIM', 'SMOKE', 'M3Y1-F1',
    'ACTIVE', 'M3Y1_F1_FIXTURE', 'ACTIVE', ${ADMIN_ID}, ${ADMIN_ID}
  );
"
FIXTURE_PROJECT_ID="$(mysql_exec "SELECT id FROM core_projects WHERE code='M3Y1_F1_FIXTURE_${RUN_ID}' AND deleted=0 LIMIT 1;")"
mysql_exec "
  INSERT INTO core_user_project_roles (user_id, project_id, role_id, created_by, updated_by)
  SELECT ${ADMIN_ID}, ${FIXTURE_PROJECT_ID}, id, ${ADMIN_ID}, ${ADMIN_ID}
  FROM core_roles WHERE code='PROJECT_ADMIN' AND deleted=0 LIMIT 1;
  INSERT INTO data_asset_project_path_mappings (
    project_id, provider_code, nas_path, match_strategy, enabled, sort_order,
    remark, created_by, updated_by
  ) VALUES (
    ${FIXTURE_PROJECT_ID}, 'NAS', '${FIXTURE_ROOT}', 'PREFIX', 1, -100,
    'M3Y1-F1 isolated fixture', ${ADMIN_ID}, ${ADMIN_ID}
  );
  INSERT INTO data_file_resources (
    project_id, original_name, file_kind, size_bytes, storage_uri,
    storage_provider, storage_key, logical_path, source_path_digest,
    source_type, last_verified_at, source_state, source_missing_count,
    source_state_updated_at, version_no, process_status, review_status,
    confidence_level, created_by, updated_by
  ) VALUES (
    ${FIXTURE_PROJECT_ID}, 'unreadable.pdf', 'DOCUMENT', 32, 'nas://${FIXTURE_FILE}',
    'NAS', '${FIXTURE_FILE}', 'unreadable.pdf', SHA2('${FIXTURE_FILE}', 256),
    'NAS_SCAN', DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 1 DAY), 'SOURCE_ACTIVE', 0,
    DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 1 DAY), 'V1', 'PROCESSED', 'APPROVED',
    'HIGH', ${ADMIN_ID}, ${ADMIN_ID}
  ), (
    ${FIXTURE_PROJECT_ID}, 'native-object.pdf', 'DOCUMENT', 64, 'object://m3y1-f1/${RUN_ID}',
    'OBJECT_STORAGE', '/tmp/m3y1-f1-object-key-must-not-be-read', 'native-object.pdf', SHA2('m3y1-f1-object-${RUN_ID}', 256),
    'USER_UPLOAD', CURRENT_TIMESTAMP, 'SOURCE_ACTIVE', 0,
    CURRENT_TIMESTAMP, 'V1', 'PROCESSED', 'APPROVED',
    'HIGH', ${ADMIN_ID}, ${ADMIN_ID}
  ), (
    ${FIXTURE_PROJECT_ID}, 'metadata-only.pdf', 'DOCUMENT', 0, 'metadata://m3y1-f1/${RUN_ID}',
    'METADATA', '/tmp/m3y1-f1-metadata-must-not-be-read', 'metadata-only.pdf', SHA2('m3y1-f1-metadata-${RUN_ID}', 256),
    'METADATA', NULL, 'SOURCE_ACTIVE', 0,
    CURRENT_TIMESTAMP, 'V1', 'PENDING', 'PENDING',
    'LOW', ${ADMIN_ID}, ${ADMIN_ID}
  );
  INSERT INTO data_storage_objects (
    provider, bucket, object_key, storage_state, migration_status,
    created_by, updated_by
  ) VALUES (
    'M3Y1_FIXTURE', 'm3y1-fixture', 'native/${RUN_ID}', 'OBJECT_STORED', 'NOT_REQUIRED',
    ${ADMIN_ID}, ${ADMIN_ID}
  );
"
FIXTURE_OBJECT_ID="$(mysql_exec "SELECT id FROM data_storage_objects WHERE provider='M3Y1_FIXTURE' AND object_key='native/${RUN_ID}' AND deleted=0 LIMIT 1;")"
FIXTURE_NAS_FILE_ID="$(mysql_exec "SELECT id FROM data_file_resources WHERE project_id=${FIXTURE_PROJECT_ID} AND original_name='unreadable.pdf' LIMIT 1;")"
FIXTURE_OBJECT_FILE_ID="$(mysql_exec "SELECT id FROM data_file_resources WHERE project_id=${FIXTURE_PROJECT_ID} AND original_name='native-object.pdf' LIMIT 1;")"
FIXTURE_METADATA_FILE_ID="$(mysql_exec "SELECT id FROM data_file_resources WHERE project_id=${FIXTURE_PROJECT_ID} AND original_name='metadata-only.pdf' LIMIT 1;")"
mysql_exec "
  INSERT INTO data_file_object_versions (
    file_id, storage_object_id, version_no, active, storage_state,
    migration_status, size_bytes, last_verified_at, created_by, updated_by
  ) VALUES (
    ${FIXTURE_OBJECT_FILE_ID}, ${FIXTURE_OBJECT_ID}, 'V1', 1, 'OBJECT_STORED',
    'COMPLETED', 64, CURRENT_TIMESTAMP, ${ADMIN_ID}, ${ADMIN_ID}
  );
  INSERT INTO data_asset_scan_tasks (
    root_code, root_path, project_id, project_code, \`recursive\`,
    skip_low_value_directories, status, failed_count, skipped_directories,
    cancel_requested, scan_report_json, started_at, completed_at, created_by, updated_by
  ) VALUES (
    'M3Y1_F1_OLD_SUCCESS', '${FIXTURE_ROOT}', ${FIXTURE_PROJECT_ID}, 'M3Y1_F1_FIXTURE', 1,
    0, 'SUCCEEDED', 0, 0, 0, JSON_OBJECT('legacy', TRUE),
    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ${ADMIN_ID}, ${ADMIN_ID}
  );
"
pass "隔离项目、NAS/对象原生/METADATA 三类记录和旧扫描证据已准备"

# The project role is created after the initial login, so refresh the token's project scope.
ADMIN_LOGIN="$(login "${ADMIN_USER}" "${ADMIN_PASSWORD}")"
ADMIN_TOKEN="$(json_value "${ADMIN_LOGIN}" "data['accessToken']")"

OLD_GATE_RESPONSE="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/projects/${FIXTURE_PROJECT_ID}/storage-reconciliation:dry-run")"
assert_data "旧 SUCCEEDED 扫描不能打开 M3Y-2" "${OLD_GATE_RESPONSE}" \
  "data['m3y2Eligible'] is False and data['scan']['status'] == 'SOURCE_STATE_GATE_PENDING' and int(data['scan']['sourceStateGateVerifiedMappingCount']) == 0"

create_and_run_scan "M3Y1_F1_UNREADABLE" "${FIXTURE_ROOT}" true
assert_data "新完整扫描报告含 M3Y1-F1 门禁证明" "${LAST_SCAN_RESPONSE}" \
  "data['status'] == 'SUCCEEDED' and 'M3Y1_F1' in data['scanReportJson'] and 'sourceStateGateApplied' in data['scanReportJson']"
UNREADABLE_STATE="$(mysql_exec "SELECT CONCAT(source_state, ':', source_missing_count) FROM data_file_resources WHERE id=${FIXTURE_NAS_FILE_ID};")"
if [[ "${UNREADABLE_STATE}" == "SOURCE_UNREADABLE:0" ]]; then
  pass "同轮看到但不可读的 NAS 文件稳定为 SOURCE_UNREADABLE，missing 未增加"
else
  fail "不可读文件状态错误：${UNREADABLE_STATE}"
fi

CLASSIFICATION_RESPONSE="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/projects/${FIXTURE_PROJECT_ID}/storage-reconciliation:dry-run")"
assert_data "对象原生和 METADATA 被排除且 dry-run 数量守恒" "${CLASSIFICATION_RESPONSE}" \
  "int(data['totalCount']) == 3 and int(data['nasSourceCount']) == 1 and int(data['nonNasExcludedCount']) == 2 and int(data['objectStorageNativeCount']) == 1 and int(data['metadataOnlyCount']) == 1 and int(data['totalCount']) == int(data['currentReadableCount']) + int(data['missingCandidateCount']) + int(data['nonNasExcludedCount'])"
assert_data "对象原生 active version 正常计入对象化且不进入 relocation 候选" "${CLASSIFICATION_RESPONSE}" \
  "int(data['objectifiedCount']) == 1 and data['m3y2Eligible'] is True and int(data['scan']['sourceStateGateVerifiedMappingCount']) == 1 and all(int(row['fileId']) not in [${FIXTURE_OBJECT_FILE_ID}, ${FIXTURE_METADATA_FILE_ID}] for row in data['candidates'])"
assert_forbidden_free "隔离 dry-run 响应不泄露路径、对象地址或密钥" "${CLASSIFICATION_RESPONSE}"

chmod 600 "${FIXTURE_FILE}"
mv "${FIXTURE_FILE}" "${HELD_FILE}"
sleep 2
create_and_run_scan "M3Y1_F1_MISSING_1" "${FIXTURE_ROOT}" true
MISSING_ONE="$(mysql_exec "SELECT CONCAT(source_state, ':', source_missing_count) FROM data_file_resources WHERE id=${FIXTURE_NAS_FILE_ID};")"
[[ "${MISSING_ONE}" == "SOURCE_MISSING_PENDING:1" ]] && pass "后续完整扫描未见时进入 pending:1" || fail "首次未见状态错误：${MISSING_ONE}"

CANCEL_CREATE="$(api_post_json "${ADMIN_TOKEN}" "/api/data-steward/assets/nas-scans" \
  "{\"rootCode\":\"M3Y1_F1_CANCELED\",\"rootPath\":\"${FIXTURE_ROOT}\",\"projectId\":${FIXTURE_PROJECT_ID},\"projectCode\":\"M3Y1_F1_FIXTURE\",\"recursive\":true,\"extensions\":[\".pdf\"],\"skipLowValueDirectories\":false}")"
CANCEL_SCAN_ID="$(json_value "${CANCEL_CREATE}" "data['id']")"
CANCEL_RESPONSE="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/assets/nas-scans/${CANCEL_SCAN_ID}:cancel")"
assert_data "取消扫描保持 CANCELED" "${CANCEL_RESPONSE}" "data['status'] == 'CANCELED'"

create_and_run_scan "M3Y1_F1_PARTIAL" "${FIXTURE_ROOT}" false
assert_data "部分扫描不写来源状态门禁证明" "${LAST_SCAN_RESPONSE}" \
  "data['status'] == 'SUCCEEDED' and json.loads(data['scanReportJson'])['sourceStateGateApplied'] is False"

mv "${FIXTURE_ROOT}" "${FIXTURE_WORK}/nas-root-offline"
create_and_run_scan "M3Y1_F1_UNREACHABLE" "${FIXTURE_ROOT}" true
assert_data "映射不可达扫描失败且不运行来源状态门禁" "${LAST_SCAN_RESPONSE}" \
  "data['status'] == 'FAILED' and json.loads(data['scanReportJson'])['sourceStateGateApplied'] is False"
mv "${FIXTURE_WORK}/nas-root-offline" "${FIXTURE_ROOT}"

UNCHANGED_AFTER_INCOMPLETE="$(mysql_exec "SELECT CONCAT(source_state, ':', source_missing_count) FROM data_file_resources WHERE id=${FIXTURE_NAS_FILE_ID};")"
[[ "${UNCHANGED_AFTER_INCOMPLETE}" == "SOURCE_MISSING_PENDING:1" ]] \
  && pass "取消、部分和不可达扫描均未增加 missing" \
  || fail "不完整扫描错误增加 missing：${UNCHANGED_AFTER_INCOMPLETE}"

sleep 2
create_and_run_scan "M3Y1_F1_MISSING_2" "${FIXTURE_ROOT}" true
MISSING_TWO="$(mysql_exec "SELECT CONCAT(source_state, ':', source_missing_count) FROM data_file_resources WHERE id=${FIXTURE_NAS_FILE_ID};")"
[[ "${MISSING_TWO}" == "SOURCE_MISSING_PENDING:2" ]] && pass "第二次完整未见保持 pending:2" || fail "第二次未见状态错误：${MISSING_TWO}"

sleep 2
create_and_run_scan "M3Y1_F1_MISSING_3" "${FIXTURE_ROOT}" true
MISSING_THREE="$(mysql_exec "SELECT CONCAT(source_state, ':', source_missing_count) FROM data_file_resources WHERE id=${FIXTURE_NAS_FILE_ID};")"
[[ "${MISSING_THREE}" == "SOURCE_MISSING_CONFIRMED:3" ]] && pass "连续三次完整未见后才 confirmed:3" || fail "第三次未见状态错误：${MISSING_THREE}"

CLEANED_PROJECT_ID="${FIXTURE_PROJECT_ID}"
cleanup_fixture
if [[ "$(mysql_exec "SELECT COUNT(1) FROM core_projects WHERE id=${CLEANED_PROJECT_ID};")" == "0" ]] \
  && [[ ! -e "${FIXTURE_WORK}" ]]; then
  pass "隔离数据库与临时文件夹夹具已完整清理"
else
  fail "隔离夹具清理不完整"
fi
FIXTURE_PROJECT_ID=""
FIXTURE_OBJECT_ID=""
FIXTURE_WORK=""

OVERVIEW="$(api_get "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation/overview")"
assert_ok "全平台只读对账概览返回 OK 与 traceId" "${OVERVIEW}"
assert_data "概览包含来源状态、对象化和 NAS_ONLY 口径" "${OVERVIEW}" \
  "data['dryRun'] is True and data['reportCode'] == 'M3Y-1' and all(k in data for k in ['totalCount','nasSourceCount','nonNasExcludedCount','objectStorageNativeCount','metadataOnlyCount','currentReadableCount','objectifiedCount','nasOnlyCount','sourceStateCounts','projects']) and int(data['totalCount']) == int(data['nasSourceCount']) + int(data['nonNasExcludedCount'])"
assert_data "概览包含香港项目 518" "${OVERVIEW}" \
  "any(int(project['projectId']) == int('${PROJECT_ID}') for project in data['projects'])"
assert_forbidden_free "概览响应不泄露底层路径或对象地址" "${OVERVIEW}"

PROJECT_RESPONSE="$(api_get "${ADMIN_TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/storage-reconciliation")"
assert_ok "香港项目台账快照返回 OK 与 traceId" "${PROJECT_RESPONSE}"
assert_data "项目快照只读且不伪装物理检查" "${PROJECT_RESPONSE}" \
  "data['dryRun'] is True and data['physicalCheckPerformed'] is False and data['packageGenerated'] is False"
assert_forbidden_free "项目快照不泄露底层路径或对象地址" "${PROJECT_RESPONSE}"

DRY_RUN="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/storage-reconciliation:dry-run")"
assert_ok "香港项目物理只读 dry-run 返回 OK 与 traceId" "${DRY_RUN}"
assert_data "dry-run 数量守恒" "${DRY_RUN}" \
  "data['physicalCheckPerformed'] is True and data['packageGenerated'] is False and int(data['nasSourceCount']) + int(data['nonNasExcludedCount']) == int(data['totalCount']) and int(data['currentReadableCount']) + int(data['missingCandidateCount']) == int(data['nasSourceCount'])"
assert_data "dry-run 区分唯一、歧义和无匹配" "${DRY_RUN}" \
  "int(data['uniqueRelocationCandidateCount']) + int(data['ambiguousCandidateCount']) + int(data['noMatchCount']) == int(data['missingCandidateCount'])"
assert_data "业务引用与扫描门禁字段完整" "${DRY_RUN}" \
  "all(k in data['references'] for k in ['ownershipCount','deliveryBindingCount','modelIntegrationCount','activeObjectVersionCount','anyReferenceCount']) and all(k in data['scan'] for k in ['enabledMappingCount','reachableMappingCount','unreachableMappingCount','completeSuccessfulMappingCount','sourceStateGateVerifiedMappingCount','sourceStateGateVersion','status'])"
assert_m3y2_gate_consistency "香港项目 M3Y-2 资格与当前扫描门禁证据一致" "${DRY_RUN}"
assert_forbidden_free "dry-run 响应不泄露底层路径、对象地址或密钥" "${DRY_RUN}"

VIEWER_RESPONSE="$(api_get "${VIEWER_TOKEN}" "/api/data-steward/storage-reconciliation/overview")"
assert_data "普通员工被超级管理员门禁拒绝" "${VIEWER_RESPONSE}" \
  "payload['code'] == 'STORAGE_RECONCILIATION_FORBIDDEN' and payload['traceId']"

MANIFEST="$(write_manifest)"
if [[ -s "${MANIFEST}" ]] && ! grep -Eqi '/Volumes|/Users|/private|smb://|nas://' "${MANIFEST}"; then
  pass "本地回滚清单已生成且不包含原始路径"
else
  fail "本地回滚清单缺失或包含原始路径"
fi

AFTER="$(snapshot)"
if [[ "${BEFORE}" == "${AFTER}" ]]; then
  pass "dry-run 前后台账、删除标记、对象化 job 与 active object version 均未变化"
else
  fail "dry-run 产生了禁止的数据变化：before=${BEFORE} after=${AFTER}"
fi

printf '\n香港项目只读对账摘要：\n'
printf '  total=%s readable=%s missing=%s unique=%s ambiguous=%s noMatch=%s objectified=%s nasOnly=%s\n' \
  "$(json_value "${DRY_RUN}" "data['totalCount']")" \
  "$(json_value "${DRY_RUN}" "data['currentReadableCount']")" \
  "$(json_value "${DRY_RUN}" "data['missingCandidateCount']")" \
  "$(json_value "${DRY_RUN}" "data['uniqueRelocationCandidateCount']")" \
  "$(json_value "${DRY_RUN}" "data['ambiguousCandidateCount']")" \
  "$(json_value "${DRY_RUN}" "data['noMatchCount']")" \
  "$(json_value "${DRY_RUN}" "data['objectifiedCount']")" \
  "$(json_value "${DRY_RUN}" "data['nasOnlyCount']")"
printf '  manifest=%s\n' "${MANIFEST}"
printf '\nM3Y-1 smoke result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"

if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
