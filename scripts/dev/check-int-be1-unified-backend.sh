#!/usr/bin/env bash
# INT-BE-1: unified Data Hub + Collaboration backend isolated candidate smoke.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
APP_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
BASE_URL="${BASE_URL:-http://127.0.0.1:${CANDIDATE_PORT}}"
STATE_DIR="${INT_BE1_STATE_DIR:-/tmp/delivery-int-be1-runtime}"
STATE_FILE="${INT_BE1_STATE_FILE:-${STATE_DIR}/state.env}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
DB_ROOT_USER="${DB_ROOT_USER:-root}"
DB_ROOT_PASSWORD="${DB_ROOT_PASSWORD:-root123}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
PROJECT_ID="${PROJECT_ID:-503}"
CROSS_PROJECT_ID="${CROSS_PROJECT_ID:-504}"
REAL_GOVERNANCE_PROJECT_ID="${REAL_GOVERNANCE_PROJECT_ID:-518}"
EXPECTED_BRANCH="${EXPECTED_BRANCH:-main}"
EXPECTED_BASE="${EXPECTED_BASE:-}"
NAS_MINIO_CONFIG="${NAS_MINIO_CONFIG:-/Users/vc/.zhuoyu-delivery/application-nas-minio.properties}"
COLLABORATION_CONFIG="${COLLABORATION_CONFIG:-/Users/vc/.zhuoyu-delivery/collaboration-poc.properties}"
ACTION="${1:-run}"

PASS=0
FAIL=0
RUN_COMPLETE=false
CANDIDATE_SCHEMA=""
CANDIDATE_USER=""
CANDIDATE_PID=""
CANDIDATE_SCREEN=""
GLANDAR_FIXTURE_PID=""
GLANDAR_FIXTURE_SCREEN=""
FORMAL_PID=""
FORMAL_JAR=""
FORMAL_JAR_SHA=""
FORMAL_DB_SNAPSHOT=""
FORMAL_FLYWAY_SUMMARY=""
FORMAL_GOVERNANCE_BATCH_COUNT=""
APP_JAR_SHA=""

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

mysql_server_exec() {
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_ROOT_USER}" -N -B -e "$1"
}

mysql_exec() {
  local database="$1"
  local sql="$2"
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_ROOT_USER}" -N -B "${database}" -e "${sql}"
}

stop_pid() {
  local pid="${1:-}"
  if [[ ! "${pid}" =~ ^[1-9][0-9]*$ ]] || ! kill -0 "${pid}" >/dev/null 2>&1; then
    return 0
  fi
  kill "${pid}" >/dev/null 2>&1 || true
  for _ in {1..40}; do
    kill -0 "${pid}" >/dev/null 2>&1 || return 0
    sleep 0.25
  done
  kill -9 "${pid}" >/dev/null 2>&1 || true
}

listener_pid() {
  local port="$1"
  lsof -nP -tiTCP:"${port}" -sTCP:LISTEN 2>/dev/null | head -n 1 || true
}

process_jar() {
  local pid="$1"
  PID_VALUE="${pid}" python3 - <<'PY'
import os
import shlex
import subprocess

pid = os.environ["PID_VALUE"]
command = subprocess.check_output(["ps", "-p", pid, "-o", "command="], text=True).strip()
parts = shlex.split(command)
try:
    print(parts[parts.index("-jar") + 1])
except (ValueError, IndexError):
    raise SystemExit(1)
PY
}

formal_flyway_summary() {
  mysql_exec "${FORMAL_DB}" "
    SELECT CONCAT(COUNT(1), ':', MAX(CAST(version AS UNSIGNED)), ':',
      SHA2(GROUP_CONCAT(CONCAT_WS('|', installed_rank, version, script, checksum, success)
        ORDER BY installed_rank SEPARATOR '||'), 256))
    FROM flyway_schema_history
    WHERE version IS NOT NULL;
  "
}

formal_business_snapshot() {
  {
    mysql_exec "${FORMAL_DB}" "SELECT CONCAT('core_projects|', COUNT(1)) FROM core_projects;"
    mysql_exec "${FORMAL_DB}" "SELECT CONCAT('core_users|', COUNT(1)) FROM core_users;"
    mysql_exec "${FORMAL_DB}" "SELECT CONCAT('data_file_resources|', COUNT(1)) FROM data_file_resources;"
    # The formal objectification worker may append storage objects while this
    # isolated candidate runs. Its tables are intentionally excluded here;
    # the candidate account is separately proven to have no formal-schema grant.
    mysql_exec "${FORMAL_DB}" "SELECT CONCAT('collab_project_spaces|', COUNT(1)) FROM collab_project_spaces;"
    mysql_exec "${FORMAL_DB}" "SELECT CONCAT('collab_project_members|', COUNT(1)) FROM collab_project_members;"
    mysql_exec "${FORMAL_DB}" "SELECT CONCAT('collab_member_roles|', COUNT(1)) FROM collab_member_roles;"
    mysql_exec "${FORMAL_DB}" "SELECT CONCAT('collab_roles|', COUNT(1)) FROM collab_roles;"
    mysql_exec "${FORMAL_DB}" "SELECT CONCAT('governance_518_active|', COUNT(1)) FROM data_storage_reconciliation_batches WHERE project_id=${REAL_GOVERNANCE_PROJECT_ID} AND status IN ('DRAFT','IN_REVIEW');"
  } | shasum -a 256 | awk '{print $1}'
}

