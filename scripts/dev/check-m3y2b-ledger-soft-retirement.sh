#!/usr/bin/env bash
# M3Y-2B: isolated human-confirmed ledger soft-retirement and rollback smoke.
set -euo pipefail

INT_BE1_BASE_URL_EXPLICIT="${BASE_URL+x}"
INT_BE1_DB_CONTAINER_EXPLICIT="${DB_CONTAINER+x}"
INT_BE1_DB_NAME_EXPLICIT="${DB_NAME+x}"
INT_BE1_DB_USER_EXPLICIT="${DB_USER+x}"
INT_BE1_DB_PASSWORD_EXPLICIT="${DB_PASSWORD+x}"
BASE_URL="${BASE_URL:-http://127.0.0.1:18185}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"
DB_ROOT_USER="${DB_ROOT_USER:-root}"
DB_ROOT_PASSWORD="${DB_ROOT_PASSWORD:-root123}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
VIEWER_USER="${VIEWER_USER:-phase2.viewer}"
VIEWER_PASSWORD="${VIEWER_PASSWORD:-Viewer@123}"
ENGINEER_USER="${ENGINEER_USER:-delivery.engineer}"
ENGINEER_PASSWORD="${ENGINEER_PASSWORD:-Engineer@123}"
REAL_PROJECT_ID="${REAL_PROJECT_ID:-518}"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=scripts/dev/lib/int-be1-candidate-db.sh
source "${SCRIPT_DIR}/lib/int-be1-candidate-db.sh"
int_be1_bind_candidate_db

PASS=0
FAIL=0
FIXTURE_DIR=""
FIXTURE_PROJECT_ID=""
FIXTURE_USER_ID=""
FIXTURE_BATCH_ID=""
EMPTY_DB=""
EMPTY_USER=""
EMPTY_PID=""
EMPTY_DIR=""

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

mysql_root() {
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_ROOT_USER}" -N -B -e "$1"
}

formal_mysql() {
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_ROOT_USER}" "${FORMAL_DB}" -N -B -e "$1"
}

login() {
  curl -sS --connect-timeout 3 --max-time 30 -X POST "${BASE_URL}/api/core/auth/login" \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"$1\",\"password\":\"$2\"}"
}

api_get() {
  curl -sS --connect-timeout 3 --max-time 120 "${BASE_URL}$2" \
    -H "Authorization: Bearer $1"
}

api_post() {
  curl -sS --connect-timeout 3 --max-time 120 -X POST "${BASE_URL}$2" \
    -H "Authorization: Bearer $1" -H 'Content-Type: application/json' -d "$3"
}

api_put() {
  curl -sS --connect-timeout 3 --max-time 120 -X PUT "${BASE_URL}$2" \
    -H "Authorization: Bearer $1" -H 'Content-Type: application/json' -d "$3"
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
    "all": all,
    "any": any,
    "int": int,
    "str": str,
    "sum": sum,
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
  if [[ "$(json_value "$2" "payload.get('code')")" == "OK" ]] \
    && [[ -n "$(json_value "$2" "payload.get('traceId')")" ]]; then
    pass "$1"
  else
    fail "$1"
  fi
}

assert_code() {
  if [[ "$(json_value "$2" "payload.get('code')")" == "$3" ]] \
    && [[ -n "$(json_value "$2" "payload.get('traceId')")" ]]; then
    pass "$1"
  else
    fail "$1"
  fi
}

assert_data() {
  if RESPONSE="$2" EXPR="$3" python3 - <<'PY'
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
    "int": int,
    "str": str,
    "sum": sum,
}
assert payload.get("code") == "OK", payload
assert payload.get("traceId"), payload
assert eval(os.environ["EXPR"], scope, scope), payload
PY
  then
    pass "$1"
  else
    fail "$1"
  fi
}

assert_safe() {
  if PAYLOAD="$2" python3 - <<'PY'
import os
import re

payload = os.environ["PAYLOAD"]
patterns = [
    r"/Volumes(?:/|$)", r"/Users(?:/|$)", r"/private(?:/|$)", r"/tmp(?:/|$)",
    r"smb://", r"nas://", r'"storage_path"\s*:', r'"storagePath"\s*:',
    r'"storage_uri"\s*:', r'"storageUri"\s*:', r'"storage_key"\s*:',
    r'"storageKey"\s*:', r'"object_key"\s*:', r'"objectKey"\s*:',
    r'"bucket"\s*:', r'"password"\s*:', r'"secret"\s*:', r'"token"\s*:',
    r"raw db row", r"raw row", r"\bselect\s+.+\s+from\b", r"\binsert\s+into\b",
    r"\bupdate\s+.+\s+set\b", r"\bdelete\s+from\b",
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

uuid() {
  python3 - <<'PY'
import uuid
print(uuid.uuid4())
PY
}

listener_pid() {
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -n 1 || true
}

process_jar() {
  PID_VALUE="$1" python3 - <<'PY'
import os
import shlex
import subprocess

command = subprocess.check_output(["ps", "-p", os.environ["PID_VALUE"], "-o", "command="], text=True).strip()
parts = shlex.split(command)
print(parts[parts.index("-jar") + 1])
PY
}

project_518_snapshot() {
  local mode="$1"
  local query="SELECT CONCAT(
    (SELECT COUNT(1) FROM data_file_resources WHERE project_id=${REAL_PROJECT_ID}), ':',
    (SELECT COUNT(1) FROM data_storage_reconciliation_batches WHERE project_id=${REAL_PROJECT_ID}), ':',
    (SELECT COUNT(1) FROM data_storage_reconciliation_items WHERE project_id=${REAL_PROJECT_ID}), ':',
    (SELECT COUNT(1) FROM data_storage_reconciliation_executions WHERE project_id=${REAL_PROJECT_ID})
  );"
  if [[ "${mode}" == "formal" ]]; then
    # Formal V48 has no execution table yet, so its immutable snapshot uses existing entities only.
    formal_mysql "SELECT CONCAT(
      (SELECT COUNT(1) FROM data_file_resources WHERE project_id=${REAL_PROJECT_ID}), ':',
      (SELECT COUNT(1) FROM data_storage_reconciliation_batches WHERE project_id=${REAL_PROJECT_ID}), ':',
      (SELECT COUNT(1) FROM data_storage_reconciliation_items WHERE project_id=${REAL_PROJECT_ID})
    );"
  else
    mysql_exec "${query}"
  fi
}

