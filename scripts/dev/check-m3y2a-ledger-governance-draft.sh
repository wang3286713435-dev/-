#!/usr/bin/env bash
# M3Y-2A: reviewable, pageable and auditable ledger governance draft smoke.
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
ENGINEER_USER="${ENGINEER_USER:-delivery.engineer}"
ENGINEER_PASSWORD="${ENGINEER_PASSWORD:-Engineer@123}"
REAL_PROJECT_ID="${REAL_PROJECT_ID:-518}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=scripts/dev/lib/int-be1-candidate-db.sh
source "${SCRIPT_DIR}/lib/int-be1-candidate-db.sh"
int_be1_bind_candidate_db

PASS=0
FAIL=0
ADMIN_TOKEN=""
VIEWER_TOKEN=""
ENGINEER_TOKEN=""
PROJECT_ADMIN_TOKEN=""
FIXTURE_DIR=""
FIXTURE_PROJECT_ID=""
FIXTURE_BATCH_ID=""
FIXTURE_OBJECT_ID=""
FIXTURE_PROJECT_ADMIN_ID=""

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

login() {
  curl -sS --connect-timeout 3 --max-time 30 -X POST "${BASE_URL}/api/core/auth/login" \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"$1\",\"password\":\"$2\"}"
}

api_get() {
  curl -sS --connect-timeout 3 --max-time 300 "${BASE_URL}$2" \
    -H "Authorization: Bearer $1"
}

api_post() {
  curl -sS --connect-timeout 3 --max-time 300 -X POST "${BASE_URL}$2" \
    -H "Authorization: Bearer $1" \
    -H 'Content-Type: application/json' \
    -d "$3"
}

api_put() {
  curl -sS --connect-timeout 3 --max-time 300 -X PUT "${BASE_URL}$2" \
    -H "Authorization: Bearer $1" \
    -H 'Content-Type: application/json' \
    -d "$3"
}

assert_governance_forbidden() {
  local token="$1"
  local role_label="$2"
  local preview_response create_response list_response get_response items_response review_response cancel_response

  preview_response="$(api_post "${token}" "/api/data-steward/projects/${FIXTURE_PROJECT_ID}/storage-reconciliation-batches:preview" '{}')"
  create_response="$(api_post "${token}" "/api/data-steward/projects/${FIXTURE_PROJECT_ID}/storage-reconciliation-batches" '{"confirmed":true}')"
  list_response="$(api_get "${token}" "/api/data-steward/projects/${FIXTURE_PROJECT_ID}/storage-reconciliation-batches")"
  get_response="$(api_get "${token}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}")"
  items_response="$(api_get "${token}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/items")"
  review_response="$(api_put "${token}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/items/${REVIEW_ITEM_ID}/review" '{"confirmed":true,"reviewStatus":"REJECTED","rowVersion":0}')"
  cancel_response="$(api_post "${token}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}:cancel" '{"confirmed":true}')"

  for response in \
    "${preview_response}" "${create_response}" "${list_response}" "${get_response}" \
    "${items_response}" "${review_response}" "${cancel_response}"; do
    if [[ "$(json_value "${response}" "payload['code']")" == "STORAGE_RECONCILIATION_FORBIDDEN" ]]; then
      pass "${role_label}被新接口超级管理员门禁拒绝"
    else
      fail "${role_label}访问治理接口未被拒绝"
    fi
  done
}

json_value() {
  RESPONSE="$1" EXPR="$2" python3 - <<'PY'
import json
import os
import sys

payload = json.loads(os.environ["RESPONSE"])
data = payload.get("data")
scope = {
    "__builtins__": {},
    "payload": payload,
    "data": data,
    "len": len,
    "all": all,
    "any": any,
    "int": int,
    "str": str,
    "set": set,
    "bool": bool,
    "sum": sum,
}
try:
    value = eval(os.environ["EXPR"], scope, scope)
except Exception:
    print(json.dumps(payload, ensure_ascii=False), file=sys.stderr)
    raise
if value is None:
    print("")
elif isinstance(value, bool):
    print("true" if value else "false")
else:
    print(value)
PY
}

assert_ok() {
  if RESPONSE="$2" python3 - <<'PY'
import json
import os
import sys
payload = json.loads(os.environ["RESPONSE"])
assert payload.get("code") == "OK", payload
assert payload.get("traceId"), payload
PY
  then
    pass "$1"
  else
    fail "$1"
  fi
}