write_state_value() {
  local key="$1"
  local value="$2"
  printf '%s=%q\n' "${key}" "${value}" >>"${STATE_FILE}"
}

load_state() {
  if [[ ! -f "${STATE_FILE}" ]]; then
    return 1
  fi
  # shellcheck disable=SC1090
  source "${STATE_FILE}"
}

cleanup_runtime() {
  local cleanup_failed=0
  if ! load_state; then
    printf 'INT-BE-1: no retained candidate runtime found.\n'
    return 0
  fi

  printf 'INT-BE-1 candidate cleanup\n'
  local current_formal_pid current_formal_jar current_formal_sha current_db_snapshot current_flyway
  current_formal_pid="$(listener_pid 8080)"
  current_formal_jar=""
  current_formal_sha=""
  if [[ -n "${current_formal_pid}" ]]; then
    current_formal_jar="$(process_jar "${current_formal_pid}" 2>/dev/null || true)"
    if [[ -n "${current_formal_jar}" && -f "${current_formal_jar}" ]]; then
      current_formal_sha="$(shasum -a 256 "${current_formal_jar}" | awk '{print $1}')"
    fi
  fi
  current_db_snapshot="$(formal_business_snapshot)"
  current_flyway="$(formal_flyway_summary)"

  if [[ "${current_formal_pid}" == "${FORMAL_PID}" \
    && "${current_formal_jar}" == "${FORMAL_JAR}" \
    && "${current_formal_sha}" == "${FORMAL_JAR_SHA}" ]]; then
    pass "正式 8080 PID、JAR 与 SHA-256 在完整候选验收后未变化"
  else
    fail "正式 8080 运行指纹发生变化"
    cleanup_failed=1
  fi
  if [[ "${current_db_snapshot}" == "${FORMAL_DB_SNAPSHOT}" \
    && "${current_flyway}" == "${FORMAL_FLYWAY_SUMMARY}" ]]; then
    pass "正式数据库 Flyway 与关键业务计数在完整候选验收后未变化"
  else
    fail "正式数据库 Flyway 或关键业务计数发生变化"
    cleanup_failed=1
  fi

  if [[ -n "${CANDIDATE_SCREEN:-}" ]]; then
    screen -S "${CANDIDATE_SCREEN}" -X quit >/dev/null 2>&1 || true
  fi
  if [[ -n "${GLANDAR_FIXTURE_SCREEN:-}" ]]; then
    screen -S "${GLANDAR_FIXTURE_SCREEN}" -X quit >/dev/null 2>&1 || true
  fi
  stop_pid "${CANDIDATE_PID:-}"
  stop_pid "${GLANDAR_FIXTURE_PID:-}"
  mysql_server_exec "DROP DATABASE IF EXISTS \`${CANDIDATE_SCHEMA}\`; DROP USER IF EXISTS '${CANDIDATE_USER}'@'%';" >/dev/null 2>&1 || cleanup_failed=1
  rm -f "${STATE_FILE}"
  rm -rf "${STATE_DIR}"

  if [[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] \
    && [[ "$(mysql_server_exec "SELECT COUNT(1) FROM information_schema.schemata WHERE schema_name='${CANDIDATE_SCHEMA}';")" == "0" ]] \
    && [[ "$(mysql_server_exec "SELECT COUNT(1) FROM mysql.user WHERE user='${CANDIDATE_USER}';")" == "0" ]]; then
    pass "候选 PID、日志、配置、隔离账号和隔离 schema 已清理"
  else
    fail "候选临时资源清理不完整"
    cleanup_failed=1
  fi
  if curl -fsS --connect-timeout 2 --max-time 10 http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"'; then
    pass "正式 8080 清理后仍健康"
  else
    fail "正式 8080 清理后健康检查失败"
    cleanup_failed=1
  fi
  printf '\nINT-BE-1 cleanup result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  return "${cleanup_failed}"
}

if [[ "${ACTION}" == "cleanup" ]]; then
  cleanup_runtime
  exit $?
fi
if [[ "${ACTION}" != "run" ]]; then
  printf 'usage: %s [run|cleanup]\n' "$0" >&2
  exit 2
fi

cleanup_on_failure() {
  if [[ "${RUN_COMPLETE}" != "true" && -f "${STATE_FILE}" ]]; then
    cleanup_runtime >/dev/null 2>&1 || true
  fi
}
trap cleanup_on_failure EXIT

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
  if LABEL="${label}" PAYLOAD="${payload}" python3 - <<'PY'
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

wait_for_health() {
  for _ in {1..180}; do
    if curl -fsS --connect-timeout 1 --max-time 3 "${BASE_URL}/actuator/health" 2>/dev/null | grep -q '"status":"UP"'; then
      return 0
    fi
    if [[ -n "${CANDIDATE_PID}" ]] && ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
      return 1
    fi
    sleep 1
  done
  return 1
}

printf 'INT-BE-1 unified backend isolated candidate smoke\n'
cd "${ROOT_DIR}"

if [[ -f "${STATE_FILE}" ]]; then
  printf '  existing retained candidate detected; cleaning it first\n'
  cleanup_runtime
  PASS=0
  FAIL=0
fi

CURRENT_BRANCH="$(git branch --show-current)"
if [[ "${CURRENT_BRANCH}" == "${EXPECTED_BRANCH}" ]] \
  && { [[ -z "${EXPECTED_BASE}" ]] || git merge-base --is-ancestor "${EXPECTED_BASE}" HEAD; }; then
  pass "当前分支与 INT-BE-1 基线正确"
else
  fail "当前分支或 INT-BE-1 基线不正确"
  exit 1
fi

if [[ ! -f "${APP_JAR}" ]]; then
  fail "统一后端 JAR 不存在，请先 clean package"
  exit 1
fi
APP_JAR_SHA="$(shasum -a 256 "${APP_JAR}" | awk '{print $1}')"
JAR_ENTRIES="$(unzip -Z1 "${APP_JAR}")"
if grep -Eq '^BOOT-INF/lib/delivery-collaboration-[^/]+\.jar$' <<<"${JAR_ENTRIES}" \
  && grep -Fxq 'BOOT-INF/classes/db/migration/V34__m3xq_objectification_background_queue.sql' <<<"${JAR_ENTRIES}" \
  && grep -Fxq 'BOOT-INF/classes/db/migration/V36__m3xq_objectification_background_queue.sql' <<<"${JAR_ENTRIES}" \
  && grep -Fxq 'BOOT-INF/classes/db/migration/V45__m3y1_nas_source_state.sql' <<<"${JAR_ENTRIES}" \
  && grep -Fxq 'BOOT-INF/classes/db/migration/V46__collaboration_identity.sql' <<<"${JAR_ENTRIES}" \
  && grep -Fxq 'BOOT-INF/classes/db/migration/V47__m3y2_reconciliation_governance_drafts.sql' <<<"${JAR_ENTRIES}" \
  && grep -Fxq 'BOOT-INF/classes/db/migration/V48__collaboration_web_foundation.sql' <<<"${JAR_ENTRIES}" \
  && grep -Fxq 'BOOT-INF/classes/db/migration/V49__m3y2b_reconciliation_soft_retirement.sql' <<<"${JAR_ENTRIES}" \
  && grep -Fxq 'BOOT-INF/classes/db/migration/V50__m3y3_queue_continuation_failure_pool.sql' <<<"${JAR_ENTRIES}"; then
  pass "统一 JAR 包含 collaboration 模块与 V34/V36/V45-V50"
else
  fail "统一 JAR 模块或迁移档案不完整"
  exit 1
fi

FORMAL_PID="$(listener_pid 8080)"
FORMAL_JAR="$(process_jar "${FORMAL_PID}" 2>/dev/null || true)"
if [[ -z "${FORMAL_PID}" || -z "${FORMAL_JAR}" || ! -f "${FORMAL_JAR}" ]]; then
  fail "无法取得正式 8080 运行指纹"
  exit 1
fi
FORMAL_JAR_SHA="$(shasum -a 256 "${FORMAL_JAR}" | awk '{print $1}')"
FORMAL_DB_SNAPSHOT="$(formal_business_snapshot)"
FORMAL_FLYWAY_SUMMARY="$(formal_flyway_summary)"
FORMAL_GOVERNANCE_BATCH_COUNT="$(mysql_exec "${FORMAL_DB}" \
  "SELECT COUNT(1) FROM data_storage_reconciliation_batches WHERE project_id=${REAL_GOVERNANCE_PROJECT_ID};")"
FORMAL_MIGRATION_COUNT="${FORMAL_FLYWAY_SUMMARY%%:*}"
FORMAL_MIGRATION_REMAINDER="${FORMAL_FLYWAY_SUMMARY#*:}"
FORMAL_MIGRATION_MAX="${FORMAL_MIGRATION_REMAINDER%%:*}"
if curl -fsS --connect-timeout 2 --max-time 10 http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"'; then
  pass "正式 8080 候选启动前健康且运行指纹已记录"
else
  fail "正式 8080 候选启动前不健康"
  exit 1
fi

if [[ -n "$(listener_pid "${CANDIDATE_PORT}")" ]]; then
  fail "候选端口 ${CANDIDATE_PORT} 已被占用"
  exit 1
fi

RUN_ID="$(date +%Y%m%d%H%M%S)_$$"
CANDIDATE_SCHEMA="delivery_int_be1_${RUN_ID}"
CANDIDATE_USER="intbe1_$(date +%H%M%S)_$$"
CANDIDATE_PASSWORD="$(openssl rand -hex 24)"
CANDIDATE_SCREEN="delivery-int-be1-${RUN_ID}"
GLANDAR_FIXTURE_SCREEN="delivery-int-be1-glandar-${RUN_ID}"
mkdir -p "${STATE_DIR}/tmp" "$(dirname "${STATE_FILE}")"
chmod 700 "${STATE_DIR}"
: >"${STATE_FILE}"
chmod 600 "${STATE_FILE}"
write_state_value CANDIDATE_PORT "${CANDIDATE_PORT}"
write_state_value CANDIDATE_SCHEMA "${CANDIDATE_SCHEMA}"
write_state_value CANDIDATE_USER "${CANDIDATE_USER}"
write_state_value CANDIDATE_PASSWORD "${CANDIDATE_PASSWORD}"
write_state_value CANDIDATE_DB_CONTAINER "${DB_CONTAINER}"
write_state_value CANDIDATE_FORMAL_SCHEMA "${FORMAL_DB}"
write_state_value CANDIDATE_SCREEN "${CANDIDATE_SCREEN}"
write_state_value GLANDAR_FIXTURE_SCREEN "${GLANDAR_FIXTURE_SCREEN}"
write_state_value FORMAL_PID "${FORMAL_PID}"
write_state_value FORMAL_JAR "${FORMAL_JAR}"
write_state_value FORMAL_JAR_SHA "${FORMAL_JAR_SHA}"
write_state_value FORMAL_DB_SNAPSHOT "${FORMAL_DB_SNAPSHOT}"
write_state_value FORMAL_FLYWAY_SUMMARY "${FORMAL_FLYWAY_SUMMARY}"
write_state_value APP_JAR "${APP_JAR}"
write_state_value APP_JAR_SHA "${APP_JAR_SHA}"

mysql_server_exec "CREATE DATABASE \`${CANDIDATE_SCHEMA}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;" >/dev/null
printf '  cloning schema and bounded business snapshot (large event/audit/scan rows excluded) ...\n'
docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
  mysqldump -u"${DB_ROOT_USER}" --single-transaction --quick --no-tablespaces --set-gtid-purged=OFF \
  --routines=false --events=false --triggers --no-data "${FORMAL_DB}" \
  | docker exec -i -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
      mysql -u"${DB_ROOT_USER}" "${CANDIDATE_SCHEMA}"
docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
  mysqldump -u"${DB_ROOT_USER}" --single-transaction --quick --no-tablespaces --set-gtid-purged=OFF \
  --skip-triggers --no-create-info --hex-blob \
  --ignore-table="${FORMAL_DB}.data_asset_scan_candidates" \
  --ignore-table="${FORMAL_DB}.core_audit_logs" \
  --ignore-table="${FORMAL_DB}.data_asset_events" \
  "${FORMAL_DB}" \
  | docker exec -i -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
      mysql -u"${DB_ROOT_USER}" "${CANDIDATE_SCHEMA}"

if [[ "$(mysql_exec "${CANDIDATE_SCHEMA}" "SELECT CONCAT(COUNT(1), ':', MAX(CAST(version AS UNSIGNED))) FROM flyway_schema_history WHERE version IS NOT NULL AND success=1;")" == "${FORMAL_MIGRATION_COUNT}:${FORMAL_MIGRATION_MAX}" ]] \
  && [[ "$(mysql_exec "${CANDIDATE_SCHEMA}" "SELECT COUNT(1) FROM data_asset_scan_candidates;")" == "0" ]] \
  && [[ "$(mysql_exec "${CANDIDATE_SCHEMA}" "SELECT COUNT(1) FROM core_audit_logs;")" == "0" ]] \
  && [[ "$(mysql_exec "${CANDIDATE_SCHEMA}" "SELECT COUNT(1) FROM data_asset_events;")" == "0" ]]; then
  pass "隔离 schema 保留正式库迁移基线和完整结构，大体量流水表为空"
else
  fail "隔离 schema 克隆结果不符合边界"
  exit 1
fi

mysql_exec "${CANDIDATE_SCHEMA}" "
  UPDATE data_objectification_jobs SET job_status='PAUSED', worker_lease_until=NULL
  WHERE job_status IN ('QUEUED','RUNNING');
  UPDATE data_asset_jobs SET status='CANCELED', completed_at=COALESCE(completed_at, CURRENT_TIMESTAMP)
  WHERE status='PENDING';
  UPDATE visualization_conversion_jobs
  SET status='FAILED', lease_owner=NULL, lease_until=NULL, last_error_code='INT_BE1_ISOLATED_CANDIDATE'
  WHERE selected_provider='BLENDER' AND status IN ('QUEUED','RUNNING');
" >/dev/null

mysql_server_exec "CREATE USER '${CANDIDATE_USER}'@'%' IDENTIFIED BY '${CANDIDATE_PASSWORD}'; GRANT ALL PRIVILEGES ON \`${CANDIDATE_SCHEMA}\`.* TO '${CANDIDATE_USER}'@'%';" >/dev/null
GRANTS="$(mysql_server_exec "SHOW GRANTS FOR '${CANDIDATE_USER}'@'%';")"
if [[ "${GRANTS}" == *"\`${CANDIDATE_SCHEMA}\`.*"* ]] && [[ "${GRANTS}" != *"\`${FORMAL_DB}\`.*"* ]]; then
  pass "候选数据库账号只获隔离 schema 权限"
else
  fail "候选数据库账号权限边界异常"
  exit 1
fi

GLANDAR_FIXTURE_SCRIPT="${STATE_DIR}/glandar_fixture.py"
GLANDAR_FIXTURE_PORT_FILE="${STATE_DIR}/glandar_fixture.port"
cat >"${GLANDAR_FIXTURE_SCRIPT}" <<'PY'
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import pathlib
import struct
import sys

PORT_FILE = pathlib.Path(sys.argv[1])
GLB = b"glTF" + struct.pack("<II", 2, 12)


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.startswith("/Tools/output/model/") and self.path.endswith("/root.glt"):
            self.send_response(200)
            self.send_header("Content-Type", "model/gltf-binary")
            self.send_header("Content-Length", str(len(GLB)))
            self.end_headers()
            self.wfile.write(GLB)
            return
        self.send_response(404)
        self.end_headers()

    def log_message(self, _format, *_args):
        return


server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
PORT_FILE.write_text(str(server.server_port), encoding="utf-8")
server.serve_forever()
PY
GLANDAR_FIXTURE_LAUNCHER="${STATE_DIR}/start-glandar-fixture.sh"
cat >"${GLANDAR_FIXTURE_LAUNCHER}" <<EOF
#!/bin/zsh
exec python3 "${GLANDAR_FIXTURE_SCRIPT}" "${GLANDAR_FIXTURE_PORT_FILE}" \\
  >"${STATE_DIR}/glandar_fixture.log" 2>&1
EOF
chmod 700 "${GLANDAR_FIXTURE_LAUNCHER}"
screen -dmS "${GLANDAR_FIXTURE_SCREEN}" "${GLANDAR_FIXTURE_LAUNCHER}"
for _ in {1..50}; do
  [[ -s "${GLANDAR_FIXTURE_PORT_FILE}" ]] && break
  sleep 0.1
done
if [[ ! -s "${GLANDAR_FIXTURE_PORT_FILE}" ]]; then
  fail "隔离葛兰岱尔模型输出夹具启动失败"
  exit 1
fi
GLANDAR_FIXTURE_PORT="$(<"${GLANDAR_FIXTURE_PORT_FILE}")"
GLANDAR_FIXTURE_PID="$(pgrep -f "${GLANDAR_FIXTURE_SCRIPT} ${GLANDAR_FIXTURE_PORT_FILE}" | head -n 1 || true)"
write_state_value GLANDAR_FIXTURE_PID "${GLANDAR_FIXTURE_PID}"

CONFIG_FILE="${STATE_DIR}/candidate.properties"
LOG_FILE="${STATE_DIR}/candidate.log"
cat >"${CONFIG_FILE}" <<EOF
server.port=${CANDIDATE_PORT}
spring.datasource.url=jdbc:mysql://127.0.0.1:3306/${CANDIDATE_SCHEMA}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8
spring.datasource.username=${CANDIDATE_USER}
spring.datasource.password=${CANDIDATE_PASSWORD}
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.main.lazy-initialization=true
spring.task.scheduling.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.notification.data-steward.enabled=false
delivery.visualization.blender.enabled=false
bim.blender.enabled=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
delivery.collaboration.public-base-url=http://127.0.0.1:${CANDIDATE_PORT}
delivery.collaboration.viewer-cookie-secure=false
delivery.bim.engine.glandar.station-api-base=http://127.0.0.1:${GLANDAR_FIXTURE_PORT}
EOF
chmod 600 "${CONFIG_FILE}"

ADDITIONAL_CONFIG="file:${CONFIG_FILE}"
if [[ -f "${NAS_MINIO_CONFIG}" ]]; then
  ADDITIONAL_CONFIG="optional:file:${NAS_MINIO_CONFIG},${ADDITIONAL_CONFIG}"
fi
if [[ -f "${COLLABORATION_CONFIG}" ]]; then
  ADDITIONAL_CONFIG="optional:file:${NAS_MINIO_CONFIG},optional:file:${COLLABORATION_CONFIG},file:${CONFIG_FILE}"
fi
CANDIDATE_LAUNCHER="${STATE_DIR}/start-candidate.sh"
cat >"${CANDIDATE_LAUNCHER}" <<EOF
#!/bin/zsh
exec java -Djava.io.tmpdir="${STATE_DIR}/tmp" -jar "${APP_JAR}" \\
  --spring.config.additional-location="${ADDITIONAL_CONFIG}" \\
  >"${LOG_FILE}" 2>&1
EOF
chmod 700 "${CANDIDATE_LAUNCHER}"
screen -dmS "${CANDIDATE_SCREEN}" "${CANDIDATE_LAUNCHER}"

if wait_for_health; then
  CANDIDATE_PID="$(listener_pid "${CANDIDATE_PORT}")"
  write_state_value CANDIDATE_PID "${CANDIDATE_PID}"
fi
if [[ -n "${CANDIDATE_PID}" ]] && kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
  pass "${CANDIDATE_PORT} 隔离候选健康，PID 与监听进程一致"
else
  fail "18184 隔离候选启动失败"
  exit 1
fi

OPENAPI="$(curl -fsS --connect-timeout 3 --max-time 30 "${BASE_URL}/v3/api-docs")"
if OPENAPI="${OPENAPI}" python3 - <<'PY'
import json
import os
paths = json.loads(os.environ["OPENAPI"]).get("paths", {})
required = [
    "/api/data-steward/projects/{projectId}/storage-reconciliation-batches:preview",
    "/api/data-steward/storage-reconciliation-batches/{batchId}/soft-retirement:preview",
    "/api/data-steward/storage-reconciliation-batches/{batchId}/soft-retirement:execute",
    "/api/data-steward/storage-reconciliation-executions/{executionId}:rollback",
    "/api/data-steward/storage-objectification-queue/failures",
    "/api/data-steward/storage-objectification-queue/failures:retry",
    "/api/data-steward/storage-objectification-queue/jobs/{jobId}:reset-circuit",
    "/api/collaboration/me/projects",
    "/api/collaboration/projects/{projectId}/viewer-sessions",
]
assert all(path in paths for path in required), [path for path in required if path not in paths]
PY
then
  pass "OpenAPI 同时包含 M3Y-2A 与 collaboration 路径"
else
  fail "OpenAPI 统一路径不完整"
fi

LOGIN_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -X POST "${BASE_URL}/api/core/auth/login" \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"${ADMIN_USER}\",\"password\":\"${ADMIN_PASSWORD}\"}")"
assert_ok "数据中台管理员登录" "${LOGIN_RESPONSE}"
ACCESS_TOKEN="$(json_value "${LOGIN_RESPONSE}" "data['accessToken']")"
SWITCH_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -X POST "${BASE_URL}/api/core/projects/${PROJECT_ID}:switch" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}")"
assert_ok "数据中台切换真实项目 ${PROJECT_ID}" "${SWITCH_RESPONSE}"
ACCESS_TOKEN="$(json_value "${SWITCH_RESPONSE}" "data['accessToken']")"
ME_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 "${BASE_URL}/api/core/users/me" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}")"
assert_ok "数据中台当前用户与项目权限可读" "${ME_RESPONSE}"
assert_safe_payload "数据中台当前用户响应禁出字段扫描" "${ME_RESPONSE}"