cleanup() {
  set +e
  if [[ -n "${EMPTY_PID}" ]] && kill -0 "${EMPTY_PID}" >/dev/null 2>&1; then
    kill "${EMPTY_PID}" >/dev/null 2>&1
    wait "${EMPTY_PID}" >/dev/null 2>&1
  fi
  if [[ -n "${EMPTY_DB}" ]]; then
    mysql_root "DROP DATABASE IF EXISTS \`${EMPTY_DB}\`; DROP USER IF EXISTS '${EMPTY_USER}'@'%';" >/dev/null 2>&1
  fi
  if [[ -n "${FIXTURE_PROJECT_ID}" ]]; then
    mysql_exec "
      DELETE snapshot FROM data_storage_reconciliation_execution_items snapshot
      JOIN data_storage_reconciliation_executions execution ON execution.id=snapshot.execution_id
      WHERE execution.project_id=${FIXTURE_PROJECT_ID};
      DELETE FROM data_storage_reconciliation_executions WHERE project_id=${FIXTURE_PROJECT_ID};
      DELETE FROM core_audit_logs WHERE project_id=${FIXTURE_PROJECT_ID};
      DELETE FROM data_file_ownership_assignments WHERE project_id=${FIXTURE_PROJECT_ID};
      DELETE FROM data_storage_reconciliation_items WHERE project_id=${FIXTURE_PROJECT_ID};
      DELETE FROM data_storage_reconciliation_batches WHERE project_id=${FIXTURE_PROJECT_ID};
      DELETE FROM data_file_resources WHERE project_id=${FIXTURE_PROJECT_ID};
      DELETE FROM core_user_project_roles WHERE project_id=${FIXTURE_PROJECT_ID};
      DELETE FROM core_projects WHERE id=${FIXTURE_PROJECT_ID};
    " >/dev/null 2>&1
  fi
  if [[ -n "${FIXTURE_USER_ID}" ]]; then
    mysql_exec "DELETE FROM core_users WHERE id=${FIXTURE_USER_ID};" >/dev/null 2>&1
  fi
  [[ -n "${FIXTURE_DIR}" ]] && rm -rf "${FIXTURE_DIR}" >/dev/null 2>&1
  [[ -n "${EMPTY_DIR}" ]] && rm -rf "${EMPTY_DIR}" >/dev/null 2>&1
}
trap cleanup EXIT

printf 'M3Y-2B ledger soft-retirement isolated smoke\n'

if [[ "${CANDIDATE_PORT:-}" =~ ^1818[45]$ ]] \
  && [[ "${DB_NAME}" == "${CANDIDATE_SCHEMA}" ]] \
  && [[ "${DB_USER}" == "${CANDIDATE_USER}" ]] \
  && [[ "${INT_BE1_BOUND_CANDIDATE_DB:-0}" == "1" ]]; then
  pass "专项脚本绑定 ${CANDIDATE_PORT} 隔离候选及受限数据库账号"
else
  fail "专项脚本未绑定要求的隔离候选"
  exit 1
fi

FORMAL_518_BEFORE="$(project_518_snapshot formal)"
CANDIDATE_518_BEFORE="$(project_518_snapshot candidate)"
FORMAL_PID_BEFORE="$(listener_pid 8080)"
FORMAL_JAR_BEFORE="$(process_jar "${FORMAL_PID_BEFORE}" 2>/dev/null || true)"
FORMAL_SHA_BEFORE="$(shasum -a 256 "${FORMAL_JAR_BEFORE}" | awk '{print $1}')"

if [[ "$(mysql_exec "SELECT CONCAT(version, ':', success) FROM flyway_schema_history WHERE version='49';")" == "49:1" ]] \
  && [[ "$(mysql_exec "SELECT COUNT(1) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('data_storage_reconciliation_executions','data_storage_reconciliation_execution_items');")" == "2" ]] \
  && [[ "$(mysql_exec "SELECT COUNT(1) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='data_storage_reconciliation_batches' AND column_name='row_version';")" == "1" ]]; then
  pass "V49 在候选库校验成功，执行表、快照表和批次版本均存在"
else
  fail "V49 候选库迁移结构不完整"
fi

RUN_ID="$(date +%s)_$$"
EMPTY_DB="delivery_m3y2b_empty_${RUN_ID}"
EMPTY_USER="m3y2be_$$_${RANDOM}"
EMPTY_PASSWORD="$(openssl rand -hex 20)"
EMPTY_DIR="$(mktemp -d "/tmp/m3y2b-empty-${RUN_ID}-XXXX")"
EMPTY_PORT="$(python3 - <<'PY'
import socket
sock = socket.socket()
sock.bind(("127.0.0.1", 0))
print(sock.getsockname()[1])
sock.close()
PY
)"
mysql_root "CREATE DATABASE \`${EMPTY_DB}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${EMPTY_USER}'@'%' IDENTIFIED BY '${EMPTY_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${EMPTY_DB}\`.* TO '${EMPTY_USER}'@'%';" >/dev/null
cat >"${EMPTY_DIR}/application.properties" <<EOF
server.port=${EMPTY_PORT}
spring.datasource.url=jdbc:mysql://127.0.0.1:3306/${EMPTY_DB}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8
spring.datasource.username=${EMPTY_USER}
spring.datasource.password=${EMPTY_PASSWORD}
spring.task.scheduling.enabled=false
spring.main.lazy-initialization=true
delivery.asset.nas-scan-patrol.enabled=false
delivery.notification.data-steward.enabled=false
delivery.storage.minio.enabled=false
delivery.visualization.blender.enabled=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
EOF
chmod 600 "${EMPTY_DIR}/application.properties"
java -Djava.io.tmpdir="${EMPTY_DIR}" -jar "${APP_JAR}" \
  --spring.config.additional-location="file:${EMPTY_DIR}/application.properties" \
  >"${EMPTY_DIR}/candidate.log" 2>&1 &
