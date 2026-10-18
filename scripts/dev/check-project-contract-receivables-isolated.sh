#!/usr/bin/env bash
set -euo pipefail

umask 077

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
FRONTEND_DIR="${ROOT_DIR}/frontend"
APP_JAR="${APP_JAR:-${BACKEND_DIR}/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
FRONTEND_PORT="${FRONTEND_PORT:-5174}"
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
FRONTEND_URL="http://127.0.0.1:${FRONTEND_PORT}"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_${RANDOM}"
CONTAINER="delivery-project-contract-v85-mysql-${RUN_ID}"
FRESH_DB="project_contract_v85_fresh_${RUN_ID}"
UPGRADE_DB="project_contract_v85_upgrade_${RUN_ID}"
RUNTIME_DB="project_contract_v85_runtime_${RUN_ID}"
DB_USER="project_contract_v85_$$_${RANDOM}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
RUNTIME_DIR="$(mktemp -d /tmp/project-contract-v85.XXXXXX)"
SCREENSHOT_DIR="${ROOT_DIR}/tmp/project-contract-v85"
CANDIDATE_PID=""
FRONTEND_PID=""
FORMAL_PID=""
FORMAL_JAR=""
FORMAL_SHA=""
PASS=0
FAIL=0

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

listener_pid() {
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -1 || true
}