CANDIDATE_GOVERNANCE_BATCH_BEFORE="$(mysql_exec "${CANDIDATE_SCHEMA}" \
  "SELECT COUNT(1) FROM data_storage_reconciliation_batches WHERE project_id=${REAL_GOVERNANCE_PROJECT_ID};")"
PREVIEW_RESPONSE="$(curl -sS --connect-timeout 3 --max-time 300 -X POST \
  "${BASE_URL}/api/data-steward/projects/${REAL_GOVERNANCE_PROJECT_ID}/storage-reconciliation-batches:preview" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" -H 'Content-Type: application/json' -d '{}')"
PREVIEW_CODE="$(json_value "${PREVIEW_RESPONSE}" "payload['code']")"
if [[ "${PREVIEW_CODE}" == "OK" || "${PREVIEW_CODE}" == "STORAGE_RECONCILIATION_GATE_NOT_READY" ]]; then
  pass "M3Y-2A 项目 518 治理预览可用或按扫描门禁受控阻塞"
else
  fail "M3Y-2A 项目 518 治理预览返回非预期错误码"
fi
assert_safe_payload "M3Y-2A 预览响应禁出字段扫描" "${PREVIEW_RESPONSE}"
CANDIDATE_GOVERNANCE_BATCH_AFTER="$(mysql_exec "${CANDIDATE_SCHEMA}" \
  "SELECT COUNT(1) FROM data_storage_reconciliation_batches WHERE project_id=${REAL_GOVERNANCE_PROJECT_ID};")"