EMPTY_PID=$!
EMPTY_UP=0
for _ in $(seq 1 120); do
  if curl -fsS --connect-timeout 1 --max-time 2 "http://127.0.0.1:${EMPTY_PORT}/actuator/health" 2>/dev/null | grep -q '"status":"UP"'; then
    EMPTY_UP=1
    break
  fi
  kill -0 "${EMPTY_PID}" >/dev/null 2>&1 || break
  sleep 1
done
if [[ "${EMPTY_UP}" == "1" ]] \
  && [[ "$(mysql_root "SELECT CONCAT(version, ':', success) FROM \`${EMPTY_DB}\`.flyway_schema_history WHERE version='49';")" == "49:1" ]]; then
  pass "临时空库从 V1 到 V49 完整迁移并健康启动"
else
  fail "临时空库迁移失败"
  tail -n 80 "${EMPTY_DIR}/candidate.log" >&2 || true
fi
kill "${EMPTY_PID}" >/dev/null 2>&1 || true
wait "${EMPTY_PID}" >/dev/null 2>&1 || true
EMPTY_PID=""
mysql_root "DROP DATABASE IF EXISTS \`${EMPTY_DB}\`; DROP USER IF EXISTS '${EMPTY_USER}'@'%';" >/dev/null
EMPTY_DB=""

FIXTURE_DIR="$(mktemp -d "/tmp/m3y2b-${RUN_ID}-XXXX")"
mkdir -p "${FIXTURE_DIR}/current/a" "${FIXTURE_DIR}/current/b" "${FIXTURE_DIR}/legacy"
for name in eligible pending unreadable referenced unapproved ambiguous; do
  printf 'M3Y2B-isolated-file' >"${FIXTURE_DIR}/current/a/${name}.pdf"
done
printf 'M3Y2B-isolated-file' >"${FIXTURE_DIR}/current/b/ambiguous.pdf"
FILE_SIZE="$(stat -f '%z' "${FIXTURE_DIR}/current/a/eligible.pdf")"
ADMIN_ID="$(mysql_exec "SELECT id FROM core_users WHERE username='${ADMIN_USER}' AND status='ACTIVE' AND deleted=0 LIMIT 1;")"

mysql_exec "
  INSERT INTO core_projects (
    code, name, industry_type, project_stage, project_manager_name,
    asset_status, asset_source, status, created_by, updated_by
  ) VALUES (
    'M3Y2B_FIXTURE_${RUN_ID}', 'M3Y-2B 隔离软退役夹具', 'BIM', 'SMOKE', 'M3Y-2B',
    'ACTIVE', 'M3Y2B_FIXTURE', 'ACTIVE', ${ADMIN_ID}, ${ADMIN_ID}
  );
  INSERT INTO core_users (username, password_hash, display_name, status, created_by, updated_by)
  VALUES ('m3y2b.project-admin.${RUN_ID}', '{noop}M3Y2B@123', 'M3Y-2B 临时项目管理员', 'ACTIVE', ${ADMIN_ID}, ${ADMIN_ID});
"
FIXTURE_PROJECT_ID="$(mysql_exec "SELECT id FROM core_projects WHERE code='M3Y2B_FIXTURE_${RUN_ID}' LIMIT 1;")"
FIXTURE_USER_ID="$(mysql_exec "SELECT id FROM core_users WHERE username='m3y2b.project-admin.${RUN_ID}' LIMIT 1;")"
mysql_exec "
  INSERT INTO core_user_project_roles (user_id, project_id, role_id, created_by, updated_by)
  SELECT ${ADMIN_ID}, ${FIXTURE_PROJECT_ID}, id, ${ADMIN_ID}, ${ADMIN_ID}
  FROM core_roles WHERE code='PROJECT_ADMIN' AND deleted=0 LIMIT 1;
  INSERT INTO core_user_project_roles (user_id, project_id, role_id, created_by, updated_by)
  SELECT ${FIXTURE_USER_ID}, ${FIXTURE_PROJECT_ID}, id, ${ADMIN_ID}, ${ADMIN_ID}
  FROM core_roles WHERE code='PROJECT_ADMIN' AND deleted=0 LIMIT 1;
"

insert_file() {
  local name="$1"
  local location="$2"
  local state="$3"
  local checksum="$4"
  mysql_exec "
    INSERT INTO data_file_resources (
      project_id, original_name, file_kind, size_bytes, storage_uri, checksum,
      storage_provider, storage_key, logical_path, source_path_digest, source_type,
      source_state, source_missing_count, source_state_updated_at,
      version_no, process_status, review_status, confidence_level, created_by, updated_by
    ) VALUES (
      ${FIXTURE_PROJECT_ID}, '${name}.pdf', 'DOCUMENT', ${FILE_SIZE}, 'nas://${location}', '${checksum}',
      'NAS', '${location}', '${name}.pdf', SHA2('${location}', 256), 'NAS_SCAN',
      '${state}', CASE WHEN '${state}'='SOURCE_ACTIVE' THEN 0 ELSE 3 END, CURRENT_TIMESTAMP,
      'V1', 'PROCESSED', 'APPROVED', 'HIGH', ${ADMIN_ID}, ${ADMIN_ID}
    );
    SELECT LAST_INSERT_ID();
  " | tail -n 1
}

ELIGIBLE_SOURCE_ID="$(insert_file eligible "${FIXTURE_DIR}/legacy/eligible.pdf" SOURCE_MISSING_CONFIRMED checksum-eligible)"
PENDING_SOURCE_ID="$(insert_file pending "${FIXTURE_DIR}/legacy/pending.pdf" SOURCE_MISSING_PENDING checksum-pending)"
UNREADABLE_SOURCE_ID="$(insert_file unreadable "${FIXTURE_DIR}/legacy/unreadable.pdf" SOURCE_UNREADABLE checksum-unreadable)"
AMBIGUOUS_SOURCE_ID="$(insert_file ambiguous "${FIXTURE_DIR}/legacy/ambiguous.pdf" SOURCE_MISSING_CONFIRMED checksum-ambiguous)"
NO_MATCH_SOURCE_ID="$(insert_file no-match "${FIXTURE_DIR}/legacy/no-match.pdf" SOURCE_MISSING_CONFIRMED checksum-no-match)"
REFERENCED_SOURCE_ID="$(insert_file referenced "${FIXTURE_DIR}/legacy/referenced.pdf" SOURCE_MISSING_CONFIRMED checksum-referenced)"
UNAPPROVED_SOURCE_ID="$(insert_file unapproved "${FIXTURE_DIR}/legacy/unapproved.pdf" SOURCE_RELOCATED_CANDIDATE checksum-unapproved)"

ELIGIBLE_CANDIDATE_ID="$(insert_file eligible "${FIXTURE_DIR}/current/a/eligible.pdf" SOURCE_ACTIVE checksum-eligible)"
PENDING_CANDIDATE_ID="$(insert_file pending "${FIXTURE_DIR}/current/a/pending.pdf" SOURCE_ACTIVE checksum-pending)"
UNREADABLE_CANDIDATE_ID="$(insert_file unreadable "${FIXTURE_DIR}/current/a/unreadable.pdf" SOURCE_ACTIVE checksum-unreadable)"
AMBIGUOUS_A_ID="$(insert_file ambiguous "${FIXTURE_DIR}/current/a/ambiguous.pdf" SOURCE_ACTIVE checksum-ambiguous)"
AMBIGUOUS_B_ID="$(insert_file ambiguous "${FIXTURE_DIR}/current/b/ambiguous.pdf" SOURCE_ACTIVE checksum-ambiguous)"
REFERENCED_CANDIDATE_ID="$(insert_file referenced "${FIXTURE_DIR}/current/a/referenced.pdf" SOURCE_ACTIVE checksum-referenced)"
UNAPPROVED_CANDIDATE_ID="$(insert_file unapproved "${FIXTURE_DIR}/current/a/unapproved.pdf" SOURCE_ACTIVE checksum-unapproved)"

mysql_exec "
  INSERT INTO data_file_ownership_assignments (
    project_id, file_id, node_key, node_label, node_path, ownership_type,
    status, confidence, source, reason, created_by, updated_by
  ) VALUES (
    ${FIXTURE_PROJECT_ID}, ${REFERENCED_SOURCE_ID}, 'm3y2b-reference', '隔离引用',
    'fixture/reference', 'PROCESS', 'CONFIRMED', 'HIGH', 'MANUAL',
    'M3Y2B block fixture', ${ADMIN_ID}, ${ADMIN_ID}
  );
  INSERT INTO data_storage_reconciliation_batches (
    project_id, scan_gate_version, scan_completed_at, evidence_hash, status,
    total_count, unique_count, ambiguous_count, no_match_count, blocked_count,
    row_version, created_by, updated_by
  ) VALUES (
    ${FIXTURE_PROJECT_ID}, 'M3Y1_F1', CURRENT_TIMESTAMP, SHA2('M3Y2B_${RUN_ID}', 256), 'DRAFT',
    7, 5, 1, 1, 2, 0, ${ADMIN_ID}, ${ADMIN_ID}
  );
"
FIXTURE_BATCH_ID="$(mysql_exec "SELECT id FROM data_storage_reconciliation_batches WHERE project_id=${FIXTURE_PROJECT_ID} LIMIT 1;")"

insert_item() {
  local source_id="$1"
  local candidate_id="$2"
  local candidate_json="$3"
  local candidate_count="$4"
  local match_status="$5"
  local review_status="$6"
  local block_code="$7"
  local reference_count="$8"
  local source_state="$9"
  local source_name
  source_name="$(mysql_exec "SELECT original_name FROM data_file_resources WHERE id=${source_id};")"
  local source_uuid
  source_uuid="$(mysql_exec "SELECT asset_uuid FROM data_file_resources WHERE id=${source_id};")"
  local candidate_sql="NULL"
  [[ -n "${candidate_id}" ]] && candidate_sql="${candidate_id}"
  local block_sql="NULL"
  [[ -n "${block_code}" ]] && block_sql="'${block_code}'"
  mysql_exec "
    INSERT INTO data_storage_reconciliation_items (
      batch_id, project_id, source_file_id, candidate_file_id,
      candidate_file_ids_json, candidate_count, source_asset_uuid,
      source_file_name, source_size_bytes, source_path_hint, source_path_digest,
      match_status, review_status, block_code,
      ownership_reference_count, delivery_reference_count,
      model_reference_count, active_object_version_count,
      source_state_before, evidence_hash, row_version, created_by, updated_by
    ) VALUES (
      ${FIXTURE_BATCH_ID}, ${FIXTURE_PROJECT_ID}, ${source_id}, ${candidate_sql},
      '${candidate_json}', ${candidate_count}, '${source_uuid}',
      '${source_name}', ${FILE_SIZE}, 'legacy/${source_name}',
      (SELECT source_path_digest FROM data_file_resources WHERE id=${source_id}),
      '${match_status}', '${review_status}', ${block_sql},
      ${reference_count}, 0, 0, 0,
      '${source_state}', SHA2(CONCAT('M3Y2B_ITEM_', ${source_id}), 256),
      0, ${ADMIN_ID}, ${ADMIN_ID}
    );
    SELECT LAST_INSERT_ID();
  " | tail -n 1
}

ELIGIBLE_ITEM_ID="$(insert_item "${ELIGIBLE_SOURCE_ID}" "${ELIGIBLE_CANDIDATE_ID}" "[${ELIGIBLE_CANDIDATE_ID}]" 1 UNIQUE PENDING '' 0 SOURCE_MISSING_CONFIRMED)"
PENDING_ITEM_ID="$(insert_item "${PENDING_SOURCE_ID}" "${PENDING_CANDIDATE_ID}" "[${PENDING_CANDIDATE_ID}]" 1 UNIQUE PENDING '' 0 SOURCE_MISSING_PENDING)"
UNREADABLE_ITEM_ID="$(insert_item "${UNREADABLE_SOURCE_ID}" "${UNREADABLE_CANDIDATE_ID}" "[${UNREADABLE_CANDIDATE_ID}]" 1 UNIQUE BLOCKED SOURCE_UNREADABLE_REQUIRES_RECOVERY 0 SOURCE_UNREADABLE)"
AMBIGUOUS_ITEM_ID="$(insert_item "${AMBIGUOUS_SOURCE_ID}" '' "[${AMBIGUOUS_A_ID},${AMBIGUOUS_B_ID}]" 2 AMBIGUOUS PENDING '' 0 SOURCE_MISSING_CONFIRMED)"
NO_MATCH_ITEM_ID="$(insert_item "${NO_MATCH_SOURCE_ID}" '' '[]' 0 NO_MATCH PENDING '' 0 SOURCE_MISSING_CONFIRMED)"
REFERENCED_ITEM_ID="$(insert_item "${REFERENCED_SOURCE_ID}" "${REFERENCED_CANDIDATE_ID}" "[${REFERENCED_CANDIDATE_ID}]" 1 UNIQUE BLOCKED BLOCKED_BY_REFERENCE 1 SOURCE_MISSING_CONFIRMED)"
UNAPPROVED_ITEM_ID="$(insert_item "${UNAPPROVED_SOURCE_ID}" "${UNAPPROVED_CANDIDATE_ID}" "[${UNAPPROVED_CANDIDATE_ID}]" 1 UNIQUE PENDING '' 0 SOURCE_RELOCATED_CANDIDATE)"

ADMIN_LOGIN="$(login "${ADMIN_USER}" "${ADMIN_PASSWORD}")"
VIEWER_LOGIN="$(login "${VIEWER_USER}" "${VIEWER_PASSWORD}")"
ENGINEER_LOGIN="$(login "${ENGINEER_USER}" "${ENGINEER_PASSWORD}")"
PROJECT_ADMIN_LOGIN="$(login "m3y2b.project-admin.${RUN_ID}" 'M3Y2B@123')"
assert_ok "超级管理员登录" "${ADMIN_LOGIN}"
assert_ok "普通查看者登录" "${VIEWER_LOGIN}"
assert_ok "交付工程师登录" "${ENGINEER_LOGIN}"
assert_ok "隔离项目管理员登录" "${PROJECT_ADMIN_LOGIN}"
ADMIN_TOKEN="$(json_value "${ADMIN_LOGIN}" "data['accessToken']")"
VIEWER_TOKEN="$(json_value "${VIEWER_LOGIN}" "data['accessToken']")"
ENGINEER_TOKEN="$(json_value "${ENGINEER_LOGIN}" "data['accessToken']")"
PROJECT_ADMIN_TOKEN="$(json_value "${PROJECT_ADMIN_LOGIN}" "data['accessToken']")"

assert_role_forbidden() {
  local token="$1"
  local label="$2"
  local request_id
  request_id="$(uuid)"
  local list_response preview_response execute_response rollback_response
  list_response="$(api_get "${token}" "/api/data-steward/storage-reconciliation-executions?batchId=${FIXTURE_BATCH_ID}")"
  preview_response="$(api_post "${token}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/soft-retirement:preview" "{\"itemIds\":[${ELIGIBLE_ITEM_ID}],\"batchVersion\":0,\"requestId\":\"${request_id}\"}")"
  execute_response="$(api_post "${token}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/soft-retirement:execute" "{\"itemIds\":[${ELIGIBLE_ITEM_ID}],\"batchVersion\":0,\"requestId\":\"${request_id}\",\"confirmed\":true}")"
  rollback_response="$(api_post "${token}" "/api/data-steward/storage-reconciliation-executions/999999999:rollback" "{\"executionVersion\":0,\"requestId\":\"$(uuid)\",\"confirmed\":true}")"
  if [[ "$(json_value "${list_response}" "payload.get('code')")" == "STORAGE_RECONCILIATION_FORBIDDEN" ]] \
    && [[ "$(json_value "${preview_response}" "payload.get('code')")" == "STORAGE_RECONCILIATION_FORBIDDEN" ]] \
    && [[ "$(json_value "${execute_response}" "payload.get('code')")" == "STORAGE_RECONCILIATION_FORBIDDEN" ]] \
    && [[ "$(json_value "${rollback_response}" "payload.get('code')")" == "STORAGE_RECONCILIATION_FORBIDDEN" ]]; then
    pass "${label}查询、预览、执行和回滚均被超级管理员门禁拒绝"
  else
    fail "${label}越过了 M3Y-2B 超级管理员门禁"
  fi
}

assert_role_forbidden "${VIEWER_TOKEN}" "普通查看者"
assert_role_forbidden "${ENGINEER_TOKEN}" "交付工程师"
assert_role_forbidden "${PROJECT_ADMIN_TOKEN}" "项目管理员"

EMPTY_SELECTION="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/soft-retirement:preview" "{\"itemIds\":[],\"batchVersion\":0,\"requestId\":\"$(uuid)\"}")"
DUPLICATE_SELECTION="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/soft-retirement:preview" "{\"itemIds\":[${ELIGIBLE_ITEM_ID},${ELIGIBLE_ITEM_ID}],\"batchVersion\":0,\"requestId\":\"$(uuid)\"}")"
ITEMS_101="$(python3 - <<'PY'
import json
print(json.dumps(list(range(1, 102))))
PY
)"
TOO_MANY="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/soft-retirement:preview" "{\"itemIds\":${ITEMS_101},\"batchVersion\":0,\"requestId\":\"$(uuid)\"}")"
INVALID_UUID="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/soft-retirement:preview" "{\"itemIds\":[${ELIGIBLE_ITEM_ID}],\"batchVersion\":0,\"requestId\":\"invalid\"}")"
OLD_VERSION="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/soft-retirement:preview" "{\"itemIds\":[${ELIGIBLE_ITEM_ID}],\"batchVersion\":99,\"requestId\":\"$(uuid)\"}")"
UNCONFIRMED="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/soft-retirement:execute" "{\"itemIds\":[${ELIGIBLE_ITEM_ID}],\"batchVersion\":0,\"requestId\":\"$(uuid)\",\"confirmed\":false}")"
assert_code "空列表被拒绝" "${EMPTY_SELECTION}" STORAGE_RECONCILIATION_SELECTION_INVALID
assert_code "重复治理项 ID 被拒绝" "${DUPLICATE_SELECTION}" STORAGE_RECONCILIATION_SELECTION_DUPLICATED
assert_code "101 条超出硬上限被拒绝" "${TOO_MANY}" STORAGE_RECONCILIATION_SELECTION_TOO_LARGE
assert_code "非法 requestId 被拒绝" "${INVALID_UUID}" STORAGE_RECONCILIATION_REQUEST_ID_INVALID
assert_code "旧 batchVersion 被拒绝" "${OLD_VERSION}" STORAGE_RECONCILIATION_BATCH_VERSION_CONFLICT
assert_code "confirmed=false 被拒绝" "${UNCONFIRMED}" CONFIRMATION_REQUIRED

PENDING_APPROVAL="$(api_put "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/items/${PENDING_ITEM_ID}/review" '{"confirmed":true,"reviewStatus":"APPROVED","rowVersion":0}')"
UNREADABLE_APPROVAL="$(api_put "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/items/${UNREADABLE_ITEM_ID}/review" '{"confirmed":true,"reviewStatus":"APPROVED","rowVersion":0}')"
AMBIGUOUS_APPROVAL="$(api_put "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/items/${AMBIGUOUS_ITEM_ID}/review" '{"confirmed":true,"reviewStatus":"APPROVED","rowVersion":0}')"
assert_code "SOURCE_MISSING_PENDING 不可批准" "${PENDING_APPROVAL}" STORAGE_RECONCILIATION_ITEM_NOT_APPROVABLE
assert_code "SOURCE_UNREADABLE 不可批准" "${UNREADABLE_APPROVAL}" STORAGE_RECONCILIATION_ITEM_NOT_APPROVABLE
assert_code "歧义候选不可批准" "${AMBIGUOUS_APPROVAL}" STORAGE_RECONCILIATION_ITEM_NOT_APPROVABLE

mysql_exec "
  INSERT INTO data_file_ownership_assignments (
    project_id, file_id, node_key, node_label, node_path, ownership_type,
    status, confidence, source, reason, created_by, updated_by
  ) VALUES (
    ${FIXTURE_PROJECT_ID}, ${ELIGIBLE_SOURCE_ID}, 'm3y2b-live-reference', '实时引用',
    'fixture/live-reference', 'PROCESS', 'CONFIRMED', 'HIGH', 'MANUAL',
    'M3Y2B approval live reference guard', ${ADMIN_ID}, ${ADMIN_ID}
  );
"
LIVE_REFERENCE_APPROVAL="$(api_put "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/items/${ELIGIBLE_ITEM_ID}/review" '{"confirmed":true,"reviewStatus":"APPROVED","rowVersion":0}')"
assert_code "草案生成后新增业务引用时不可批准" "${LIVE_REFERENCE_APPROVAL}" STORAGE_RECONCILIATION_ITEM_NOT_APPROVABLE
mysql_exec "DELETE FROM data_file_ownership_assignments WHERE project_id=${FIXTURE_PROJECT_ID} AND file_id=${ELIGIBLE_SOURCE_ID} AND node_key='m3y2b-live-reference';"

APPROVAL="$(api_put "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/items/${ELIGIBLE_ITEM_ID}/review" '{"confirmed":true,"reviewStatus":"APPROVED","rowVersion":0}')"
assert_data "唯一、无引用且已确认缺失的条目可批准" "${APPROVAL}" "data['reviewStatus'] == 'APPROVED' and data['rowVersion'] == 1"
BATCH_RESPONSE="$(api_get "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}")"
BATCH_VERSION="$(json_value "${BATCH_RESPONSE}" "data['batchVersion']")"
assert_data "批准后批次乐观锁版本递增" "${BATCH_RESPONSE}" "data['batchVersion'] == 1"

for item_id in "${PENDING_ITEM_ID}" "${UNREADABLE_ITEM_ID}" "${AMBIGUOUS_ITEM_ID}" "${NO_MATCH_ITEM_ID}" "${REFERENCED_ITEM_ID}" "${UNAPPROVED_ITEM_ID}"; do
  blocked_response="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/soft-retirement:execute" "{\"itemIds\":[${item_id}],\"batchVersion\":${BATCH_VERSION},\"requestId\":\"$(uuid)\",\"confirmed\":true}")"
  assert_code "不合规治理项 ${item_id} 执行被整批拒绝" "${blocked_response}" STORAGE_RECONCILIATION_EXECUTION_STALE
done

FAILED_EXECUTIONS="$(api_get "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-executions?batchId=${FIXTURE_BATCH_ID}")"
assert_data "失败执行原因已进入独立执行台账" "${FAILED_EXECUTIONS}" "sum(1 for item in data if item['status'] == 'FAILED' and item['failureCode']) >= 6"
assert_safe "失败执行台账响应禁出字段扫描" "${FAILED_EXECUTIONS}"

EXECUTION_COUNT_BEFORE_PREVIEW="$(mysql_exec "SELECT COUNT(1) FROM data_storage_reconciliation_executions WHERE project_id=${FIXTURE_PROJECT_ID};")"
REQUEST_ID="$(uuid)"
PREVIEW="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/soft-retirement:preview" "{\"itemIds\":[${ELIGIBLE_ITEM_ID}],\"batchVersion\":${BATCH_VERSION},\"requestId\":\"${REQUEST_ID}\"}")"
assert_data "软退役预览只读且唯一合规条目可执行" "${PREVIEW}" "data['dryRun'] and not data['persisted'] and data['eligibleCount'] == 1 and data['blockedCount'] == 0"
if [[ "$(mysql_exec "SELECT CONCAT(source_state, ':', deleted) FROM data_file_resources WHERE id=${ELIGIBLE_SOURCE_ID};")" == "SOURCE_MISSING_CONFIRMED:0" ]] \
  && [[ "$(mysql_exec "SELECT COUNT(1) FROM data_storage_reconciliation_executions WHERE project_id=${FIXTURE_PROJECT_ID};")" == "${EXECUTION_COUNT_BEFORE_PREVIEW}" ]]; then
  pass "preview 未写业务状态或执行台账"
else
  fail "preview 发生了写入"
fi
assert_safe "预览响应禁出字段扫描" "${PREVIEW}"

printf 'M3Y2B-isolated-file' >"${FIXTURE_DIR}/current/b/eligible.pdf"
DRIFT_CANDIDATE_ID="$(insert_file eligible "${FIXTURE_DIR}/current/b/eligible.pdf" SOURCE_ACTIVE checksum-eligible)"
DRIFT_EXECUTE="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/soft-retirement:execute" "{\"itemIds\":[${ELIGIBLE_ITEM_ID}],\"batchVersion\":${BATCH_VERSION},\"requestId\":\"$(uuid)\",\"confirmed\":true}")"
assert_code "执行前新增第二个可读候选时整批拒绝" "${DRIFT_EXECUTE}" STORAGE_RECONCILIATION_EXECUTION_STALE
mysql_exec "UPDATE data_file_resources SET deleted=1, delete_token=id WHERE id=${DRIFT_CANDIDATE_ID};"
rm -f "${FIXTURE_DIR}/current/b/eligible.pdf"

FILE_LOCATION_BEFORE="$(mysql_exec "SELECT SHA2(GROUP_CONCAT(CONCAT_WS('|', id, storage_uri, storage_key, logical_path) ORDER BY id SEPARATOR '||'), 256) FROM data_file_resources WHERE id IN (${ELIGIBLE_SOURCE_ID},${ELIGIBLE_CANDIDATE_ID});")"
FILE_SYSTEM_BEFORE="$(find "${FIXTURE_DIR}/current" -type f -exec stat -f '%N|%z|%m' {} \; | sort | shasum -a 256 | awk '{print $1}')"
EXECUTE="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/soft-retirement:execute" "{\"itemIds\":[${ELIGIBLE_ITEM_ID}],\"batchVersion\":${BATCH_VERSION},\"requestId\":\"${REQUEST_ID}\",\"confirmed\":true,\"note\":\"人工确认隔离样本\"}")"
assert_data "人工确认后软退役执行成功" "${EXECUTE}" "data['status'] == 'SUCCEEDED' and data['itemCount'] == 1 and data['executionVersion'] == 1 and len(data['items']) == 1"
EXECUTION_ID="$(json_value "${EXECUTE}" "data['executionId']")"
EXECUTION_VERSION="$(json_value "${EXECUTE}" "data['executionVersion']")"
if [[ "$(mysql_exec "SELECT CONCAT(source_state, ':', deleted, ':', delete_token=id) FROM data_file_resources WHERE id=${ELIGIBLE_SOURCE_ID};")" == "SOURCE_RETIRED:1:1" ]] \
  && [[ "$(mysql_exec "SELECT CONCAT(source_state, ':', deleted) FROM data_file_resources WHERE id=${ELIGIBLE_CANDIDATE_ID};")" == "SOURCE_ACTIVE:0" ]] \
  && [[ "$(mysql_exec "SELECT COUNT(1) FROM data_storage_reconciliation_execution_items WHERE execution_id=${EXECUTION_ID} AND status='RETIRED';")" == "1" ]]; then
  pass "执行只软退役旧记录，候选记录不变且恢复快照已持久化"
else
  fail "执行后的旧记录、候选或快照状态异常"
fi
if [[ "$(mysql_exec "SELECT SHA2(GROUP_CONCAT(CONCAT_WS('|', id, storage_uri, storage_key, logical_path) ORDER BY id SEPARATOR '||'), 256) FROM data_file_resources WHERE id IN (${ELIGIBLE_SOURCE_ID},${ELIGIBLE_CANDIDATE_ID});")" == "${FILE_LOCATION_BEFORE}" ]] \
  && [[ "$(find "${FIXTURE_DIR}/current" -type f -exec stat -f '%N|%z|%m' {} \; | sort | shasum -a 256 | awk '{print $1}')" == "${FILE_SYSTEM_BEFORE}" ]]; then
  pass "底层定位字段及隔离 NAS 文件 size/mtime 均未变化"
else
  fail "执行修改了底层定位或隔离 NAS 文件"
fi
assert_safe "执行响应禁出字段扫描" "${EXECUTE}"

EXECUTE_RETRY="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-batches/${FIXTURE_BATCH_ID}/soft-retirement:execute" "{\"itemIds\":[${ELIGIBLE_ITEM_ID}],\"batchVersion\":${BATCH_VERSION},\"requestId\":\"${REQUEST_ID}\",\"confirmed\":true,\"note\":\"人工确认隔离样本\"}")"
assert_data "相同 requestId 执行重试幂等" "${EXECUTE_RETRY}" "data['executionId'] == ${EXECUTION_ID} and data['status'] == 'SUCCEEDED'"
if [[ "$(mysql_exec "SELECT COUNT(1) FROM data_storage_reconciliation_executions WHERE request_id='${REQUEST_ID}';")" == "1" ]]; then
  pass "幂等重试未重复生成执行记录"
else
  fail "幂等重试生成了重复执行记录"
fi

if [[ "$(mysql_exec "SELECT COUNT(1) FROM core_audit_logs WHERE project_id=${FIXTURE_PROJECT_ID} AND action_code='storage.reconciliation.soft-retirement.execute';")" == "1" ]]; then
  pass "软退役执行审计已记录"
else
  fail "软退役执行审计缺失"
fi

VERSION_CONFLICT="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-executions/${EXECUTION_ID}:rollback" "{\"executionVersion\":0,\"requestId\":\"$(uuid)\",\"confirmed\":true}")"
assert_code "旧 executionVersion 回滚被拒绝" "${VERSION_CONFLICT}" STORAGE_RECONCILIATION_EXECUTION_VERSION_CONFLICT

mysql_exec "
  INSERT INTO data_file_ownership_assignments (
    project_id, file_id, node_key, node_label, node_path, ownership_type,
    status, confidence, source, reason, created_by, updated_by
  ) VALUES (
    ${FIXTURE_PROJECT_ID}, ${ELIGIBLE_SOURCE_ID}, 'm3y2b-new-reference', '回滚阻塞引用',
    'fixture/rollback-block', 'PROCESS', 'CONFIRMED', 'HIGH', 'MANUAL',
    'M3Y2B rollback reference guard', ${ADMIN_ID}, ${ADMIN_ID}
  );
"
REFERENCE_CONFLICT="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-executions/${EXECUTION_ID}:rollback" "{\"executionVersion\":${EXECUTION_VERSION},\"requestId\":\"$(uuid)\",\"confirmed\":true}")"
assert_code "新增业务引用时回滚被拒绝" "${REFERENCE_CONFLICT}" STORAGE_RECONCILIATION_ROLLBACK_STALE
mysql_exec "DELETE FROM data_file_ownership_assignments WHERE project_id=${FIXTURE_PROJECT_ID} AND node_key='m3y2b-new-reference';"

ROLLBACK_REQUEST_ID="$(uuid)"
ROLLBACK="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-executions/${EXECUTION_ID}:rollback" "{\"executionVersion\":${EXECUTION_VERSION},\"requestId\":\"${ROLLBACK_REQUEST_ID}\",\"confirmed\":true,\"note\":\"人工回滚隔离样本\"}")"
assert_data "从快照恢复旧台账状态" "${ROLLBACK}" "data['status'] == 'ROLLED_BACK' and data['executionVersion'] == 2 and data['items'][0]['status'] == 'ROLLED_BACK'"
if [[ "$(mysql_exec "SELECT CONCAT(source_state, ':', deleted, ':', delete_token) FROM data_file_resources WHERE id=${ELIGIBLE_SOURCE_ID};")" == "SOURCE_MISSING_CONFIRMED:0:0" ]] \
  && [[ "$(mysql_exec "SELECT review_status FROM data_storage_reconciliation_items WHERE id=${ELIGIBLE_ITEM_ID};")" == "ROLLED_BACK" ]] \
  && [[ "$(mysql_exec "SELECT SHA2(GROUP_CONCAT(CONCAT_WS('|', id, storage_uri, storage_key, logical_path) ORDER BY id SEPARATOR '||'), 256) FROM data_file_resources WHERE id IN (${ELIGIBLE_SOURCE_ID},${ELIGIBLE_CANDIDATE_ID});")" == "${FILE_LOCATION_BEFORE}" ]] \
  && [[ "$(find "${FIXTURE_DIR}/current" -type f -exec stat -f '%N|%z|%m' {} \; | sort | shasum -a 256 | awk '{print $1}')" == "${FILE_SYSTEM_BEFORE}" ]]; then
  pass "回滚恢复旧状态且未修改候选、底层定位或隔离 NAS 文件"
else
  fail "回滚后的恢复状态或文件边界异常"
fi
ROLLBACK_RETRY="$(api_post "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-executions/${EXECUTION_ID}:rollback" "{\"executionVersion\":${EXECUTION_VERSION},\"requestId\":\"${ROLLBACK_REQUEST_ID}\",\"confirmed\":true,\"note\":\"人工回滚隔离样本\"}")"
assert_data "相同 requestId 回滚重试幂等" "${ROLLBACK_RETRY}" "data['executionId'] == ${EXECUTION_ID} and data['status'] == 'ROLLED_BACK'"
assert_safe "回滚响应禁出字段扫描" "${ROLLBACK}"

if [[ "$(mysql_exec "SELECT COUNT(1) FROM core_audit_logs WHERE project_id=${FIXTURE_PROJECT_ID} AND action_code='storage.reconciliation.soft-retirement.rollback';")" == "1" ]]; then
  pass "软退役回滚审计已记录"
else
  fail "软退役回滚审计缺失"
fi

EXECUTION_LIST="$(api_get "${ADMIN_TOKEN}" "/api/data-steward/storage-reconciliation-executions?batchId=${FIXTURE_BATCH_ID}")"
assert_data "执行记录可查询状态、操作者、条目数和失败原因" "${EXECUTION_LIST}" "any(item['executionId'] == ${EXECUTION_ID} and item['executedBy'] and item['itemCount'] == 1 for item in data) and any(item['status'] == 'FAILED' and item['failureReason'] for item in data)"
assert_safe "执行记录响应禁出字段扫描" "${EXECUTION_LIST}"

FORMAL_PID_AFTER="$(listener_pid 8080)"
FORMAL_JAR_AFTER="$(process_jar "${FORMAL_PID_AFTER}" 2>/dev/null || true)"
FORMAL_SHA_AFTER="$(shasum -a 256 "${FORMAL_JAR_AFTER}" | awk '{print $1}')"
if [[ "$(project_518_snapshot formal)" == "${FORMAL_518_BEFORE}" ]] \
  && [[ "$(project_518_snapshot candidate)" == "${CANDIDATE_518_BEFORE}" ]]; then
  pass "真实项目 518 在正式库和候选库的 batch/item/file 关键计数均未变化"
else
  fail "真实项目 518 关键计数发生变化"
fi
if [[ "${FORMAL_PID_AFTER}" == "${FORMAL_PID_BEFORE}" ]] \
  && [[ "${FORMAL_JAR_AFTER}" == "${FORMAL_JAR_BEFORE}" ]] \
  && [[ "${FORMAL_SHA_AFTER}" == "${FORMAL_SHA_BEFORE}" ]]; then
  pass "正式 8080 PID、JAR 与 SHA-256 全程不变"
else
  fail "正式 8080 运行指纹发生变化"
fi

printf '\nM3Y-2B result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