assert_data() {
  if RESPONSE="$2" EXPR="$3" python3 - <<'PY'
import json
import os
import sys
payload = json.loads(os.environ["RESPONSE"])
data = payload.get("data")
scope = {
    "__builtins__": {},
    "payload": payload,
    "data": data,
    "len": len,
    "all": all,
    "any": any,
    "int": int,
    "str": str,
    "set": set,
    "bool": bool,
    "sum": sum,
}
try:
    assert eval(os.environ["EXPR"], scope, scope), payload
except Exception:
    print(json.dumps(payload, ensure_ascii=False), file=sys.stderr)
    raise
PY
  then
    pass "$1"
  else
    fail "$1"
  fi
}

assert_forbidden_free() {
  if PAYLOAD="$2" python3 - <<'PY'
import os
import re
payload = os.environ["PAYLOAD"]
patterns = [
    r"/Volumes(?:/|$)", r"/Users(?:/|$)", r"/private(?:/|$)", r"/tmp(?:/|$)",
    r"smb://", r"nas://", r"storage_path", r"storagePath", r"storage_uri",
    r"storageUri", r"storage_key", r"storageKey", r"object_key", r"objectKey",
    r'"bucket"\s*:', r"raw db row", r"raw row", r"\bselect\s+.+\s+from\b",
    r"\binsert\s+into\b", r"\bupdate\s+.+\s+set\b", r"\bdelete\s+from\b",
    r'"token"\s*:', r'"secret"\s*:', r'"password"\s*:',
]
for pattern in patterns:
    if re.search(pattern, payload, flags=re.IGNORECASE | re.DOTALL):
        raise AssertionError(pattern)
PY
  then
    pass "$1"
  else
    fail "$1"
  fi
}

fixture_db_snapshot() {
  mysql_exec "
    SELECT SHA2(GROUP_CONCAT(CONCAT_WS('|', id, deleted, storage_uri, storage_key,
      COALESCE(logical_path, ''), source_state) ORDER BY id SEPARATOR '||'), 256)
    FROM data_file_resources WHERE project_id=${FIXTURE_PROJECT_ID};
    SELECT CONCAT(
      (SELECT COUNT(1) FROM data_file_ownership_assignments WHERE project_id=${FIXTURE_PROJECT_ID} AND deleted=0), ':',
      (SELECT COUNT(1) FROM work_delivery_bindings WHERE project_id=${FIXTURE_PROJECT_ID} AND deleted=0), ':',
      (SELECT COUNT(1) FROM data_model_integrations WHERE project_id=${FIXTURE_PROJECT_ID} AND deleted=0), ':',
      (SELECT COUNT(1) FROM data_file_object_versions version JOIN data_file_resources file ON file.id=version.file_id
        WHERE file.project_id=${FIXTURE_PROJECT_ID} AND version.active=1 AND version.deleted=0)
    );
  " 2>/dev/null | tr '\n' '|'
}

fixture_fs_snapshot() {
  find "${FIXTURE_DIR}/current" -type f -exec stat -f '%N|%z|%m' {} \; | sort | shasum -a 256 | awk '{print $1}'
}