if [[ "${PREVIEW_CODE}" == "OK" \
  && "${CANDIDATE_GOVERNANCE_BATCH_AFTER}" -ge "${CANDIDATE_GOVERNANCE_BATCH_BEFORE}" \
  && "${CANDIDATE_GOVERNANCE_BATCH_AFTER}" -le "$((CANDIDATE_GOVERNANCE_BATCH_BEFORE + 1))" ]]; then
  pass "项目 518 治理 preview 仅在隔离库复用或创建一个草案"
elif [[ "${PREVIEW_CODE}" == "STORAGE_RECONCILIATION_GATE_NOT_READY" \
  && "${CANDIDATE_GOVERNANCE_BATCH_AFTER}" == "${CANDIDATE_GOVERNANCE_BATCH_BEFORE}" ]]; then
  pass "项目 518 扫描门禁未就绪时未创建治理草案"
else
  fail "项目 518 治理 preview 的隔离库 batch 变化不符合契约"
fi

OBJECT_FILE_ID="$(mysql_exec "${CANDIDATE_SCHEMA}" "
  SELECT f.id
  FROM data_file_resources f
  JOIN data_file_object_versions v ON v.file_id=f.id AND v.active=1 AND v.deleted=0 AND v.storage_state='OBJECT_STORED'
  JOIN data_storage_objects o ON o.id=v.storage_object_id AND o.deleted=0
  WHERE f.project_id=${PROJECT_ID} AND f.deleted=0 AND COALESCE(v.size_bytes,o.size_bytes,f.size_bytes,0) BETWEEN 1 AND 2097152
  ORDER BY f.id LIMIT 1;