process_jar() {
  PID_VALUE="$1" python3 - <<'PY'
import os
import shlex
import subprocess

command = subprocess.check_output(
    ["ps", "-p", os.environ["PID_VALUE"], "-o", "command="],
    text=True,
).strip()
parts = shlex.split(command)
try:
    print(parts[parts.index("-jar") + 1])
except (ValueError, IndexError):
    pass
PY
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

mysql_root() {
  docker exec -e MYSQL_PWD="${ROOT_PASSWORD}" "${CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B -e "$1"
}

request() {
  local method="$1"
  local token="$2"
  local path="$3"
  local output="$4"
  local payload="${5:-}"
  local args=(
    -sS --connect-timeout 2 --max-time 20
    -o "${output}" -w '%{http_code}'
    -X "${method}"
  )
  if [[ -n "${token}" ]]; then
    args+=(-H "Authorization: Bearer ${token}")
  fi
  if [[ -n "${payload}" ]]; then
    args+=(-H 'Content-Type: application/json' -d "${payload}")
  fi
  curl "${args[@]}" "${BASE_URL}${path}"
}

json_value() {
  local file="$1"
  local expression="$2"
  FILE="${file}" EXPR="${expression}" python3 - <<'PY'
import json
import os

payload = json.load(open(os.environ["FILE"], encoding="utf-8"))
scope = {
    "__builtins__": {},
    "payload": payload,
    "data": payload.get("data"),
    "len": len,
    "set": set,
    "sorted": sorted,
    "str": str,
    "int": int,
    "float": float,
    "next": next,
    "all": all,
    "any": any,
}
value = eval(os.environ["EXPR"], scope, scope)
if isinstance(value, bool):
    print("true" if value else "false")
elif value is not None:
    print(value)
PY
}

wait_for_url() {
  local url="$1"
  local pid="$2"
  for _ in {1..180}; do
    if curl -fsS --connect-timeout 1 --max-time 3 "${url}" >/dev/null 2>&1; then
      return 0
    fi
    if [[ ! "${pid}" =~ ^[1-9][0-9]*$ ]] || ! kill -0 "${pid}" >/dev/null 2>&1; then
      return 1
    fi
    sleep 1
  done
  return 1
}

assert_safe_payloads() {
  FILES="$(printf '%s\n' "$@")" python3 - <<'PY'
import os
import re

patterns = [
    r"/Volumes(?:/|$)", r"/Users(?:/|$)", r"smb://", r"nas://",
    r'"bucket"\s*:', r'"objectKey"\s*:', r'"object_key"\s*:',
    r'"storageUri"\s*:', r'"storage_uri"\s*:',
    r'"password"\s*:', r'"secret"\s*:', r"\bselect\b.+\bfrom\b",
]
for path in os.environ["FILES"].splitlines():
    if not path:
        continue
    body = open(path, encoding="utf-8").read()
    for pattern in patterns:
        if re.search(pattern, body, re.IGNORECASE | re.DOTALL):
            raise SystemExit(f"sensitive response pattern: {pattern}")
PY
}

cleanup() {
  local exit_code=$?
  trap - EXIT INT TERM
  if [[ "${exit_code}" -ne 0 && "${FAIL}" -eq 0 ]]; then
    fail "门禁命令异常退出"
  fi
  stop_pid "${FRONTEND_PID}"
  stop_pid "${CANDIDATE_PID}"
  for _ in {1..40}; do
    if [[ -z "$(listener_pid "${CANDIDATE_PORT}")" \
      && -z "$(listener_pid "${FRONTEND_PORT}")" ]]; then
      break
    fi
    sleep 0.25
  done
  docker rm -f "${CONTAINER}" >/dev/null 2>&1 || true
  rm -rf "${RUNTIME_DIR}"

  if [[ -n "${FORMAL_PID}" ]]; then
    local current_pid current_jar current_sha
    current_pid="$(listener_pid 8080)"
    current_jar="$(process_jar "${current_pid}" 2>/dev/null || true)"
    current_sha=""
    if [[ -n "${current_jar}" && -f "${current_jar}" ]]; then
      current_sha="$(shasum -a 256 "${current_jar}" | awk '{print $1}')"
    fi
    if [[ "${current_pid}" == "${FORMAL_PID}" \
      && "${current_jar}" == "${FORMAL_JAR}" \
      && "${current_sha}" == "${FORMAL_SHA}" ]] \
      && curl -fsS --connect-timeout 2 --max-time 10 \
        http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"'; then
      pass "正式 8080 PID、JAR、SHA-256 与健康状态未变化"
    else
      fail "正式 8080 运行指纹发生变化"
      exit_code=1
    fi
  fi

  if [[ -z "$(listener_pid "${CANDIDATE_PORT}")" \
    && -z "$(listener_pid "${FRONTEND_PORT}")" ]] \
    && ! docker ps -a --format '{{.Names}}' | grep -Fxq "${CONTAINER}"; then
    pass "18184/5174、一次性 MySQL、受限账号和临时凭据已清理"
  else
    fail "候选资源清理不完整"
    exit_code=1
  fi

  printf '\nPROJECT-CONTRACT-1 isolated result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  if [[ "${FAIL}" -ne 0 ]]; then
    exit_code=1
  fi
  exit "${exit_code}"
}
trap cleanup EXIT INT TERM

printf 'PROJECT-CONTRACT-1 isolated migration and HTTP gate\n'

for port in "${CANDIDATE_PORT}" "${FRONTEND_PORT}"; do
  if [[ -n "$(listener_pid "${port}")" ]]; then
    fail "候选端口 ${port} 已被占用"
    exit 1
  fi
done
pass "18184 与 5174 候选端口可用"

FORMAL_PID="$(listener_pid 8080)"
FORMAL_JAR="$(process_jar "${FORMAL_PID}" 2>/dev/null || true)"
if [[ -z "${FORMAL_PID}" || -z "${FORMAL_JAR}" || ! -f "${FORMAL_JAR}" ]]; then
  fail "无法取得正式 8080 只读指纹"
  exit 1
fi
FORMAL_SHA="$(shasum -a 256 "${FORMAL_JAR}" | awk '{print $1}')"
if curl -fsS --connect-timeout 2 --max-time 10 \
  http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"'; then
  pass "正式 8080 健康且只读指纹已记录"
else
  fail "正式 8080 不健康"
  exit 1
fi

if [[ ! -f "${APP_JAR}" ]]; then
  fail "统一候选 JAR 不存在，请先完成 clean package"
  exit 1
fi
unzip -Z1 "${APP_JAR}" >"${RUNTIME_DIR}/jar-entries.txt"
if grep -Fxq 'BOOT-INF/classes/db/migration/V85__project_contract_receivables.sql' \
  "${RUNTIME_DIR}/jar-entries.txt"; then
  pass "统一候选 JAR 包含 V85 合同回款迁移"
else
  fail "统一候选 JAR 缺少 V85"
  exit 1
fi

docker run -d --rm \
  --name "${CONTAINER}" \
  -p 127.0.0.1::3306 \
  -e MYSQL_ROOT_PASSWORD="${ROOT_PASSWORD}" \
  mysql:8.4 >"${RUNTIME_DIR}/container-id"

ready=false
for _ in {1..120}; do
  if mysql_root 'SELECT 1;' >/dev/null 2>&1; then
    ready=true
    break
  fi
  sleep 0.5
done
if [[ "${ready}" != "true" ]]; then
  docker logs "${CONTAINER}" >&2 || true
  fail "MySQL 8.4 未健康启动"
  exit 1
fi

mysql_root "
  SET GLOBAL log_bin_trust_function_creators = 1;
  CREATE DATABASE \`${FRESH_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE DATABASE \`${UPGRADE_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE DATABASE \`${RUNTIME_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${FRESH_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${UPGRADE_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${RUNTIME_DB}\`.* TO '${DB_USER}'@'%';
"
DB_PORT="$(docker port "${CONTAINER}" 3306/tcp \
  | sed -nE 's#.*:([0-9]+)$#\1#p' | head -1)"
JDBC_SUFFIX='?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8'
export PROJECT_CONTRACT_V85_FRESH_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${FRESH_DB}${JDBC_SUFFIX}"
export PROJECT_CONTRACT_V85_UPGRADE_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${UPGRADE_DB}${JDBC_SUFFIX}"
export PROJECT_CONTRACT_V85_TEST_USERNAME="${DB_USER}"
export PROJECT_CONTRACT_V85_TEST_PASSWORD="${DB_PASSWORD}"
pass "一次性 MySQL 与三套隔离 schema/受限账号已创建"

"${BACKEND_DIR}/mvnw" -f "${BACKEND_DIR}/pom.xml" \
  -pl delivery-app -am \
  -Dtest=ProjectContractReceivablesV85MigrationContractTest,ProjectContractReceivablesV85MysqlIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test

for database in "${FRESH_DB}" "${UPGRADE_DB}"; do
  result="$(mysql_root "
    SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 0))
    FROM \`${database}\`.flyway_schema_history
    WHERE version IS NOT NULL;
  ")"
  if [[ "${result}" != '85:0' ]]; then
    fail "${database} 未完整迁移至 V85：${result}"
    exit 1
  fi
done
pass "MySQL 8.4 fresh V1→V85 与 V81→V85 均通过"

cat >"${RUNTIME_DIR}/candidate.properties" <<EOF
server.port=${CANDIDATE_PORT}
spring.datasource.url=jdbc:mysql://127.0.0.1:${DB_PORT}/${RUNTIME_DB}${JDBC_SUFFIX}
spring.datasource.username=${DB_USER}
spring.datasource.password=${DB_PASSWORD}
spring.flyway.enabled=true
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.flyway.target=85
spring.task.scheduling.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.storage.objectification.worker.enabled=false
delivery.storage.objectification.autopilot.enabled=false
delivery.storage.minio.enabled=false
delivery.mobile.enabled=false
delivery.mobile.development-password-login.enabled=false
delivery.collaboration.messaging.enabled=false
delivery.notification.data-steward.enabled=false
delivery.visualization.blender.enabled=false
bim.blender.enabled=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
delivery.collaboration.public-base-url=${BASE_URL}
delivery.collaboration.viewer-cookie-secure=false
delivery.security.jwt.secret=$(openssl rand -hex 32)
EOF
chmod 600 "${RUNTIME_DIR}/candidate.properties"

(
  cd "${ROOT_DIR}"
  BIM_ENGINE_PROVIDER=MOCK nohup java -jar "${APP_JAR}" \
    --spring.config.additional-location="file:${RUNTIME_DIR}/candidate.properties" \
    >"${RUNTIME_DIR}/candidate.log" 2>&1 &
  echo $! >"${RUNTIME_DIR}/candidate.pid"
)
CANDIDATE_PID="$(cat "${RUNTIME_DIR}/candidate.pid")"
if wait_for_url "${BASE_URL}/actuator/health" "${CANDIDATE_PID}" \
  && [[ "$(listener_pid "${CANDIDATE_PORT}")" == "${CANDIDATE_PID}" ]]; then
  pass "统一 JAR 在 18184 + 隔离库健康启动"
else
  tail -160 "${RUNTIME_DIR}/candidate.log" >&2 || true
  fail "18184 统一候选未健康启动"
  exit 1
fi

if [[ "$(mysql_root "
  SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 0))
  FROM \`${RUNTIME_DB}\`.flyway_schema_history WHERE version IS NOT NULL;
")" == '85:0' ]]; then
  pass "运行态隔离库 fresh V1→V85 成功"
else
  fail "运行态隔离库没有停在 V85"
  exit 1
fi

if [[ "$(mysql_root "
  SELECT CONCAT(
    (SELECT COUNT(*) FROM \`${RUNTIME_DB}\`.core_project_business_profiles WHERE project_id=1 AND deleted=0),
    ':',
    (SELECT COUNT(*) FROM \`${RUNTIME_DB}\`.core_project_payment_stages WHERE project_id=1 AND deleted=0)
  );
")" != '0:0' ]]; then
  fail "读取前隔离项目已存在合同台账夹具"
  exit 1
fi

ADMIN_LOGIN_STATUS="$(request POST '' '/api/core/auth/login' \
  "${RUNTIME_DIR}/admin-login.json" '{"username":"admin","password":"123456"}')"
ADMIN_TOKEN="$(json_value "${RUNTIME_DIR}/admin-login.json" "(data or {}).get('accessToken')")"
if [[ "${ADMIN_LOGIN_STATUS}" == '200' && -n "${ADMIN_TOKEN}" ]]; then
  pass "隔离超级管理员登录成功"
else
  fail "隔离超级管理员登录失败"
  exit 1
fi

DEFAULT_STATUS="$(request GET "${ADMIN_TOKEN}" \
  '/api/data-steward/projects/1/contract-profile' \
  "${RUNTIME_DIR}/contract-default.json")"
if [[ "${DEFAULT_STATUS}" == '200' ]] && FILE="${RUNTIME_DIR}/contract-default.json" python3 - <<'PY'
import json
import os

payload = json.load(open(os.environ["FILE"], encoding="utf-8"))
assert payload["code"] == "OK", payload
data = payload["data"]
assert data["projectId"] == 1, data
assert data["rowVersion"] == 0, data
assert data["editable"] is True, data
assert data["availableActions"] == ["VIEW", "MANAGE"], data
assert [row["stageName"] for row in data["stages"]] == [
    "合同签订款", "项目启动款", "方案成果款",
    "阶段成果款", "交付验收款", "尾款",
], data
assert all(row["plannedPercent"] is None for row in data["stages"]), data
assert all(row["receivedPercent"] is None for row in data["stages"]), data
PY
then
  pass "首次 GET 返回六个正确默认阶段和空白比例"
else
  fail "默认合同视图不符合冻结契约"
  exit 1
fi

if [[ "$(mysql_root "
  SELECT CONCAT(
    (SELECT COUNT(*) FROM \`${RUNTIME_DB}\`.core_project_business_profiles WHERE project_id=1 AND deleted=0),
    ':',
    (SELECT COUNT(*) FROM \`${RUNTIME_DB}\`.core_project_payment_stages WHERE project_id=1 AND deleted=0)
  );
")" == '0:0' ]]; then
  pass "首次 GET 不写经营档案或六阶段台账"
else
  fail "首次 GET 产生了数据库写入"
fi

ENGINEER_LOGIN_STATUS="$(request POST '' '/api/core/auth/login' \
  "${RUNTIME_DIR}/engineer-login.json" \
  '{"username":"delivery.engineer","password":"Engineer@123"}')"
ENGINEER_TOKEN="$(json_value "${RUNTIME_DIR}/engineer-login.json" "(data or {}).get('accessToken')")"
if [[ "${ENGINEER_LOGIN_STATUS}" == '200' && -n "${ENGINEER_TOKEN}" ]]; then
  pass "隔离普通项目成员登录成功"
else
  fail "隔离普通项目成员登录失败"
  exit 1
fi

MEMBER_STATUS="$(request GET "${ENGINEER_TOKEN}" \
  '/api/data-steward/projects/1/contract-profile' \
  "${RUNTIME_DIR}/member-forbidden.json")"
if [[ "${MEMBER_STATUS}" == '403' \
  && "$(json_value "${RUNTIME_DIR}/member-forbidden.json" "payload.get('code')")" == \
    'PROJECT_CONTRACT_FORBIDDEN' ]]; then
  pass "普通成员无合同查看权限并返回稳定 403"
else
  fail "普通成员合同权限边界异常"
fi

CROSS_STATUS="$(request GET "${ENGINEER_TOKEN}" \
  '/api/data-steward/projects/2/contract-profile' \
  "${RUNTIME_DIR}/cross-project-forbidden.json")"
MISSING_STATUS="$(request GET "${ADMIN_TOKEN}" \
  '/api/data-steward/projects/999/contract-profile' \
  "${RUNTIME_DIR}/missing-project.json")"
if [[ "${CROSS_STATUS}" == '403' && "${MISSING_STATUS}" == '404' ]]; then
  pass "跨项目读取与不存在项目均关闭失败"
else
  fail "跨项目或不存在项目边界异常"
fi

INVALID_PAYLOAD='{"expectedVersion":0,"projectName":"隔离合同项目","contractClientName":"测试甲方","contractAmount":1000000,"expectedPaymentDate":"2026-09-30","paymentReminderLeadDays":3,"businessRemark":"不会保存","stages":[{"stageNo":1,"stageName":"合同签订款","plannedPercent":20,"receivedPercent":0},{"stageNo":2,"stageName":"项目启动款","plannedPercent":20,"receivedPercent":0},{"stageNo":3,"stageName":"方案成果款","plannedPercent":20,"receivedPercent":0},{"stageNo":4,"stageName":"阶段成果款","plannedPercent":20,"receivedPercent":0},{"stageNo":5,"stageName":"交付验收款","plannedPercent":5,"receivedPercent":0},{"stageNo":6,"stageName":"尾款","plannedPercent":5,"receivedPercent":0}]}'
INVALID_STATUS="$(request PUT "${ADMIN_TOKEN}" \
  '/api/data-steward/projects/1/contract-profile' \
  "${RUNTIME_DIR}/invalid-total.json" "${INVALID_PAYLOAD}")"
if [[ "${INVALID_STATUS}" == '400' \
  && "$(json_value "${RUNTIME_DIR}/invalid-total.json" "payload.get('code')")" == \
    'PROJECT_CONTRACT_PLANNED_PERCENT_TOTAL_INVALID' ]]; then
  pass "六阶段应收比例不足 100% 被稳定拒绝"
else
  fail "六阶段总比例校验异常"
fi

REMARK_SENTINEL="PCON-REMARK-${RUN_ID}"
VALID_PAYLOAD="{\"expectedVersion\":0,\"projectName\":\"隔离合同项目\",\"contractClientName\":\"测试甲方\",\"contractAmount\":1000000,\"expectedPaymentDate\":\"2026-09-30\",\"paymentReminderLeadDays\":7,\"businessRemark\":\"${REMARK_SENTINEL}\",\"stages\":[{\"stageNo\":1,\"stageName\":\"合同签订款\",\"plannedPercent\":20,\"receivedPercent\":20},{\"stageNo\":2,\"stageName\":\"项目启动款\",\"plannedPercent\":20,\"receivedPercent\":10},{\"stageNo\":3,\"stageName\":\"方案成果款\",\"plannedPercent\":20,\"receivedPercent\":0},{\"stageNo\":4,\"stageName\":\"阶段成果款\",\"plannedPercent\":20,\"receivedPercent\":0},{\"stageNo\":5,\"stageName\":\"交付验收款\",\"plannedPercent\":15,\"receivedPercent\":0},{\"stageNo\":6,\"stageName\":\"尾款\",\"plannedPercent\":5,\"receivedPercent\":0}]}"
SAVE_STATUS="$(request PUT "${ADMIN_TOKEN}" \
  '/api/data-steward/projects/1/contract-profile' \
  "${RUNTIME_DIR}/contract-saved.json" "${VALID_PAYLOAD}")"
if [[ "${SAVE_STATUS}" == '200' ]] && FILE="${RUNTIME_DIR}/contract-saved.json" python3 - <<'PY'
import json
import os

payload = json.load(open(os.environ["FILE"], encoding="utf-8"))
assert payload["code"] == "OK", payload
data = payload["data"]
assert data["projectName"] == "隔离合同项目", data
assert float(data["contractAmount"]) == 1_000_000, data
assert float(data["receivedAmount"]) == 300_000, data
assert float(data["outstandingAmount"]) == 700_000, data
assert float(data["paymentProgressPercent"]) == 30, data
assert data["paymentStatus"] == "PARTIAL", data
assert data["nextIncompleteStageNo"] == 2, data
assert data["nextIncompleteStageName"] == "项目启动款", data
assert data["paymentReminderLeadDays"] == 7, data
assert data["rowVersion"] == 1, data
assert len(data["stages"]) == 6, data
PY
then
  pass "六阶段保存、派生金额、下阶段和提醒配置正确"
else
  fail "合同六阶段保存结果异常"
  exit 1
fi

DB_STATE="$(mysql_root "
  SELECT CONCAT(
    profile.contract_amount, ':', profile.received_amount, ':',
    profile.source_payment_progress_percent, ':', profile.payment_reminder_lead_days, ':',
    profile.row_version, ':',
    (SELECT COUNT(*) FROM \`${RUNTIME_DB}\`.core_project_payment_stages stage
      WHERE stage.project_id=1 AND stage.deleted=0), ':',
    (SELECT COUNT(*) FROM \`${RUNTIME_DB}\`.core_audit_logs audit
      WHERE audit.project_id=1 AND audit.action_code='project.contract.update')
  )
  FROM \`${RUNTIME_DB}\`.core_project_business_profiles profile
  WHERE profile.project_id=1 AND profile.deleted=0;
")"
if [[ "${DB_STATE}" == '1000000.00:300000.00:30.00:7:1:6:1' ]]; then
  pass "MySQL 权威摘要、六阶段和单次聚合审计一致"
else
  fail "MySQL 合同台账状态异常：${DB_STATE}"
fi

if [[ "$(mysql_root "
  SELECT COUNT(*) FROM \`${RUNTIME_DB}\`.core_audit_logs
  WHERE action_code='project.contract.update'
    AND CAST(details_json AS CHAR) LIKE '%${REMARK_SENTINEL}%';
")" == '0' ]]; then
  pass "聚合审计不记录备注正文"
else
  fail "聚合审计泄露备注正文"
fi

STALE_STATUS="$(request PUT "${ADMIN_TOKEN}" \
  '/api/data-steward/projects/1/contract-profile' \
  "${RUNTIME_DIR}/stale-version.json" "${VALID_PAYLOAD}")"
if [[ "${STALE_STATUS}" == '409' \
  && "$(json_value "${RUNTIME_DIR}/stale-version.json" "payload.get('code')")" == \
    'PROJECT_CONTRACT_VERSION_CONFLICT' \
  && "$(json_value "${RUNTIME_DIR}/stale-version.json" "data.get('rowVersion')")" == '1' ]]; then
  pass "过期 expectedVersion 返回 409 和最新只读合同"
else
  fail "并发版本冲突门禁异常"
fi

OPENAPI_STATUS="$(request GET '' '/v3/api-docs' "${RUNTIME_DIR}/openapi.json")"
if [[ "${OPENAPI_STATUS}" == '200' \
  && "$(json_value "${RUNTIME_DIR}/openapi.json" \
    "'/api/data-steward/projects/{projectId}/contract-profile' in payload.get('paths', {})")" == 'true' ]]; then
  pass "统一 OpenAPI 包含合同额 GET/PUT 路由"
else
  fail "统一 OpenAPI 缺少合同额路由"
fi

if assert_safe_payloads \
  "${RUNTIME_DIR}/contract-default.json" \
  "${RUNTIME_DIR}/contract-saved.json" \
  "${RUNTIME_DIR}/member-forbidden.json" \
  "${RUNTIME_DIR}/stale-version.json"; then
  pass "合同接口未泄露 NAS、MinIO、密钥或 SQL 定位"
else
  fail "合同接口敏感字段扫描失败"
fi

rm -rf "${SCREENSHOT_DIR}"
mkdir -p "${SCREENSHOT_DIR}"
(
  cd "${FRONTEND_DIR}"
  VITE_API_PROXY_TARGET="${BASE_URL}" VITE_FRONTEND_PORT="${FRONTEND_PORT}" \
    nohup node "${FRONTEND_DIR}/node_modules/vite/bin/vite.js" --host 127.0.0.1 \
    >"${RUNTIME_DIR}/frontend.log" 2>&1 &
  echo $! >"${RUNTIME_DIR}/frontend.pid"
)
FRONTEND_PID="$(cat "${RUNTIME_DIR}/frontend.pid")"
if wait_for_url "${FRONTEND_URL}/login" "${FRONTEND_PID}"; then
  pass "5174 DataHub 候选前端健康"
else
  tail -120 "${RUNTIME_DIR}/frontend.log" >&2 || true
  fail "DataHub 候选前端未启动"
  exit 1
fi

if NODE_PATH="/Users/vc/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules" \
  FRONTEND_URL="${FRONTEND_URL}" SCREENSHOT_DIR="${SCREENSHOT_DIR}" \
  /Users/vc/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/bin/node <<'JS'
const { chromium } = require('playwright');
const fs = require('fs');

(async () => {
  const browser = await chromium.launch({ headless: true });
  const sizes = [
    { name: 'mobile-390', width: 390, height: 844 },
    { name: 'desktop-1440', width: 1440, height: 900 }
  ];
  const expectedNames = [
    '合同签订款', '项目启动款', '方案成果款',
    '阶段成果款', '交付验收款', '尾款'
  ];

  for (const size of sizes) {
    const context = await browser.newContext({ viewport: size });
    const page = await context.newPage();
    await page.goto(`${process.env.FRONTEND_URL}/login?fresh=1`, { waitUntil: 'domcontentloaded' });
    await page.getByPlaceholder('请输入手机号或用户名').fill('admin');
    await page.getByPlaceholder('请输入密码').fill('123456');
    await page.getByRole('button', { name: '登录', exact: true }).click();
    await page.waitForURL(/data-steward|work-center|access-pending/, { timeout: 20000 });

    await page.goto(`${process.env.FRONTEND_URL}/data-steward/assets/1?tab=contract`, {
      waitUntil: 'domcontentloaded'
    });
    await page.getByRole('heading', { name: '合同额与回款计划' })
      .waitFor({ state: 'visible', timeout: 30000 });
    for (let index = 0; index < expectedNames.length; index += 1) {
      const input = page.getByLabel(`第 ${index + 1} 阶段名称`);
      if (await input.inputValue() !== expectedNames[index]) {
        throw new Error(`stage ${index + 1} name mismatch`);
      }
    }
    const overflow = await page.evaluate(() => ({
      viewport: window.innerWidth,
      document: document.documentElement.scrollWidth,
      body: document.body.scrollWidth
    }));
    if (overflow.document > overflow.viewport || overflow.body > overflow.viewport) {
      throw new Error(`${size.name} horizontal overflow: ${JSON.stringify(overflow)}`);
    }
    const screenshot = `${process.env.SCREENSHOT_DIR}/${size.name}.png`;
    await page.screenshot({ path: screenshot, fullPage: true });
    if (!fs.existsSync(screenshot) || fs.statSync(screenshot).size < 20000) {
      throw new Error(`${size.name} screenshot is blank or incomplete`);
    }

    await context.close();
  }
  await browser.close();
})().catch((error) => {
  console.error(error);
  process.exit(1);
});
JS
then
  pass "390/1440 合同页面、六阶段名称与横向溢出验收通过"
else
  fail "合同额响应式浏览器验收失败"
fi

if git -C "${ROOT_DIR}" diff --check; then
  pass "git diff --check 通过"
else
  fail "git diff --check 失败"
fi

[[ "${FAIL}" -eq 0 ]]
