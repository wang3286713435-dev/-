#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
APP_JAR="${APP_JAR:-${BACKEND_DIR}/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
PORT="${CANDIDATE_PORT:-18184}"
MYSQL_IMAGE="${MYSQL_IMAGE:-mysql:8.4}"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_${RANDOM}"
CONTAINER="zhuoyu-nas-source-closure-${RUN_ID}"
DATABASE="nas_source_closure_${RUN_ID}"
DB_USER="nas_closure_$$_${RANDOM}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
RUNTIME_DIR="$(mktemp -d /tmp/zhuoyu-nas-source-closure.XXXXXX)"
CANDIDATE_PID=""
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
  lsof -nP -tiTCP:"$1" -sTCP:LISTEN 2>/dev/null | head -n 1 || true
}

process_jar() {
  local pid="$1"
  PID_VALUE="${pid}" python3 - <<'PY'
import os
import shlex
import subprocess

command = subprocess.check_output(
    ["ps", "-p", os.environ["PID_VALUE"], "-o", "command="], text=True
).strip()
parts = shlex.split(command)
try:
    print(parts[parts.index("-jar") + 1])
except (ValueError, IndexError):
    print("")
PY
}

formal_fingerprint() {
  local pid jar sha health
  pid="$(listener_pid 8080)"
  jar=""
  sha=""
  health="DOWN"
  if [[ "${pid}" =~ ^[1-9][0-9]*$ ]]; then
    jar="$(process_jar "${pid}")"
  fi
  [[ -n "${jar}" && -f "${jar}" ]] \
    && sha="$(shasum -a 256 "${jar}" | awk '{print $1}')"
  curl -fsS --connect-timeout 2 --max-time 8 \
    http://127.0.0.1:8080/actuator/health 2>/dev/null \
    | grep -q '"status":"UP"' && health="UP" || true
  printf '%s|%s|%s|%s' "${pid}" "${jar}" "${sha}" "${health}"
}

stop_candidate() {
  local pid="${CANDIDATE_PID:-}"
  [[ "${pid}" =~ ^[1-9][0-9]*$ ]] || return 0
  kill "${pid}" >/dev/null 2>&1 || true
  for _ in {1..40}; do
    kill -0 "${pid}" >/dev/null 2>&1 || return 0
    sleep 0.25
  done
  kill -9 "${pid}" >/dev/null 2>&1 || true
}

cleanup() {
  local result=$?
  trap - EXIT INT TERM
  set +e
  stop_candidate
  docker rm -f "${CONTAINER}" >/dev/null 2>&1 || true
  rm -rf "${RUNTIME_DIR}"
  if [[ "$(formal_fingerprint)" == "${FORMAL_BEFORE:-}" ]]; then
    pass "正式 8080 PID、JAR、SHA-256 与健康状态未变化"
  else
    fail "正式 8080 指纹发生变化"
  fi
  printf '\nNAS source reconciliation closure: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  [[ "${result}" -eq 0 && "${FAIL}" -eq 0 ]] || exit 1
}
trap cleanup EXIT INT TERM

mysql_root() {
  docker exec -e MYSQL_PWD="${ROOT_PASSWORD}" "${CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B -e "$1"
}

mysql_candidate() {
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_USER}" -N -B \
      "${DATABASE}" -e "$1"
}

printf 'NAS source reconciliation closure isolated gate\n'
[[ -f "${APP_JAR}" ]] || { fail "统一候选 JAR 不存在"; exit 1; }
[[ -z "$(listener_pid "${PORT}")" ]] || { fail "${PORT} 已被占用"; exit 1; }
FORMAL_BEFORE="$(formal_fingerprint)"
[[ "${FORMAL_BEFORE##*|}" == "UP" ]] \
  || { fail "正式 8080 启动前不健康"; exit 1; }
pass "正式 8080 指纹已冻结"

docker run -d --rm --name "${CONTAINER}" \
  -p 127.0.0.1::3306 \
  -e MYSQL_ROOT_PASSWORD="${ROOT_PASSWORD}" \
  "${MYSQL_IMAGE}" \
  --character-set-server=utf8mb4 \
  --collation-server=utf8mb4_unicode_ci >"${RUNTIME_DIR}/container-id"

ready=false
for _ in {1..120}; do
  if mysql_root 'SELECT 1;' >/dev/null 2>&1; then
    ready=true
    break
  fi
  sleep 0.5
done
[[ "${ready}" == "true" ]] || { fail "一次性 MySQL 8.4 未就绪"; exit 1; }