")"
if [[ -n "${OBJECT_FILE_ID}" ]]; then
  TICKET_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -X POST \
    "${BASE_URL}/api/data-steward/assets/files/${OBJECT_FILE_ID}/access-tickets" \
    -H "Authorization: Bearer ${ACCESS_TOKEN}" -H 'Content-Type: application/json' -d '{"action":"DOWNLOAD"}')"
  assert_ok "对象化文件短时访问票据可签发" "${TICKET_RESPONSE}"
  ACCESS_URL="$(json_value "${TICKET_RESPONSE}" "data['accessUrl']")"
  OBJECT_HTTP="$(curl -sS --connect-timeout 3 --max-time 60 -H 'Range: bytes=0-15' -o "${STATE_DIR}/object-range.bin" -w '%{http_code}' "${BASE_URL}${ACCESS_URL}")"
  if [[ "${OBJECT_HTTP}" == "206" && -s "${STATE_DIR}/object-range.bin" ]]; then
    pass "M3G-8 对象优先受控 Range 读取可用"
  else
    fail "对象优先受控读取失败"
  fi
else
  fail "项目 ${PROJECT_ID} 未找到可用于对象读取的样本"
fi

UNAUTH_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o "${STATE_DIR}/unauth.json" -w '%{http_code}' "${BASE_URL}/api/collaboration/me/projects")"
if [[ "${UNAUTH_CODE}" == "401" ]]; then
  pass "协同项目大厅未登录 fail-closed 为 401"