cleanup_fixture() {
  if [[ -n "${FIXTURE_PROJECT_ID}" ]]; then
    mysql_exec "DELETE FROM core_audit_logs WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM data_storage_reconciliation_items WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM data_storage_reconciliation_batches WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE version FROM data_file_object_versions version JOIN data_file_resources file ON file.id=version.file_id WHERE file.project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM data_file_ownership_assignments WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM work_delivery_bindings WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM data_model_integrations WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    [[ -n "${FIXTURE_OBJECT_ID}" ]] && mysql_exec "DELETE FROM data_storage_objects WHERE id=${FIXTURE_OBJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM data_asset_scan_tasks WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM data_file_resources WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM data_asset_project_path_mappings WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM core_user_project_roles WHERE project_id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
    mysql_exec "DELETE FROM core_projects WHERE id=${FIXTURE_PROJECT_ID};" >/dev/null 2>&1 || true
  fi
  if [[ -n "${FIXTURE_PROJECT_ADMIN_ID}" ]]; then
    mysql_exec "DELETE FROM core_users WHERE id=${FIXTURE_PROJECT_ADMIN_ID};" >/dev/null 2>&1 || true
  fi
  [[ -n "${FIXTURE_DIR}" ]] && rm -rf "${FIXTURE_DIR}" >/dev/null 2>&1 || true
}
trap cleanup_fixture EXIT

printf 'M3Y-2A ledger governance draft smoke\n'

if [[ "$(mysql_exec "SELECT COUNT(1) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('data_storage_reconciliation_batches','data_storage_reconciliation_items');" 2>/dev/null)" == "2" ]]; then
  pass "治理草案两张追加表已创建"
else
  fail "治理草案表未完整创建"
fi

ADMIN_LOGIN="$(login "${ADMIN_USER}" "${ADMIN_PASSWORD}")"
assert_ok "超级管理员登录" "${ADMIN_LOGIN}"
ADMIN_TOKEN="$(json_value "${ADMIN_LOGIN}" "data['accessToken']")"
VIEWER_LOGIN="$(login "${VIEWER_USER}" "${VIEWER_PASSWORD}")"
assert_ok "普通查看者登录" "${VIEWER_LOGIN}"
VIEWER_TOKEN="$(json_value "${VIEWER_LOGIN}" "data['accessToken']")"
ENGINEER_LOGIN="$(login "${ENGINEER_USER}" "${ENGINEER_PASSWORD}")"
assert_ok "交付工程师登录" "${ENGINEER_LOGIN}"
ENGINEER_TOKEN="$(json_value "${ENGINEER_LOGIN}" "data['accessToken']")"

RUN_ID="$(date +%s)-$$"
FIXTURE_DIR="$(mktemp -d "/tmp/m3y2a-${RUN_ID}-XXXX")"
mkdir -p "${FIXTURE_DIR}/current/a" "${FIXTURE_DIR}/current/b" "${FIXTURE_DIR}/legacy"
for name in unique ownership delivery model object unreadable checksum-mismatch; do
  printf 'M3Y2A-fixture-content' > "${FIXTURE_DIR}/current/a/${name}.pdf"
done
printf 'M3Y2A-fixture-content' > "${FIXTURE_DIR}/current/a/ambiguous.pdf"
printf 'M3Y2A-fixture-content' > "${FIXTURE_DIR}/current/b/ambiguous.pdf"

ADMIN_ID="$(mysql_exec "SELECT id FROM core_users WHERE username='${ADMIN_USER}' AND status='ACTIVE' AND deleted=0 LIMIT 1;")"
mysql_exec "
  INSERT INTO core_projects (
    code, name, industry_type, project_stage, project_manager_name,
    asset_status, asset_source, status, created_by, updated_by
  ) VALUES (
    'M3Y2A_FIXTURE_${RUN_ID}', 'M3Y-2A 隔离治理夹具', 'BIM', 'SMOKE', 'M3Y-2A',
    'ACTIVE', 'M3Y2A_FIXTURE', 'ACTIVE', ${ADMIN_ID}, ${ADMIN_ID}
  );
"
FIXTURE_PROJECT_ID="$(mysql_exec "SELECT id FROM core_projects WHERE code='M3Y2A_FIXTURE_${RUN_ID}' AND deleted=0 LIMIT 1;")"
mysql_exec "
  INSERT INTO core_user_project_roles (user_id, project_id, role_id, created_by, updated_by)
  SELECT ${ADMIN_ID}, ${FIXTURE_PROJECT_ID}, id, ${ADMIN_ID}, ${ADMIN_ID}
  FROM core_roles WHERE code='PROJECT_ADMIN' AND deleted=0 LIMIT 1;
  INSERT INTO core_users (username, password_hash, display_name, status, created_by, updated_by)
  VALUES ('m3y2a.project-admin.${RUN_ID}', '{noop}M3Y2A@123', 'M3Y-2A 临时项目管理员', 'ACTIVE', ${ADMIN_ID}, ${ADMIN_ID});
  INSERT INTO data_asset_project_path_mappings (
    project_id, provider_code, nas_path, match_strategy, enabled, sort_order,
    remark, created_by, updated_by
  ) VALUES (
    ${FIXTURE_PROJECT_ID}, 'NAS', '${FIXTURE_DIR}', 'PREFIX', 1, -100,
    'M3Y2A isolated fixture', ${ADMIN_ID}, ${ADMIN_ID}
  );
"
FIXTURE_PROJECT_ADMIN_ID="$(mysql_exec "SELECT id FROM core_users WHERE username='m3y2a.project-admin.${RUN_ID}' AND deleted=0 LIMIT 1;")"
mysql_exec "
  INSERT INTO core_user_project_roles (user_id, project_id, role_id, created_by, updated_by)
  SELECT ${FIXTURE_PROJECT_ADMIN_ID}, ${FIXTURE_PROJECT_ID}, id, ${ADMIN_ID}, ${ADMIN_ID}
  FROM core_roles WHERE code='PROJECT_ADMIN' AND deleted=0 LIMIT 1;
"
PROJECT_ADMIN_LOGIN="$(login "m3y2a.project-admin.${RUN_ID}" 'M3Y2A@123')"
assert_ok "隔离项目管理员登录" "${PROJECT_ADMIN_LOGIN}"
PROJECT_ADMIN_TOKEN="$(json_value "${PROJECT_ADMIN_LOGIN}" "data['accessToken']")"

GATE_NOT_READY="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/projects/${FIXTURE_PROJECT_ID}/storage-reconciliation-batches:preview" '{}')"
assert_data "未满足扫描门禁时拒绝预览/生成" "${GATE_NOT_READY}" \
  "payload['code'] == 'STORAGE_RECONCILIATION_GATE_NOT_READY' and payload['traceId']"