mysql_root "
  SET GLOBAL log_bin_trust_function_creators = 1;
  CREATE DATABASE \`${DATABASE}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${DATABASE}\`.* TO '${DB_USER}'@'%';
"
DB_PORT="$(docker port "${CONTAINER}" 3306/tcp \
  | sed -nE 's#.*:([0-9]+)$#\1#p' | head -1)"
JDBC_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${DATABASE}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8"
pass "一次性 MySQL 8.4 与非 root 隔离账号已就绪"

export NAS_SOURCE_CLOSURE_MYSQL_URL="${JDBC_URL}"
export NAS_SOURCE_CLOSURE_MYSQL_USERNAME="${DB_USER}"
export NAS_SOURCE_CLOSURE_MYSQL_PASSWORD="${DB_PASSWORD}"
REPORT="${BACKEND_DIR}/delivery-app/target/surefire-reports/TEST-com.zhuoyu.delivery.app.NasSourceReconciliationClosureMysqlIntegrationTest.xml"
rm -f "${REPORT}"
"${BACKEND_DIR}/mvnw" -f "${BACKEND_DIR}/pom.xml" \
  -pl delivery-app -am \
  -Dtest=NasSourceReconciliationClosureMysqlIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test

REPORT="${REPORT}" python3 - <<'PY'
import os
import pathlib
import xml.etree.ElementTree as ET

report = pathlib.Path(os.environ["REPORT"])
if not report.is_file():
    raise SystemExit(f"missing surefire report: {report}")
suite = ET.parse(report).getroot()
actual = {name: int(suite.attrib.get(name, "0")) for name in (
    "tests", "failures", "errors", "skipped"
)}
expected = {"tests": 1, "failures": 0, "errors": 0, "skipped": 0}
if actual != expected:
    raise SystemExit(f"unexpected MySQL integration result: {actual}")
PY
[[ "$(mysql_candidate "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 0)) FROM flyway_schema_history WHERE version IS NOT NULL;")" == '91:0' ]] \
  || { fail "fresh V1→V91 Flyway 历史异常"; exit 1; }
pass "MySQL 8.4 真实事务门禁通过且本批无新 Flyway"

cat >"${RUNTIME_DIR}/candidate.properties" <<EOF
server.port=${PORT}
server.address=127.0.0.1
spring.datasource.url=${JDBC_URL}
spring.datasource.username=${DB_USER}
spring.datasource.password=${DB_PASSWORD}
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.task.scheduling.enabled=false
delivery.asset.job-worker.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.storage.objectification.queue-worker.enabled=false
delivery.storage.objectification.integrity-sweep.enabled=false
delivery.storage.high-confidence-governance.auto-apply-enabled=false
delivery.notification.data-steward.enabled=false
delivery.storage.minio.enabled=false
delivery.storage.s3-compatible.enabled=false
delivery.bim-lw.activation.worker=false
delivery.bim-lw.activation.retry=false
delivery.mobile.enabled=false
EOF
chmod 600 "${RUNTIME_DIR}/candidate.properties"

java -Djava.io.tmpdir="${RUNTIME_DIR}" -jar "${APP_JAR}" \
  --spring.config.additional-location="file:${RUNTIME_DIR}/candidate.properties" \
  >"${RUNTIME_DIR}/candidate.log" 2>&1 &
CANDIDATE_PID="$!"

healthy=false
for _ in {1..180}; do
  if curl -fsS --connect-timeout 1 --max-time 3 \
      "http://127.0.0.1:${PORT}/actuator/health" 2>/dev/null \
      | grep -q '"status":"UP"'; then
    healthy=true
    break
  fi
  kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1 || break
  sleep 1
done
if [[ "${healthy}" != "true" ]]; then
  tail -n 160 "${RUNTIME_DIR}/candidate.log" >&2 || true
  fail "18184 统一候选未健康启动"
  exit 1
fi
[[ "$(listener_pid "${PORT}")" == "${CANDIDATE_PID}" ]] \
  || { fail "18184 listener 不属于本批候选"; exit 1; }
[[ "$(process_jar "${CANDIDATE_PID}")" == "${APP_JAR}" ]] \
  || { fail "18184 实际运行 JAR 与候选不一致"; exit 1; }
[[ "$(mysql_candidate "SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 0)) FROM flyway_schema_history WHERE version IS NOT NULL;")" == '91:0' ]] \
  || { fail "18184 启动后 Flyway 漂移"; exit 1; }
pass "统一 JAR 在 127.0.0.1:18184 + 隔离 V91 数据库健康启动"

if rg -n '(password=|secret=|token=|nas://|smb://|object_key|bucket)' \
    "${RUNTIME_DIR}/candidate.log" >/dev/null; then
  fail "候选日志出现敏感存储定位或凭据"
  exit 1
fi
pass "候选日志未暴露 NAS/MinIO 定位或凭据"

stop_candidate
CANDIDATE_PID=""
[[ -z "$(listener_pid "${PORT}")" ]] || { fail "18184 未释放"; exit 1; }
pass "18184 与隔离资源进入精确清理"