else
  fail "协同项目大厅未登录状态异常：${UNAUTH_CODE}"
fi

COOKIE_JAR="${STATE_DIR}/collaboration.cookies"
SESSION_BASE_LOBBY="$(mysql_exec "${CANDIDATE_SCHEMA}" "SELECT COALESCE(MAX(id),0) FROM collab_lobby_sessions;")"
SESSION_BASE_WORKSPACE="$(mysql_exec "${CANDIDATE_SCHEMA}" "SELECT COALESCE(MAX(id),0) FROM collab_workspace_sessions;")"
SESSION_BASE_VIEWER="$(mysql_exec "${CANDIDATE_SCHEMA}" "SELECT COALESCE(MAX(id),0) FROM collab_viewer_sessions;")"
COLLAB_LOGIN="$(curl -fsS --connect-timeout 3 --max-time 30 -c "${COOKIE_JAR}" -X POST \
  "${BASE_URL}/api/collaboration/auth/password-login" -H 'Content-Type: application/json' \
  -d "{\"loginName\":\"${ADMIN_USER}\",\"password\":\"${ADMIN_PASSWORD}\"}")"
assert_ok "协同 COMPANY 账号密码登录" "${COLLAB_LOGIN}"

PROJECTS_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" \
  "${BASE_URL}/api/collaboration/me/projects")"