for name in unique ambiguous no-match ownership delivery model object unreadable; do
  checksum="checksum-${name}"
  source_state="SOURCE_MISSING_CONFIRMED"
  missing_count=3
  [[ "${name}" == "no-match" ]] && checksum="checksum-no-match-source"
  if [[ "${name}" == "unreadable" ]]; then
    source_state="SOURCE_UNREADABLE"
    missing_count=0
  fi
  mysql_exec "
    INSERT INTO data_file_resources (
      project_id, original_name, file_kind, size_bytes, storage_uri, checksum,
      storage_provider, storage_key, logical_path, source_path_digest, source_type,
      source_state, source_missing_count, source_state_updated_at,
      version_no, process_status, review_status, confidence_level, created_by, updated_by
    ) VALUES (
      ${FIXTURE_PROJECT_ID}, '${name}.pdf', 'DOCUMENT', 22,
      'nas://${FIXTURE_DIR}/legacy/${name}.pdf', '${checksum}', 'NAS',
      '${FIXTURE_DIR}/legacy/${name}.pdf', 'legacy/${name}.pdf',
      SHA2('${FIXTURE_DIR}/legacy/${name}.pdf', 256), 'NAS_SCAN',
      '${source_state}', ${missing_count}, CURRENT_TIMESTAMP,
      'V1', 'PROCESSED', 'APPROVED', 'HIGH', ${ADMIN_ID}, ${ADMIN_ID}
    );
  "
done

for name in unique ownership delivery model object unreadable; do
  mysql_exec "
    INSERT INTO data_file_resources (
      project_id, original_name, file_kind, size_bytes, storage_uri, checksum,
      storage_provider, storage_key, logical_path, source_path_digest, source_type,
      source_state, source_missing_count, source_state_updated_at,
      version_no, process_status, review_status, confidence_level, created_by, updated_by
    ) VALUES (
      ${FIXTURE_PROJECT_ID}, '${name}.pdf', 'DOCUMENT', 22,
      'nas://${FIXTURE_DIR}/current/a/${name}.pdf', 'checksum-${name}', 'NAS',
      '${FIXTURE_DIR}/current/a/${name}.pdf', 'current/a/${name}.pdf',
      SHA2('${FIXTURE_DIR}/current/a/${name}.pdf', 256), 'NAS_SCAN',
      'SOURCE_ACTIVE', 0, CURRENT_TIMESTAMP,
      'V1', 'PROCESSED', 'APPROVED', 'HIGH', ${ADMIN_ID}, ${ADMIN_ID}
    );
  "
done
mysql_exec "
  INSERT INTO data_file_resources (
    project_id, original_name, file_kind, size_bytes, storage_uri, checksum,
    storage_provider, storage_key, logical_path, source_path_digest, source_type,
    source_state, source_missing_count, source_state_updated_at,
    version_no, process_status, review_status, confidence_level, created_by, updated_by
  ) VALUES
    (${FIXTURE_PROJECT_ID}, 'ambiguous.pdf', 'DOCUMENT', 22,
      'nas://${FIXTURE_DIR}/current/a/ambiguous.pdf', 'checksum-ambiguous', 'NAS',
      '${FIXTURE_DIR}/current/a/ambiguous.pdf', 'current/a/ambiguous.pdf',
      SHA2('${FIXTURE_DIR}/current/a/ambiguous.pdf', 256), 'NAS_SCAN',
      'SOURCE_ACTIVE', 0, CURRENT_TIMESTAMP, 'V1', 'PROCESSED', 'APPROVED', 'HIGH', ${ADMIN_ID}, ${ADMIN_ID}),
    (${FIXTURE_PROJECT_ID}, 'ambiguous.pdf', 'DOCUMENT', 22,
      'nas://${FIXTURE_DIR}/current/b/ambiguous.pdf', 'checksum-ambiguous', 'NAS',
      '${FIXTURE_DIR}/current/b/ambiguous.pdf', 'current/b/ambiguous.pdf',
      SHA2('${FIXTURE_DIR}/current/b/ambiguous.pdf', 256), 'NAS_SCAN',
      'SOURCE_ACTIVE', 0, CURRENT_TIMESTAMP, 'V1', 'PROCESSED', 'APPROVED', 'HIGH', ${ADMIN_ID}, ${ADMIN_ID}),
    (${FIXTURE_PROJECT_ID}, 'no-match.pdf', 'DOCUMENT', 22,
      'nas://${FIXTURE_DIR}/current/a/checksum-mismatch.pdf', 'checksum-no-match-candidate', 'NAS',
      '${FIXTURE_DIR}/current/a/checksum-mismatch.pdf', 'current/a/checksum-mismatch.pdf',
      SHA2('${FIXTURE_DIR}/current/a/checksum-mismatch.pdf', 256), 'NAS_SCAN',
      'SOURCE_ACTIVE', 0, CURRENT_TIMESTAMP, 'V1', 'PROCESSED', 'APPROVED', 'HIGH', ${ADMIN_ID}, ${ADMIN_ID});