assert_ok "协同项目大厅只读查询" "${PROJECTS_RESPONSE}"
if [[ "$(json_value "${PROJECTS_RESPONSE}" "any(item.get('projectId') == ${PROJECT_ID} for item in data)")" == "true" ]]; then
  pass "协同项目大厅包含已授权项目 ${PROJECT_ID}"
else
  fail "协同项目大厅缺少已授权项目 ${PROJECT_ID}"
fi
assert_safe_payload "协同项目大厅响应禁出字段扫描" "${PROJECTS_RESPONSE}"

ENTER_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" -X POST \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}:enter")"
assert_ok "协同进入项目并签发 workspace session" "${ENTER_RESPONSE}"
WORKSPACE_TOKEN="$(json_value "${ENTER_RESPONSE}" "data['sessionToken']")"
CONTEXT_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/context" \
  -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}")"
assert_ok "协同项目 context 可读" "${CONTEXT_RESPONSE}"
assert_safe_payload "协同项目 context 响应禁出字段扫描" "${CONTEXT_RESPONSE}"

CROSS_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o "${STATE_DIR}/cross.json" -w '%{http_code}' \
  "${BASE_URL}/api/collaboration/projects/${CROSS_PROJECT_ID}/context" \
  -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}")"
REUSE_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o "${STATE_DIR}/reuse.json" -w '%{http_code}' \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/context" \
  -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}")"
if [[ "${CROSS_CODE}" == "401" && "${REUSE_CODE}" == "401" ]]; then
  pass "URL 跨项目请求被拒绝并撤销违规 workspace session"
else
  fail "跨项目隔离或违规会话撤销失败"
fi

ENTER_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" -X POST \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}:enter")"
WORKSPACE_TOKEN="$(json_value "${ENTER_RESPONSE}" "data['sessionToken']")"
CONTEXT_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 \
  "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/context" \
  -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}")"
VIEWER_JOB_ID="$(json_value "${CONTEXT_RESPONSE}" "data['defaultViewerJobId']")"
if [[ -n "${VIEWER_JOB_ID}" ]]; then
  VIEWER_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" -c "${COOKIE_JAR}" -X POST \
    "${BASE_URL}/api/collaboration/projects/${PROJECT_ID}/viewer-sessions" \
    -H "X-Collaboration-Session: ${WORKSPACE_TOKEN}" -H 'Content-Type: application/json' \
    -d "{\"jobId\":${VIEWER_JOB_ID}}")"
  assert_ok "协同 Viewer 短期会话签发" "${VIEWER_RESPONSE}"
  VIEWER_HANDLE="$(json_value "${VIEWER_RESPONSE}" "data['handle']")"
  VIEWER_RANGE_CODE="$(curl -sS --connect-timeout 3 --max-time 60 -b "${COOKIE_JAR}" \
    -H 'Range: bytes=0-31' -o "${STATE_DIR}/viewer-range.bin" -w '%{http_code}' \
    "${BASE_URL}/api/collaboration/viewer-assets/${VIEWER_HANDLE}/model/root.glt")"
  if [[ "${VIEWER_RANGE_CODE}" == "206" && -s "${STATE_DIR}/viewer-range.bin" ]]; then
    pass "协同 Viewer 受控模型 Range 读取返回 206"
  else
    VIEWER_ERROR_CODE="$(python3 - "${STATE_DIR}/viewer-range.bin" <<'PY'
import json
import sys
try:
    with open(sys.argv[1], "r", encoding="utf-8") as handle:
        print(json.load(handle).get("code", "UNKNOWN"))
except Exception:
    print("NON_JSON")
PY
)"
    fail "协同 Viewer Range 读取失败：HTTP ${VIEWER_RANGE_CODE} / ${VIEWER_ERROR_CODE}"
  fi
else
  fail "协同项目没有 READY Viewer 模型"
  VIEWER_HANDLE="not-issued"
fi

LEGACY_TOOLS_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o "${STATE_DIR}/legacy-tools.json" -w '%{http_code}' \
  "${BASE_URL}/Tools/output/model/int-be1-unauthorized/root.glt")"