"

OWNERSHIP_SOURCE_ID="$(mysql_exec "SELECT id FROM data_file_resources WHERE project_id=${FIXTURE_PROJECT_ID} AND original_name='ownership.pdf' AND source_state='SOURCE_MISSING_CONFIRMED' LIMIT 1;")"
DELIVERY_SOURCE_ID="$(mysql_exec "SELECT id FROM data_file_resources WHERE project_id=${FIXTURE_PROJECT_ID} AND original_name='delivery.pdf' AND source_state='SOURCE_MISSING_CONFIRMED' LIMIT 1;")"
MODEL_SOURCE_ID="$(mysql_exec "SELECT id FROM data_file_resources WHERE project_id=${FIXTURE_PROJECT_ID} AND original_name='model.pdf' AND source_state='SOURCE_MISSING_CONFIRMED' LIMIT 1;")"
OBJECT_SOURCE_ID="$(mysql_exec "SELECT id FROM data_file_resources WHERE project_id=${FIXTURE_PROJECT_ID} AND original_name='object.pdf' AND source_state='SOURCE_MISSING_CONFIRMED' LIMIT 1;")"
UNREADABLE_SOURCE_ID="$(mysql_exec "SELECT id FROM data_file_resources WHERE project_id=${FIXTURE_PROJECT_ID} AND original_name='unreadable.pdf' AND source_state='SOURCE_UNREADABLE' LIMIT 1;")"
DELIVERABLE_TYPE_ID="$(mysql_exec "SELECT id FROM masterdata_deliverable_types WHERE deleted=0 ORDER BY id LIMIT 1;")"
mysql_exec "
  INSERT INTO data_file_ownership_assignments (
    project_id, file_id, node_key, node_label, node_path, ownership_type,
    status, confidence, source, reason, created_by, updated_by
  ) VALUES
    (
      ${FIXTURE_PROJECT_ID}, ${OWNERSHIP_SOURCE_ID}, 'fixture-node', '隔离节点',
      'fixture/node', 'PROCESS', 'CONFIRMED', 'HIGH', 'MANUAL',
      'M3Y2A reference fixture', ${ADMIN_ID}, ${ADMIN_ID}
    ),
    (
      ${FIXTURE_PROJECT_ID}, ${UNREADABLE_SOURCE_ID}, 'unreadable-node', '不可读恢复节点',
      'fixture/unreadable', 'PROCESS', 'CONFIRMED', 'HIGH', 'MANUAL',
      'M3Y2A unreadable priority fixture', ${ADMIN_ID}, ${ADMIN_ID}
    );
  INSERT INTO work_delivery_bindings (
    project_id, view_type, deliverable_type_id, file_resource_id,
    binding_status, review_status, created_by, updated_by
  ) VALUES (
    ${FIXTURE_PROJECT_ID}, 'DOCUMENT', ${DELIVERABLE_TYPE_ID}, ${DELIVERY_SOURCE_ID},
    'BOUND', 'PENDING', ${ADMIN_ID}, ${ADMIN_ID}
  );
  INSERT INTO data_model_integrations (
    project_id, name, model_file_id, version_no, status, component_count,
    created_by, updated_by
  ) VALUES (
    ${FIXTURE_PROJECT_ID}, 'M3Y2A fixture model ${RUN_ID}', ${MODEL_SOURCE_ID},
    'V1', 'DRAFT', 0, ${ADMIN_ID}, ${ADMIN_ID}
  );
  INSERT INTO data_storage_objects (
    provider, bucket, object_key, storage_state, migration_status, created_by, updated_by
  ) VALUES (
    'M3Y2A_FIXTURE', 'fixture-only', 'fixture/${RUN_ID}', 'OBJECT_STORED',
    'COMPLETED', ${ADMIN_ID}, ${ADMIN_ID}
  );