LEGACY_ADAPTER_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o "${STATE_DIR}/legacy-adapter.json" -w '%{http_code}' \
  "${BASE_URL}/api/visualization-adapter/glandar/model-output/int-be1-unauthorized/root.glt")"
FAKE_TICKET_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -o "${STATE_DIR}/fake-ticket.json" -w '%{http_code}' \
  "${BASE_URL}/api/visualization-adapter/viewer-assets/not-a-real-ticket/root.glt")"
if [[ "${LEGACY_TOOLS_CODE}" == "401" && "${LEGACY_ADAPTER_CODE}" == "401" && "${FAKE_TICKET_CODE}" == "404" ]]; then
  pass "旧匿名模型路径为 401，伪造 Viewer ticket 受控为 404"
else
  fail "旧模型输出或伪造 ticket 安全边界异常"
fi

LOGOUT_RESPONSE="$(curl -fsS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" -c "${COOKIE_JAR}" -X POST \
  "${BASE_URL}/api/collaboration/auth/logout")"
assert_ok "协同退出登录" "${LOGOUT_RESPONSE}"
AFTER_LOGOUT_CODE="$(curl -sS --connect-timeout 3 --max-time 30 -b "${COOKIE_JAR}" \
  -H 'Range: bytes=0-31' -o "${STATE_DIR}/after-logout.json" -w '%{http_code}' \
  "${BASE_URL}/api/collaboration/viewer-assets/${VIEWER_HANDLE}/model/root.glt")"
if [[ "${AFTER_LOGOUT_CODE}" == "401" ]]; then
  pass "协同 logout 后原 Viewer 会话立即失效"
else
  fail "协同 logout 后 Viewer 会话仍可用"
fi

if [[ "$(mysql_exec "${CANDIDATE_SCHEMA}" "SELECT COUNT(1) FROM collab_lobby_sessions WHERE id>${SESSION_BASE_LOBBY};")" -gt 0 ]] \
  && [[ "$(mysql_exec "${FORMAL_DB}" "SELECT COUNT(1) FROM data_storage_reconciliation_batches WHERE project_id=${REAL_GOVERNANCE_PROJECT_ID};")" == "${FORMAL_GOVERNANCE_BATCH_COUNT}" ]]; then
  pass "验收写入只落隔离 schema，正式 518 batch 基线未变"
else
  fail "候选写入隔离或正式 518 batch 边界异常"
fi

mysql_exec "${CANDIDATE_SCHEMA}" "
  DELETE FROM collab_viewer_sessions WHERE id>${SESSION_BASE_VIEWER};
  DELETE FROM collab_workspace_sessions WHERE id>${SESSION_BASE_WORKSPACE};
  DELETE FROM collab_lobby_sessions WHERE id>${SESSION_BASE_LOBBY};
" >/dev/null
if [[ "$(mysql_exec "${CANDIDATE_SCHEMA}" "SELECT (SELECT COUNT(1) FROM collab_lobby_sessions WHERE id>${SESSION_BASE_LOBBY}) + (SELECT COUNT(1) FROM collab_workspace_sessions WHERE id>${SESSION_BASE_WORKSPACE}) + (SELECT COUNT(1) FROM collab_viewer_sessions WHERE id>${SESSION_BASE_VIEWER});")" == "0" ]]; then
  pass "协同临时 session 夹具已清理"
else
  fail "协同临时 session 夹具清理失败"
fi

FORMAL_PID_AFTER="$(listener_pid 8080)"
FORMAL_JAR_AFTER="$(process_jar "${FORMAL_PID_AFTER}" 2>/dev/null || true)"
FORMAL_SHA_AFTER=""
if [[ -n "${FORMAL_JAR_AFTER}" && -f "${FORMAL_JAR_AFTER}" ]]; then
  FORMAL_SHA_AFTER="$(shasum -a 256 "${FORMAL_JAR_AFTER}" | awk '{print $1}')"
fi
if [[ "${FORMAL_PID_AFTER}" == "${FORMAL_PID}" \
  && "${FORMAL_JAR_AFTER}" == "${FORMAL_JAR}" \
  && "${FORMAL_SHA_AFTER}" == "${FORMAL_JAR_SHA}" ]]; then
  pass "正式 8080 PID、JAR 与 SHA-256 在专项 smoke 前后未变化"
else
  fail "正式 8080 运行指纹在专项 smoke 中发生变化"
fi
if [[ "$(formal_business_snapshot)" == "${FORMAL_DB_SNAPSHOT}" \
  && "$(formal_flyway_summary)" == "${FORMAL_FLYWAY_SUMMARY}" ]]; then
  pass "正式数据库 Flyway 与关键业务计数在专项 smoke 前后未变化"
else
  fail "正式数据库在专项 smoke 中发生变化"
fi

printf '\nINT-BE-1 candidate result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
printf '  candidate_port=%s\n' "${CANDIDATE_PORT}"
printf '  candidate_pid=%s\n' "${CANDIDATE_PID}"
printf '  candidate_schema=%s\n' "${CANDIDATE_SCHEMA}"
printf '  unified_jar_sha256=%s\n' "${APP_JAR_SHA}"
printf '  cleanup: bash scripts/dev/check-int-be1-unified-backend.sh cleanup\n'

if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
RUN_COMPLETE=true