"
FIXTURE_OBJECT_ID="$(mysql_exec "SELECT id FROM data_storage_objects WHERE provider='M3Y2A_FIXTURE' AND object_key='fixture/${RUN_ID}' AND deleted=0 LIMIT 1;")"
mysql_exec "
  INSERT INTO data_file_object_versions (
    file_id, storage_object_id, version_no, active, storage_state,
    migration_status, size_bytes, created_by, updated_by
  ) VALUES (
    ${OBJECT_SOURCE_ID}, ${FIXTURE_OBJECT_ID}, 'V1', 1, 'OBJECT_STORED',
    'COMPLETED', 22, ${ADMIN_ID}, ${ADMIN_ID}
  );
  INSERT INTO data_asset_scan_tasks (
    root_code, root_path, project_id, project_code, \`recursive\`,
    skip_low_value_directories, status, failed_count, skipped_directories,
    cancel_requested, scan_report_json, started_at, completed_at, created_by, updated_by
  ) VALUES (
    'M3Y2A_GATE_${RUN_ID}', '${FIXTURE_DIR}', ${FIXTURE_PROJECT_ID}, 'M3Y2A_FIXTURE', 1,
    0, 'SUCCEEDED', 0, 0, 0,
    JSON_OBJECT('sourceStateGateVersion', 'M3Y1_F1', 'sourceStateGateApplied', TRUE),
    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ${ADMIN_ID}, ${ADMIN_ID}
  );
"
pass "隔离项目、三类匹配、不可读源文件与四类业务引用夹具已准备"

DB_BEFORE="$(fixture_db_snapshot)"
FS_BEFORE="$(fixture_fs_snapshot)"

CONFIRM_FALSE="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/projects/${FIXTURE_PROJECT_ID}/storage-reconciliation-batches" '{"confirmed":false}')"
assert_data "confirmed=false 拒绝持久化" "${CONFIRM_FALSE}" \
  "payload['code'] == 'CONFIRMATION_REQUIRED' and payload['traceId']"

PREVIEW="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/projects/${FIXTURE_PROJECT_ID}/storage-reconciliation-batches:preview" '{}')"
assert_ok "隔离项目治理草案只读预览返回 OK" "${PREVIEW}"
assert_data "unique / ambiguous / no-match 与四类阻塞分类正确" "${PREVIEW}" \
  "data['dryRun'] is True and data['persisted'] is False and int(data['totalCount']) == 8 and int(data['uniqueCount']) == 6 and int(data['ambiguousCount']) == 1 and int(data['noMatchCount']) == 1 and int(data['blockedCount']) == 5"
assert_forbidden_free "预览响应禁出字段扫描通过" "${PREVIEW}"

CREATE_ONE="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/projects/${FIXTURE_PROJECT_ID}/storage-reconciliation-batches" '{"confirmed":true}')"
assert_ok "人工确认后生成治理草案" "${CREATE_ONE}"
FIXTURE_BATCH_ID="$(json_value "${CREATE_ONE}" "data['batchId']")"
CREATE_TWO="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/projects/${FIXTURE_PROJECT_ID}/storage-reconciliation-batches" '{"confirmed":true}')"
assert_data "相同扫描证据重复提交幂等复用" "${CREATE_TWO}" \
  "int(data['batchId']) == int('${FIXTURE_BATCH_ID}')"

BATCH_LIST="$(api_get "${ADMIN_TOKEN}" "/api/data-steward/projects/${FIXTURE_PROJECT_ID}/storage-reconciliation-batches")"
assert_data "项目草案列表可查询" "${BATCH_LIST}" \
  "len(data) == 1 and int(data[0]['batchId']) == int('${FIXTURE_BATCH_ID}')"
BATCH_DETAIL="$(api_get "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}")"
assert_data "草案详情统计与预览一致" "${BATCH_DETAIL}" \
  "int(data['totalCount']) == 8 and int(data['blockedCount']) == 5 and data['status'] == 'DRAFT'"

PAGE_ONE="$(api_get "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/items?pageNo=1&pageSize=2")"
assert_data "治理条目按真实分页返回" "${PAGE_ONE}" \
  "int(data['pageNo']) == 1 and int(data['pageSize']) == 2 and int(data['total']) == 8 and len(data['items']) == 2"
AMBIGUOUS_ITEMS="$(api_get "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/items?matchStatus=AMBIGUOUS&pageNo=1&pageSize=20")"
assert_data "歧义条目保留完整候选 ID 且未自动选中" "${AMBIGUOUS_ITEMS}" \
  "int(data['total']) == 1 and data['items'][0]['candidateFileId'] is None and int(data['items'][0]['candidateCount']) == 2 and len(data['items'][0]['candidateFileIds']) == 2"
BLOCKED_ITEMS="$(api_get "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/items?blockedOnly=true&pageNo=1&pageSize=20")"
assert_data "四类业务引用均进入阻塞池" "${BLOCKED_ITEMS}" \
  "int(data['total']) == 5 and sum(int(row['ownershipReferenceCount']) for row in data['items']) == 2 and sum(int(row['deliveryReferenceCount']) for row in data['items']) == 1 and sum(int(row['modelReferenceCount']) for row in data['items']) == 1 and sum(int(row['activeObjectVersionCount']) for row in data['items']) == 1 and all(row['reviewStatus'] == 'BLOCKED' for row in data['items'])"
assert_data "不可读源文件即使有唯一候选和业务引用也固定阻塞" "${BLOCKED_ITEMS}" \
  "len([row for row in data['items'] if row['sourceFileName'] == 'unreadable.pdf' and row['sourceStateBefore'] == 'SOURCE_UNREADABLE' and row['matchStatus'] == 'UNIQUE' and int(row['candidateCount']) == 1 and row['reviewStatus'] == 'BLOCKED' and row['blockCode'] == 'SOURCE_UNREADABLE_REQUIRES_RECOVERY' and int(row['ownershipReferenceCount']) == 1]) == 1"

UNREADABLE_ITEM_ID="$(json_value "${BLOCKED_ITEMS}" "[row for row in data['items'] if row['sourceFileName'] == 'unreadable.pdf'][0]['itemId']")"
UNREADABLE_ROW_VERSION="$(json_value "${BLOCKED_ITEMS}" "[row for row in data['items'] if row['sourceFileName'] == 'unreadable.pdf'][0]['rowVersion']")"
UNREADABLE_RESTORE="$(api_put "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/items/${UNREADABLE_ITEM_ID}/review" "{\"confirmed\":true,\"reviewStatus\":\"PENDING\",\"rowVersion\":${UNREADABLE_ROW_VERSION}}")"
assert_data "不可读源文件不得恢复为普通待复核" "${UNREADABLE_RESTORE}" \
  "payload['code'] == 'STORAGE_RECONCILIATION_ITEM_BLOCKED' and payload['traceId']"

PENDING_ITEMS="$(api_get "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/items?reviewStatus=PENDING&pageNo=1&pageSize=20")"
REVIEW_ITEM_ID="$(json_value "${PENDING_ITEMS}" "data['items'][0]['itemId']")"
REVIEW_ROW_VERSION="$(json_value "${PENDING_ITEMS}" "data['items'][0]['rowVersion']")"
APPLY_REJECTED="$(api_put "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/items/${REVIEW_ITEM_ID}/review" "{\"confirmed\":true,\"reviewStatus\":\"APPLIED\",\"rowVersion\":${REVIEW_ROW_VERSION}}")"
assert_data "M3Y-2A 明确拒绝 apply 状态" "${APPLY_REJECTED}" \
  "payload['code'] == 'STORAGE_RECONCILIATION_REVIEW_STATUS_INVALID' and payload['traceId']"
REJECTED="$(api_put "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/items/${REVIEW_ITEM_ID}/review" "{\"confirmed\":true,\"reviewStatus\":\"REJECTED\",\"rowVersion\":${REVIEW_ROW_VERSION}}")"
assert_data "治理条目可标记不处理" "${REJECTED}" \
  "data['reviewStatus'] == 'REJECTED' and int(data['rowVersion']) == int('${REVIEW_ROW_VERSION}') + 1"
RESTORE_VERSION="$(json_value "${REJECTED}" "data['rowVersion']")"
RESTORED="$(api_put "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/items/${REVIEW_ITEM_ID}/review" "{\"confirmed\":true,\"reviewStatus\":\"PENDING\",\"rowVersion\":${RESTORE_VERSION}}")"
assert_data "不处理条目可恢复待复核" "${RESTORED}" \
  "data['reviewStatus'] == 'PENDING' and int(data['rowVersion']) == int('${RESTORE_VERSION}') + 1"

assert_governance_forbidden "${VIEWER_TOKEN}" "普通查看者"
assert_governance_forbidden "${ENGINEER_TOKEN}" "交付工程师"
assert_governance_forbidden "${PROJECT_ADMIN_TOKEN}" "项目管理员"

assert_forbidden_free "草案、分页和复核响应禁出字段扫描通过" \
  "${CREATE_ONE}${BATCH_LIST}${BATCH_DETAIL}${PAGE_ONE}${AMBIGUOUS_ITEMS}${BLOCKED_ITEMS}${REJECTED}${RESTORED}"

CANCELED="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}:cancel" '{"confirmed":true}')"
assert_data "取消草案只更新草案状态并保留证据" "${CANCELED}" "data['status'] == 'CANCELED'"
AUDIT_COUNT="$(mysql_exec "SELECT COUNT(1) FROM core_audit_logs WHERE project_id=${FIXTURE_PROJECT_ID} AND action_code IN ('storage.reconciliation.governance.create','storage.reconciliation.governance.review','storage.reconciliation.governance.cancel');")"
[[ "${AUDIT_COUNT}" == "4" ]] && pass "创建、两次复核和取消均写入审计" || fail "治理审计数量异常：${AUDIT_COUNT}"

DB_AFTER="$(fixture_db_snapshot)"
FS_AFTER="$(fixture_fs_snapshot)"
[[ "${DB_BEFORE}" == "${DB_AFTER}" ]] \
  && pass "草案操作前后文件台账与四类业务引用完全不变" \
  || fail "草案操作修改了文件台账或业务引用"
[[ "${FS_BEFORE}" == "${FS_AFTER}" ]] \
  && pass "隔离 NAS 文件 size/mtime 完全不变" \
  || fail "隔离 NAS 文件发生变化"

REAL_PREVIEW="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/projects/${REAL_PROJECT_ID}/storage-reconciliation-batches:preview" '{}')"
REAL_PREVIEW_CODE="$(json_value "${REAL_PREVIEW}" "payload['code']")"
if [[ "${REAL_PREVIEW_CODE}" == "OK" || "${REAL_PREVIEW_CODE}" == "STORAGE_RECONCILIATION_GATE_NOT_READY" ]]; then
  pass "真实项目 ${REAL_PROJECT_ID} 只读预览成功或按扫描门禁受控阻断"
else
  fail "真实项目 ${REAL_PROJECT_ID} 只读预览返回非预期状态"
fi
if [[ "${REAL_PREVIEW_CODE}" == "OK" ]]; then
  assert_data "真实项目预览数量守恒且未持久化" "${REAL_PREVIEW}" \
    "data['dryRun'] is True and data['persisted'] is False and int(data['totalCount']) == int(data['uniqueCount']) + int(data['ambiguousCount']) + int(data['noMatchCount'])"
elif [[ "$(json_value "${REAL_PREVIEW}" "payload['data'] is None and bool(payload['traceId'])")" == "true" ]]; then
  pass "真实项目扫描资格不足时 fail-closed 且未伪造预览数据"
else
  fail "真实项目扫描门禁响应不符合 fail-closed 约束"
fi
assert_forbidden_free "真实项目预览禁出字段扫描通过" "${REAL_PREVIEW}"
REAL_BATCH_COUNT="$(mysql_exec "SELECT COUNT(1) FROM data_storage_reconciliation_batches WHERE project_id=${REAL_PROJECT_ID} AND deleted=0;")"
[[ "${REAL_BATCH_COUNT}" == "0" ]] \
  && pass "专项脚本未为真实项目 ${REAL_PROJECT_ID} 创建治理草案" \
  || fail "真实项目 ${REAL_PROJECT_ID} 存在治理草案，需确认是否为脚本外人工数据"

CLEANED_PROJECT_ID="${FIXTURE_PROJECT_ID}"
cleanup_fixture
if [[ "$(mysql_exec "SELECT COUNT(1) FROM core_projects WHERE id=${CLEANED_PROJECT_ID};")" == "0" ]] && [[ ! -e "${FIXTURE_DIR}" ]]; then
  pass "隔离数据库与临时文件夹已完整清理"
else
  fail "隔离夹具清理不完整"
fi
FIXTURE_PROJECT_ID=""
FIXTURE_DIR=""
FIXTURE_PROJECT_ADMIN_ID=""

printf '\nM3Y-2A smoke result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
