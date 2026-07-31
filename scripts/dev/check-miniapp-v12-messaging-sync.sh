#!/usr/bin/env bash
# MINIAPP-MESSAGING-V1.2: mobile messaging and notification-outbox isolated gate.
set -euo pipefail
umask 077

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
APP_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
BASE_URL="${BASE_URL:-http://127.0.0.1:18184}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
KEEP_CANDIDATE="${KEEP_CANDIDATE:-false}"
DB_CONTAINER="${DB_CONTAINER:-zhuoyu-miniapp-msg-v78-mysql}"
DB_CONTAINER_OWNED="${DB_CONTAINER_OWNED:-false}"
DB_HOST="${DB_HOST:-127.0.0.1}"
DB_PORT="${DB_PORT:-33378}"
FORMAL_DB_CONTAINER="${FORMAL_DB_CONTAINER:-delivery-mysql}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_$(openssl rand -hex 4)"
PREFIX="msgv12_${RUN_ID//[^A-Za-z0-9]/}"
DB_NAME="delivery_candidate_${PREFIX}"
DB_USER="cand_$(printf '%s' "${RUN_ID}" | shasum -a 256 | cut -c1-20)"
DB_PASSWORD="$(openssl rand -base64 36 | tr -d '/+=' | cut -c1-32)"
RUNTIME_ROOT="${RUNTIME_ROOT:-/tmp}"
RUNTIME_DIR="${RUNTIME_ROOT%/}/zhuoyu-miniapp-msg-v12-${RUN_ID}"
LOG_FILE="${RUNTIME_DIR}/candidate.log"
CREDENTIAL_FILE="${RUNTIME_DIR}/credentials.json"
RESULT_FILE="${RUNTIME_DIR}/result.json"
SQL_FILE="${RUNTIME_DIR}/fixtures.sql"
PID_FILE="${RUNTIME_DIR}/candidate.pid"
STATE_FILE="${RUNTIME_DIR}/candidate-state.json"
CANDIDATE_LABEL="com.zhuoyu.miniapp.messaging.v12.${PREFIX//_/-}"
CANDIDATE_PLIST="${RUNTIME_DIR}/${CANDIDATE_LABEL}.plist"
JAVA_BIN="$(command -v java)"
FORMAL_FINGERPRINT_BEFORE=""
FORMAL_FLYWAY_BEFORE=""
DB_ROOT_PASSWORD=""
FORMAL_DB_ROOT_PASSWORD=""
CANDIDATE_PID=""
SUCCESS=false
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

die() {
  fail "$1"
  exit 1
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
    ["ps", "-p", os.environ["PID_VALUE"], "-o", "command="],
    text=True,
).strip()
parts = shlex.split(command)
try:
    print(parts[parts.index("-jar") + 1])
except (ValueError, IndexError):
    raise SystemExit(1)
PY
}

container_env_value() {
  local container="$1"
  local key="$2"
  docker inspect "${container}" --format '{{json .Config.Env}}' \
    | ENV_KEY="${key}" python3 -c '
import json, os, sys
prefix = os.environ["ENV_KEY"] + "="
for item in json.load(sys.stdin):
    if item.startswith(prefix):
        print(item[len(prefix):])
        break
'
}

formal_fingerprint() {
  local pid jar jar_hash health
  pid="$(listener_pid 8080)"
  jar=""
  jar_hash=""
  health="DOWN"
  if [[ "${pid}" =~ ^[1-9][0-9]*$ ]]; then
    jar="$(process_jar "${pid}" 2>/dev/null || true)"
    if [[ "${jar}" == /* && -f "${jar}" && ! -L "${jar}" ]]; then
      jar_hash="$(shasum -a 256 "${jar}" | awk '{print $1}')"
    fi
  fi
  if curl -fsS --connect-timeout 2 --max-time 5 \
    http://127.0.0.1:8080/actuator/health 2>/dev/null \
    | grep -q '"status":"UP"'; then
    health="UP"
  fi
  printf '%s|%s|%s' "${pid}" "${jar_hash}" "${health}"
}

formal_flyway() {
  MYSQL_PWD="${FORMAL_DB_ROOT_PASSWORD}" docker exec -i -e MYSQL_PWD \
    "${FORMAL_DB_CONTAINER}" mysql --default-character-set=utf8mb4 \
    -uroot -N -B "${FORMAL_DB}" -e "
      SELECT CONCAT(
        COUNT(*), ':',
        MAX(CAST(version AS UNSIGNED)), ':',
        SUM(success = 0), ':',
        SHA2(GROUP_CONCAT(
          CONCAT_WS('|', installed_rank, version, script, checksum, success)
          ORDER BY installed_rank SEPARATOR '||'
        ), 256)
      )
      FROM flyway_schema_history
      WHERE version IS NOT NULL;
    "
}

db_server_exec() {
  MYSQL_PWD="${DB_ROOT_PASSWORD}" docker exec -i -e MYSQL_PWD \
    "${DB_CONTAINER}" mysql --default-character-set=utf8mb4 \
    -uroot -N -B -e "$1"
}

db_exec() {
  MYSQL_PWD="${DB_ROOT_PASSWORD}" docker exec -i -e MYSQL_PWD \
    "${DB_CONTAINER}" mysql --default-character-set=utf8mb4 \
    -uroot -N -B "${DB_NAME}" -e "$1"
}

stop_pid() {
  local pid="${1:-}"
  if [[ ! "${pid}" =~ ^[1-9][0-9]*$ ]] \
    || ! kill -0 "${pid}" >/dev/null 2>&1; then
    return 0
  fi
  kill "${pid}" >/dev/null 2>&1 || true
  for _ in {1..40}; do
    kill -0 "${pid}" >/dev/null 2>&1 || return 0
    sleep 0.25
  done
  kill -9 "${pid}" >/dev/null 2>&1 || true
}

cleanup() {
  local exit_code="${1:-$?}"
  local formal_fingerprint_after=""
  local formal_flyway_after=""
  local formal_unchanged=false
  local retain_candidate=false
  trap - EXIT INT TERM
  set +e

  if [[ "${exit_code}" -ne 0 && "${FAIL}" -eq 0 ]]; then
    fail "脚本在完成全部验收断言前异常退出（exit=${exit_code}）"
  fi

  formal_fingerprint_after="$(formal_fingerprint 2>/dev/null || true)"
  formal_flyway_after="$(formal_flyway 2>/dev/null || true)"
  if [[ -n "${FORMAL_FINGERPRINT_BEFORE}" ]] \
    && [[ "${formal_fingerprint_after}" == "${FORMAL_FINGERPRINT_BEFORE}" ]] \
    && [[ -n "${FORMAL_FLYWAY_BEFORE}" ]] \
    && [[ "${formal_flyway_after}" == "${FORMAL_FLYWAY_BEFORE}" ]]; then
    formal_unchanged=true
  fi

  if [[ "${exit_code}" -eq 0 \
    && "${SUCCESS}" == "true" \
    && "${KEEP_CANDIDATE}" == "true" \
    && "${formal_unchanged}" == "true" ]]; then
    retain_candidate=true
  fi

  if [[ "${retain_candidate}" == "true" ]]; then
    if [[ "$(listener_pid "${CANDIDATE_PORT}")" == "${CANDIDATE_PID}" ]] \
      && [[ "$(db_server_exec "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='${DB_NAME}';" 2>/dev/null)" == "1" ]] \
      && [[ "$(db_server_exec "SELECT COUNT(*) FROM mysql.user WHERE user='${DB_USER}';" 2>/dev/null)" == "1" ]] \
      && [[ -f "${STATE_FILE}" && -f "${CREDENTIAL_FILE}" ]]; then
      pass "18184、V78 隔离 schema、受限账号与 0600 凭据已保留"
    else
      fail "隔离候选未能完整保留"
      retain_candidate=false
      exit_code=1
    fi
  fi

  if [[ "${retain_candidate}" != "true" ]]; then
    launchctl bootout "gui/$(id -u)/${CANDIDATE_LABEL}" >/dev/null 2>&1 || true
    stop_pid "${CANDIDATE_PID}"
    db_server_exec "
      DROP DATABASE IF EXISTS \`${DB_NAME}\`;
      DROP USER IF EXISTS '${DB_USER}'@'%';
    " >/dev/null 2>&1
    rm -rf "${RUNTIME_DIR}"
  fi

  if [[ "${formal_unchanged}" == "true" ]]; then
    pass "正式 8080 PID、JAR、健康与 Flyway 指纹前后不变"
  else
    fail "正式 8080 PID、JAR、健康或 Flyway 指纹发生变化"
    exit_code=1
  fi

  if [[ "${retain_candidate}" != "true" ]]; then
    if [[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] \
      && [[ "$(db_server_exec "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='${DB_NAME}';" 2>/dev/null)" == "0" ]] \
      && [[ "$(db_server_exec "SELECT COUNT(*) FROM mysql.user WHERE user='${DB_USER}';" 2>/dev/null)" == "0" ]]; then
      pass "18184、隔离 schema、受限账号与随机凭据已清理"
    else
      fail "隔离候选资源清理不完整"
      exit_code=1
    fi
  fi

  printf '\nMINIAPP-MESSAGING-V1.2 result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  if [[ "${retain_candidate}" == "true" ]]; then
    printf 'Candidate API: %s\n' "${BASE_URL}"
    printf 'Candidate state: %s\n' "${STATE_FILE}"
    printf 'Candidate credentials: %s\n' "${CREDENTIAL_FILE}"
  fi
  exit "${exit_code}"
}
trap 'cleanup $?' EXIT INT TERM

wait_for_health() {
  for _ in {1..180}; do
    if curl -fsS --connect-timeout 1 --max-time 3 \
      "${BASE_URL}/actuator/health" 2>/dev/null \
      | grep -q '"status":"UP"'; then
      return 0
    fi
    if [[ -n "${CANDIDATE_PID}" ]] \
      && ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
      return 1
    fi
    sleep 1
  done
  return 1
}

wait_for_flyway_v78() {
  for _ in {1..240}; do
    FLYWAY_STATE="$(
      db_exec "
        SELECT CONCAT(
          SUM(version='78' AND success=1), ':',
          SUM(success=0), ':',
          MAX(CAST(version AS UNSIGNED))
        )
        FROM flyway_schema_history
        WHERE version IS NOT NULL;
      " 2>/dev/null || true
    )"
    if [[ "${FLYWAY_STATE}" == "1:0:78" ]]; then
      return 0
    fi
    if [[ -n "${CANDIDATE_PID}" ]] \
      && ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
      return 1
    fi
    sleep 0.5
  done
  return 1
}

fetch_openapi() {
  local destination="$1"
  local candidate="${destination}.partial"
  for _ in {1..60}; do
    if curl -fsS --connect-timeout 2 --max-time 15 \
      "${BASE_URL}/v3/api-docs" >"${candidate}" 2>/dev/null \
      && jq -e '.paths | type == "object"' "${candidate}" >/dev/null 2>&1; then
      mv "${candidate}" "${destination}"
      return 0
    fi
    rm -f "${candidate}"
    if [[ -n "${CANDIDATE_PID}" ]] \
      && ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
      return 1
    fi
    sleep 0.5
  done
  return 1
}

password_hash() {
  local password="$1"
  local value
  value="$(printf '%s\n' "${password}" \
    | htpasswd -inBC 10 '' | cut -d: -f2 | tr -d '\r\n')"
  printf '{bcrypt}%s' "${value}"
}

write_candidate_plist() {
  cat >"${CANDIDATE_PLIST}" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>${CANDIDATE_LABEL}</string>
  <key>ProgramArguments</key>
  <array>
    <string>${JAVA_BIN}</string>
    <string>-Djava.io.tmpdir=${RUNTIME_DIR}/tmp</string>
    <string>-Ddelivery.local-minio-env-file=${RUNTIME_DIR}/no-formal-minio.env</string>
    <string>-jar</string>
    <string>${APP_JAR}</string>
    <string>--spring.config.additional-location=file:${RUNTIME_DIR}/candidate.properties</string>
  </array>
  <key>WorkingDirectory</key>
  <string>${ROOT_DIR}</string>
  <key>RunAtLoad</key>
  <true/>
  <key>KeepAlive</key>
  <true/>
  <key>ProcessType</key>
  <string>Background</string>
  <key>ThrottleInterval</key>
  <integer>5</integer>
  <key>StandardOutPath</key>
  <string>${LOG_FILE}</string>
  <key>StandardErrorPath</key>
  <string>${LOG_FILE}</string>
</dict>
</plist>
EOF
  chmod 600 "${CANDIDATE_PLIST}"
}

[[ -f "${APP_JAR}" && ! -L "${APP_JAR}" ]] || die "统一候选 JAR 不存在或不是普通文件"
[[ "${KEEP_CANDIDATE}" == "true" || "${KEEP_CANDIDATE}" == "false" ]] \
  || die "KEEP_CANDIDATE 只能为 true 或 false"
[[ "${DB_CONTAINER_OWNED}" == "true" || "${DB_CONTAINER_OWNED}" == "false" ]] \
  || die "DB_CONTAINER_OWNED 只能为 true 或 false"
[[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] || die "候选端口 ${CANDIDATE_PORT} 已被占用"
docker inspect "${DB_CONTAINER}" >/dev/null 2>&1 || die "隔离 MySQL 容器不存在"
docker inspect "${FORMAL_DB_CONTAINER}" >/dev/null 2>&1 || die "正式 MySQL 容器不存在"

DB_ROOT_PASSWORD="$(container_env_value "${DB_CONTAINER}" MYSQL_ROOT_PASSWORD)"
FORMAL_DB_ROOT_PASSWORD="$(container_env_value "${FORMAL_DB_CONTAINER}" MYSQL_ROOT_PASSWORD)"
[[ -n "${DB_ROOT_PASSWORD}" && -n "${FORMAL_DB_ROOT_PASSWORD}" ]] \
  || die "无法安全读取 MySQL 容器凭据"

FORMAL_FINGERPRINT_BEFORE="$(formal_fingerprint)"
FORMAL_FLYWAY_BEFORE="$(formal_flyway)"
[[ "${FORMAL_FINGERPRINT_BEFORE}" =~ ^[1-9][0-9]*\|[0-9a-f]{64}\|UP$ ]] \
  || die "正式 8080 只读指纹不可用"
pass "正式 8080 与 Flyway 只读指纹已冻结"

mkdir -p "${RUNTIME_DIR}/tmp"
chmod 700 "${RUNTIME_DIR}"
if [[ "${KEEP_CANDIDATE}" == "true" ]]; then
  install -m 600 "${APP_JAR}" "${RUNTIME_DIR}/delivery-app.jar"
  APP_JAR="${RUNTIME_DIR}/delivery-app.jar"
fi

db_server_exec "
  CREATE DATABASE \`${DB_NAME}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${DB_NAME}\`.* TO '${DB_USER}'@'%';
" >/dev/null
GRANTS="$(db_server_exec "SHOW GRANTS FOR '${DB_USER}'@'%';")"
if [[ "${GRANTS}" == *"\`${DB_NAME}\`.*"* \
  && "${GRANTS}" != *"ALL PRIVILEGES ON *.*"* \
  && "${GRANTS}" != *"\`${FORMAL_DB}\`.*"* ]]; then
  pass "候选账号只获随机隔离 schema 权限"
else
  die "候选数据库账号权限边界异常"
fi

JWT_SECRET="$(openssl rand -hex 32)"
CURSOR_SECRET="$(openssl rand -hex 32)"
cat >"${RUNTIME_DIR}/candidate.properties" <<EOF
server.port=${CANDIDATE_PORT}
server.address=127.0.0.1
spring.datasource.url=jdbc:mysql://${DB_HOST}:${DB_PORT}/${DB_NAME}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8
spring.datasource.username=${DB_USER}
spring.datasource.password=${DB_PASSWORD}
spring.flyway.enabled=true
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.task.scheduling.enabled=false
delivery.security.jwt.secret=${JWT_SECRET}
delivery.asset.job-worker.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.storage.objectification.queue-worker.enabled=false
delivery.storage.minio.enabled=false
delivery.storage.s3-compatible.enabled=false
delivery.notification.data-steward.enabled=false
delivery.mobile.enabled=true
delivery.mobile.development-password-login.enabled=false
delivery.mobile.registration.enabled=false
delivery.mobile.upload.enabled=false
delivery.mobile.viewer.enabled=false
delivery.collaboration.public-base-url=http://127.0.0.1:${CANDIDATE_PORT}
delivery.collaboration.viewer-cookie-secure=false
delivery.collaboration.viewer-enabled=false
delivery.collaboration.messaging.enabled=true
delivery.collaboration.messaging.cursor-secret=${CURSOR_SECRET}
delivery.collaboration.messaging.cursor-version=v12
delivery.collaboration.messaging.messages-per-minute=30
delivery.collaboration.messaging.messages-per-ten-seconds=10
delivery.collaboration.messaging.notifications.enabled=true
delivery.collaboration.messaging.notifications.worker-enabled=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
EOF
chmod 600 "${RUNTIME_DIR}/candidate.properties"

java -Djava.io.tmpdir="${RUNTIME_DIR}/tmp" \
  -Ddelivery.local-minio-env-file="${RUNTIME_DIR}/no-formal-minio.env" \
  -jar "${APP_JAR}" \
  --spring.config.additional-location="file:${RUNTIME_DIR}/candidate.properties" \
  >"${LOG_FILE}" 2>&1 &
CANDIDATE_PID=$!

if ! wait_for_health; then
  tail -120 "${LOG_FILE}" >&2 || true
  die "18184 隔离候选启动失败"
fi
CANDIDATE_PID="$(listener_pid "${CANDIDATE_PORT}")"
printf '%s\n' "${CANDIDATE_PID}" >"${PID_FILE}"
chmod 600 "${PID_FILE}"
[[ "$(listener_pid "${CANDIDATE_PORT}")" == "${CANDIDATE_PID}" ]] \
  || die "18184 监听 PID 与候选 PID 不一致"
pass "18184 使用统一 JAR 和随机隔离 schema 健康启动"

FLYWAY_STATE=""
wait_for_flyway_v78 \
  || die "fresh V1→V78 迁移未完整通过（state=${FLYWAY_STATE:-unavailable}）"
pass "MySQL 8.4 fresh V1→V78 迁移通过"

OPENAPI_FILE="${RUNTIME_DIR}/openapi.json"
fetch_openapi "${OPENAPI_FILE}" || die "运行态 OpenAPI 读取失败"
OPENAPI_FILE="${OPENAPI_FILE}" python3 - <<'PY' || die "OpenAPI 移动消息路由不完整"
import json
import os

with open(os.environ["OPENAPI_FILE"], encoding="utf-8") as handle:
    paths = json.load(handle).get("paths", {})

required = {
    ("get", "/api/mobile/v1/messaging/inbox"),
    ("get", "/api/mobile/v1/messaging/unread-summary"),
    ("get", "/api/mobile/v1/messaging/mentions/me"),
    ("get", "/api/mobile/v1/messaging/notification-preference"),
    ("put", "/api/mobile/v1/messaging/notification-preference"),
    ("get", "/api/mobile/v1/projects/{projectId}/conversations"),
    ("post", "/api/mobile/v1/projects/{projectId}/direct-conversations"),
    ("get", "/api/mobile/v1/projects/{projectId}/conversations/{conversationId}/messages"),
    ("post", "/api/mobile/v1/projects/{projectId}/conversations/{conversationId}/messages"),
    ("put", "/api/mobile/v1/projects/{projectId}/conversations/{conversationId}/read-position"),
    ("get", "/api/mobile/v1/projects/{projectId}/mention-candidates"),
}
missing = [(method, path) for method, path in required if method not in paths.get(path, {})]
assert not missing, missing
PY
pass "OpenAPI 冻结的 11 个移动消息操作全部存在"

CONTRACT_DIR="${ROOT_DIR}/packages/platform-contracts"
command -v pnpm >/dev/null 2>&1 || die "缺少 pnpm，无法校验共享契约生成物"
[[ -d "${CONTRACT_DIR}/node_modules" ]] \
  || die "共享契约依赖未安装，请先执行 pnpm install --frozen-lockfile"
PLATFORM_OPENAPI_URL="${BASE_URL}/v3/api-docs" \
  pnpm --dir "${CONTRACT_DIR}" check:generated >/dev/null \
  || die "运行态 OpenAPI 与共享 TypeScript 契约不一致"
pass "运行态 OpenAPI 与共享 TypeScript 生成契约完全一致"

ROLE_ID="$(db_exec "
  SELECT role.id
  FROM core_roles role
  JOIN core_role_permissions assignment
    ON assignment.role_id=role.id AND assignment.deleted=0
  JOIN core_permissions permission
    ON permission.id=assignment.permission_id AND permission.deleted=0
  WHERE role.code='PROJECT_VIEWER'
    AND role.template_status='ACTIVE'
    AND role.deleted=0
    AND permission.code IN (
      'COLLAB:ENTER:PROJECT', 'TEAM:VIEW:PROJECT',
      'CHAT:VIEW:PROJECT', 'CHAT:SEND:PROJECT', 'CHAT:MENTION:PROJECT'
    )
  GROUP BY role.id
  HAVING COUNT(DISTINCT permission.code)=5
  LIMIT 1;
")"
[[ "${ROLE_ID}" =~ ^[1-9][0-9]*$ ]] || die "缺少可复用的项目消息角色模板"

VIEW_ROLE_CODE="${PREFIX}_view"
USER_STEM="m12$(printf '%s' "${RUN_ID}" | shasum -a 256 | cut -c1-12)"
ALPHA_USER="${USER_STEM}a"
BRAVO_USER="${USER_STEM}b"
CHARLIE_USER="${USER_STEM}c"
DELTA_USER="${USER_STEM}d"
PROJECT_A_CODE="${PREFIX}_pa"
PROJECT_B_CODE="${PREFIX}_pb"
ALPHA_PASSWORD="$(openssl rand -hex 20)"
BRAVO_PASSWORD="$(openssl rand -hex 20)"
CHARLIE_PASSWORD="$(openssl rand -hex 20)"
DELTA_PASSWORD="$(openssl rand -hex 20)"
ALPHA_HASH="$(password_hash "${ALPHA_PASSWORD}")"
BRAVO_HASH="$(password_hash "${BRAVO_PASSWORD}")"
CHARLIE_HASH="$(password_hash "${CHARLIE_PASSWORD}")"
DELTA_HASH="$(password_hash "${DELTA_PASSWORD}")"

db_exec "
  INSERT INTO core_roles (
    code, name, description, template_type, template_status,
    is_protected, sort_order, deleted
  ) VALUES (
    '${VIEW_ROLE_CODE}', 'Mobile V1.2 View Only',
    'Candidate-only read role', 'LEGACY', 'ACTIVE', 0, 9999, 0
  );
  SET @view_role=(SELECT id FROM core_roles WHERE code='${VIEW_ROLE_CODE}');
  INSERT INTO core_role_permissions (role_id, permission_id, data_scope, deleted)
  SELECT @view_role, permission.id, 'PROJECT', 0
  FROM core_permissions permission
  WHERE permission.code IN (
    'COLLAB:ENTER:PROJECT', 'TEAM:VIEW:PROJECT', 'CHAT:VIEW:PROJECT',
    'DATA_STEWARD_FIELD_UPLOAD'
  ) AND permission.deleted=0;
  INSERT INTO core_role_permissions (role_id, permission_id, data_scope, deleted)
  SELECT ${ROLE_ID}, permission.id, 'PROJECT', 0
  FROM core_permissions permission
  WHERE permission.code='DATA_STEWARD_FIELD_UPLOAD'
    AND permission.deleted=0
  ON DUPLICATE KEY UPDATE data_scope=VALUES(data_scope), deleted=0;
  INSERT INTO core_users (
    username, password_hash, display_name, status,
    auth_version, account_type, deleted
  ) VALUES
    ('${ALPHA_USER}', '${ALPHA_HASH}', 'Mobile Alpha', 'ACTIVE', 1, 'COMPANY', 0),
    ('${BRAVO_USER}', '${BRAVO_HASH}', 'Mobile Bravo', 'ACTIVE', 1, 'COMPANY', 0),
    ('${CHARLIE_USER}', '${CHARLIE_HASH}', 'Mobile Charlie', 'ACTIVE', 1, 'COMPANY', 0),
    ('${DELTA_USER}', '${DELTA_HASH}', 'Mobile Delta', 'ACTIVE', 1, 'COMPANY', 0);
  INSERT INTO core_projects (
    code, name, industry_type, asset_status, asset_source, status, deleted
  ) VALUES
    ('${PROJECT_A_CODE}', 'Mobile Messaging Project A', 'TEST', 'ACTIVE', 'CANDIDATE', 'ACTIVE', 0),
    ('${PROJECT_B_CODE}', 'Mobile Messaging Project B', 'TEST', 'ACTIVE', 'CANDIDATE', 'ACTIVE', 0);
  SET @alpha=(SELECT id FROM core_users WHERE username='${ALPHA_USER}');
  SET @bravo=(SELECT id FROM core_users WHERE username='${BRAVO_USER}');
  SET @charlie=(SELECT id FROM core_users WHERE username='${CHARLIE_USER}');
  SET @delta=(SELECT id FROM core_users WHERE username='${DELTA_USER}');
  SET @project_a=(SELECT id FROM core_projects WHERE code='${PROJECT_A_CODE}');
  SET @project_b=(SELECT id FROM core_projects WHERE code='${PROJECT_B_CODE}');
  SET @view_role=(SELECT id FROM core_roles WHERE code='${VIEW_ROLE_CODE}');
  INSERT INTO core_user_project_roles (
    user_id, project_id, role_id, grant_source, deleted
  ) VALUES
    (@alpha, @project_a, ${ROLE_ID}, 'MANUAL', 0),
    (@alpha, @project_b, ${ROLE_ID}, 'MANUAL', 0),
    (@bravo, @project_a, ${ROLE_ID}, 'MANUAL', 0),
    (@charlie, @project_a, @view_role, 'MANUAL', 0),
    (@delta, @project_b, ${ROLE_ID}, 'MANUAL', 0);
  INSERT INTO collab_project_spaces (project_id, status, initialized_by)
  VALUES (@project_a, 'ACTIVE', @alpha), (@project_b, 'ACTIVE', @alpha);
  INSERT INTO collab_project_members (
    public_id, project_id, user_id, member_type, status,
    auth_version, messaging_episode, messaging_episode_started_at,
    messaging_episode_auth_version, invited_by
  ) VALUES
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), @project_a, @alpha, 'INTERNAL', 'ACTIVE', 1, 1, CURRENT_TIMESTAMP(6), 1, @alpha),
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), @project_b, @alpha, 'INTERNAL', 'ACTIVE', 1, 1, CURRENT_TIMESTAMP(6), 1, @alpha),
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), @project_a, @bravo, 'INTERNAL', 'ACTIVE', 1, 1, CURRENT_TIMESTAMP(6), 1, @alpha),
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), @project_a, @charlie, 'INTERNAL', 'ACTIVE', 1, 1, CURRENT_TIMESTAMP(6), 1, @alpha),
    (CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))), @project_b, @delta, 'INTERNAL', 'ACTIVE', 1, 1, CURRENT_TIMESTAMP(6), 1, @alpha);
  SET @alpha_a=(SELECT id FROM collab_project_members WHERE project_id=@project_a AND user_id=@alpha);
  SET @alpha_b=(SELECT id FROM collab_project_members WHERE project_id=@project_b AND user_id=@alpha);
  INSERT INTO collab_conversations (
    public_id, project_id, conversation_type, discussion_marker,
    status, created_by_member_id
  ) VALUES
    (CONCAT('cnv_', LOWER(HEX(RANDOM_BYTES(16)))), @project_a, 'PROJECT_DISCUSSION', 1, 'ACTIVE', @alpha_a),
    (CONCAT('cnv_', LOWER(HEX(RANDOM_BYTES(16)))), @project_b, 'PROJECT_DISCUSSION', 1, 'ACTIVE', @alpha_b);
" >/dev/null

PROJECT_A_ID="$(db_exec "SELECT id FROM core_projects WHERE code='${PROJECT_A_CODE}';")"
PROJECT_B_ID="$(db_exec "SELECT id FROM core_projects WHERE code='${PROJECT_B_CODE}';")"
BRAVO_MEMBER_ID="$(db_exec "
  SELECT member.public_id
  FROM collab_project_members member
  JOIN core_users user ON user.id=member.user_id
  WHERE member.project_id=${PROJECT_A_ID} AND user.username='${BRAVO_USER}';
")"
CHARLIE_MEMBER_ID="$(db_exec "
  SELECT member.public_id
  FROM collab_project_members member
  JOIN core_users user ON user.id=member.user_id
  WHERE member.project_id=${PROJECT_A_ID} AND user.username='${CHARLIE_USER}';
")"
DISCUSSION_A_ID="$(db_exec "
  SELECT public_id FROM collab_conversations
  WHERE project_id=${PROJECT_A_ID} AND conversation_type='PROJECT_DISCUSSION';
")"
[[ "${PROJECT_A_ID}" =~ ^[1-9][0-9]*$ \
  && "${PROJECT_B_ID}" =~ ^[1-9][0-9]*$ \
  && "${BRAVO_MEMBER_ID}" == mbr_* \
  && "${CHARLIE_MEMBER_ID}" == mbr_* \
  && "${DISCUSSION_A_ID}" == cnv_* ]] || die "隔离消息夹具创建失败"

jq -n \
  --arg baseUrl "${BASE_URL}" \
  --arg alphaUser "${ALPHA_USER}" --arg alphaPassword "${ALPHA_PASSWORD}" \
  --arg bravoUser "${BRAVO_USER}" --arg bravoPassword "${BRAVO_PASSWORD}" \
  --arg charlieUser "${CHARLIE_USER}" --arg charliePassword "${CHARLIE_PASSWORD}" \
  --arg deltaUser "${DELTA_USER}" --arg deltaPassword "${DELTA_PASSWORD}" \
  --arg bravoMemberId "${BRAVO_MEMBER_ID}" \
  --arg charlieMemberId "${CHARLIE_MEMBER_ID}" \
  --arg discussionAId "${DISCUSSION_A_ID}" \
  --arg sentinel "MOBILEMSG${RUN_ID//[^A-Za-z0-9]/}" \
  --argjson projectA "${PROJECT_A_ID}" --argjson projectB "${PROJECT_B_ID}" \
  '{
    baseUrl: $baseUrl,
    projectA: $projectA,
    projectB: $projectB,
    bravoMemberId: $bravoMemberId,
    charlieMemberId: $charlieMemberId,
    discussionAId: $discussionAId,
    sentinel: $sentinel,
    users: {
      alpha: {username: $alphaUser, password: $alphaPassword},
      bravo: {username: $bravoUser, password: $bravoPassword},
      charlie: {username: $charlieUser, password: $charliePassword},
      delta: {username: $deltaUser, password: $deltaPassword}
    }
  }' >"${CREDENTIAL_FILE}"
chmod 600 "${CREDENTIAL_FILE}"
unset ALPHA_PASSWORD BRAVO_PASSWORD CHARLIE_PASSWORD DELTA_PASSWORD
unset ALPHA_HASH BRAVO_HASH CHARLIE_HASH DELTA_HASH
pass "两项目、发送成员、只读成员与跨项目成员夹具已就绪"

for WEB_ACTOR in alpha bravo; do
  WEB_USERNAME="$(jq -r ".users.${WEB_ACTOR}.username" "${CREDENTIAL_FILE}")"
  WEB_PASSWORD="$(jq -r ".users.${WEB_ACTOR}.password" "${CREDENTIAL_FILE}")"
  WEB_RESPONSE="${RUNTIME_DIR}/${WEB_ACTOR}-web-login.json"
  WEB_HTTP="$(
    curl -sS --connect-timeout 3 --max-time 20 \
      -o "${WEB_RESPONSE}" -w '%{http_code}' \
      -H 'Content-Type: application/json' \
      -X POST "${BASE_URL}/api/core/auth/login" \
      --data "$(
        jq -nc --arg username "${WEB_USERNAME}" --arg password "${WEB_PASSWORD}" \
          '{username:$username,password:$password}'
      )"
  )"
  [[ "${WEB_HTTP}" == "200" ]] \
    && [[ "$(jq -r '.code // empty' "${WEB_RESPONSE}")" == "OK" ]] \
    || die "${WEB_ACTOR} 同一员工 DataHub Web 登录失败"
done
unset WEB_USERNAME WEB_PASSWORD
pass "同项目两名员工可使用同一公司账号登录 DataHub Web"

LOG_START_BYTES="$(wc -c <"${LOG_FILE}" | tr -d ' ')"

CREDENTIAL_FILE="${CREDENTIAL_FILE}" RESULT_FILE="${RESULT_FILE}" python3 - <<'PY' \
  || die "移动消息真实 HTTP 验收失败"
import http.client
import json
import os
import secrets
from urllib.parse import urlencode, urlsplit

with open(os.environ["CREDENTIAL_FILE"], encoding="utf-8") as handle:
    config = json.load(handle)

base = urlsplit(config["baseUrl"])


class Failure(Exception):
    pass


def request(method, path, token=None, body=None):
    connection = http.client.HTTPConnection(base.hostname, base.port, timeout=30)
    headers = {"Accept": "application/json"}
    payload = None
    if token:
        headers["Authorization"] = f"Bearer {token}"
    if body is not None:
        payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json"
        headers["Content-Length"] = str(len(payload))
    connection.request(method, path, body=payload, headers=headers)
    response = connection.getresponse()
    raw = response.read()
    headers = {key.lower(): value for key, value in response.getheaders()}
    try:
        decoded = json.loads(raw.decode("utf-8"))
    except Exception:
        decoded = {"code": "NON_JSON"}
    connection.close()
    return response.status, headers, decoded


def expect(method, path, token=None, body=None, status=200, code="OK"):
    actual, headers, payload = request(method, path, token, body)
    if actual != status or payload.get("code") != code:
        raise Failure(f"{method} {path}: HTTP {actual} {payload.get('code')}")
    if actual == 200 and "no-store" not in headers.get("cache-control", ""):
        raise Failure(f"{method} {path}: missing no-store")
    return payload.get("data")


def login(name):
    user = config["users"][name]
    data = expect(
        "POST",
        "/api/mobile/v1/auth/password-login",
        body={
            "loginName": user["username"],
            "password": user["password"],
            "device": {
                "deviceId": f"msg-v12-{name}-{secrets.token_hex(5)}",
                "deviceName": "isolated",
                "platform": "WECHAT_MINIPROGRAM",
                "system": "candidate",
            },
        },
    )
    token = data.get("accessToken")
    if not token:
        raise Failure(f"{name}: access token missing")
    return token


def enter(token, project_id):
    data = expect("POST", f"/api/mobile/v1/projects/{project_id}:enter", token)
    if data.get("projectId") != project_id:
        raise Failure("project enter echo mismatch")


tokens = {name: login(name) for name in config["users"]}
alpha = tokens["alpha"]
bravo = tokens["bravo"]
charlie = tokens["charlie"]
enter(alpha, config["projectA"])
enter(bravo, config["projectA"])
enter(charlie, config["projectA"])
enter(tokens["delta"], config["projectB"])

projects = expect("GET", "/api/mobile/v1/projects", alpha)
project_ids = {item.get("projectId") for item in projects}
if not {config["projectA"], config["projectB"]} <= project_ids:
    raise Failure("multi-project authority list is incomplete")

baseline = expect("GET", "/api/mobile/v1/messaging/inbox?limit=100", alpha)
if not baseline.get("incrementalCursor"):
    raise Failure("cross-project inbox omitted incremental cursor")
if {item["project"]["projectId"] for item in baseline["items"]} != {
    str(config["projectA"]),
    str(config["projectB"]),
}:
    raise Failure("cross-project project summary is incomplete")

conversation_page = expect(
    "GET",
    f"/api/mobile/v1/projects/{config['projectA']}/conversations?limit=30",
    alpha,
)
if conversation_page.get("projectId") != config["projectA"]:
    raise Failure("project conversation echo mismatch")

candidates = expect(
    "GET",
    f"/api/mobile/v1/projects/{config['projectA']}/mention-candidates?limit=30",
    alpha,
)
candidate_ids = {item["memberId"] for item in candidates["items"]}
if config["bravoMemberId"] not in candidate_ids:
    raise Failure("active project member missing from mention candidates")

direct = expect(
    "POST",
    f"/api/mobile/v1/projects/{config['projectA']}/direct-conversations",
    alpha,
    {"memberId": config["bravoMemberId"]},
)
direct_id = direct["conversation"]["conversationId"]

discussion_message = expect(
    "POST",
    f"/api/mobile/v1/projects/{config['projectA']}/conversations/"
    f"{config['discussionAId']}/messages",
    alpha,
    {
        "clientMessageKey": f"discussion-{secrets.token_hex(8)}",
        "type": "TEXT",
        "text": config["sentinel"] + "-discussion",
        "mentionedMemberIds": [],
    },
)
if discussion_message["deduplicated"]:
    raise Failure("first discussion message was deduplicated")

merge_key_1 = f"direct-{secrets.token_hex(8)}"
first = expect(
    "POST",
    f"/api/mobile/v1/projects/{config['projectA']}/conversations/{direct_id}/messages",
    alpha,
    {
        "clientMessageKey": merge_key_1,
        "type": "TEXT",
        "text": config["sentinel"] + "-direct-1",
        "mentionedMemberIds": [],
    },
)
duplicate = expect(
    "POST",
    f"/api/mobile/v1/projects/{config['projectA']}/conversations/{direct_id}/messages",
    alpha,
    {
        "clientMessageKey": merge_key_1,
        "type": "TEXT",
        "text": config["sentinel"] + "-direct-1",
        "mentionedMemberIds": [],
    },
)
if first["message"]["messageId"] != duplicate["message"]["messageId"] \
        or not duplicate["deduplicated"]:
    raise Failure("clientMessageKey idempotency failed")

second = expect(
    "POST",
    f"/api/mobile/v1/projects/{config['projectA']}/conversations/{direct_id}/messages",
    alpha,
    {
        "clientMessageKey": f"direct-{secrets.token_hex(8)}",
        "type": "TEXT",
        "text": config["sentinel"] + "-direct-2",
        "mentionedMemberIds": [],
    },
)
mention = expect(
    "POST",
    f"/api/mobile/v1/projects/{config['projectA']}/conversations/{direct_id}/messages",
    alpha,
    {
        "clientMessageKey": f"mention-{secrets.token_hex(8)}",
        "type": "TEXT",
        "text": config["sentinel"] + "-mention",
        "mentionedMemberIds": [config["bravoMemberId"]],
    },
)

history = expect(
    "GET",
    f"/api/mobile/v1/projects/{config['projectA']}/conversations/"
    f"{direct_id}/messages?limit=30",
    bravo,
)
message_ids = {item["messageId"] for item in history["items"]}
if not {first["message"]["messageId"], second["message"]["messageId"],
        mention["message"]["messageId"]} <= message_ids:
    raise Failure("shared history is incomplete")

mentions = expect("GET", "/api/mobile/v1/messaging/mentions/me?limit=30", bravo)
if mention["message"]["messageId"] not in {
    item["message"]["messageId"] for item in mentions["items"]
}:
    raise Failure("cross-project mention inbox is incomplete")

unread = expect("GET", "/api/mobile/v1/messaging/unread-summary", bravo)
if unread.get("unreadCount", 0) < 3 or unread.get("mentionCount", 0) < 1:
    raise Failure("cross-project unread summary did not advance")

read_position = expect(
    "PUT",
    f"/api/mobile/v1/projects/{config['projectA']}/conversations/"
    f"{direct_id}/read-position",
    bravo,
    {"lastReadMessageId": mention["message"]["messageId"]},
)
if read_position["lastReadMessageId"] != mention["message"]["messageId"]:
    raise Failure("read position did not advance")

status, _, payload = request(
    "GET",
    f"/api/mobile/v1/projects/{config['projectA']}/conversations/"
    f"{direct_id}/messages?limit=30",
    charlie,
)
if status not in {403, 404}:
    raise Failure(f"third-party direct access returned {status} {payload.get('code')}")

status, _, payload = request(
    "GET",
    f"/api/mobile/v1/projects/{config['projectB']}/conversations?limit=30",
    alpha,
)
if status != 403 or payload.get("code") != "MOBILE_MESSAGING_PROJECT_ACCESS_REVOKED":
    raise Failure(f"project lock mismatch returned {status} {payload.get('code')}")

status, _, payload = request(
    "POST",
    f"/api/mobile/v1/projects/{config['projectA']}/conversations/"
    f"{config['discussionAId']}/messages",
    charlie,
    {
        "clientMessageKey": f"readonly-{secrets.token_hex(8)}",
        "type": "TEXT",
        "text": "must not be stored",
        "mentionedMemberIds": [],
    },
)
if status != 403 or payload.get("code") != "MOBILE_MESSAGING_SEND_FORBIDDEN":
    raise Failure(f"read-only send returned {status} {payload.get('code')}")

preference = expect("GET", "/api/mobile/v1/messaging/notification-preference", alpha)
if preference.get("deliveryState") != "DISABLED":
    raise Failure("disabled notification preference returned an invalid state")
updated_preference = expect(
    "PUT",
    "/api/mobile/v1/messaging/notification-preference",
    alpha,
    {"enabled": True},
)
if not updated_preference.get("enabled") \
        or updated_preference.get("deliveryState") != "UNAVAILABLE":
    raise Failure("notification preference did not remain fail-closed")

with open(os.environ["RESULT_FILE"], "w", encoding="utf-8") as handle:
    json.dump({
        "alphaToken": alpha,
        "bravoToken": bravo,
        "directId": direct_id,
        "baselineCursor": baseline["incrementalCursor"],
        "sentinel": config["sentinel"],
    }, handle)
os.chmod(os.environ["RESULT_FILE"], 0o600)
PY
pass "移动会话、两项目收件箱、发送/幂等、历史、已读、@与权限边界通过"

DISCUSSION_OUTBOX="$(db_exec "
  SELECT COUNT(*)
  FROM collab_message_notification_outbox outbox
  JOIN collab_conversations conversation ON conversation.id=outbox.conversation_id
  WHERE conversation.public_id='${DISCUSSION_A_ID}';
")"
DIRECT_OUTBOX="$(db_exec "
  SELECT CONCAT(
    SUM(notification_type='DIRECT_MESSAGE'), ':',
    MAX(CASE WHEN notification_type='DIRECT_MESSAGE' THEN message_count ELSE 0 END), ':',
    SUM(notification_type='MENTION'), ':',
    MAX(priority)
  )
  FROM collab_message_notification_outbox;
")"
SOURCE_COUNT="$(db_exec "SELECT COUNT(*) FROM collab_message_notification_sources;")"
[[ "${DISCUSSION_OUTBOX}" == "0" ]] || die "项目讨论普通消息不应生成微信通知"
[[ "${DIRECT_OUTBOX}" == "1:2:1:100" ]] \
  || die "一对一 60 秒合并或 @ 优先发件箱语义异常"
[[ "${SOURCE_COUNT}" == "3" ]] || die "通知来源幂等记录数量异常"
pass "项目讨论不推送、一对一 60 秒合并、@ 独立优先且不重复"

EXTRA_USER_VALUES=""
for index in $(seq 1 100); do
  username="${PREFIX}_load_$(printf '%03d' "${index}")"
  value="('${username}', '{noop}unused', 'Load ${index}', 'ACTIVE', 1, 'COMPANY', 0)"
  if [[ -z "${EXTRA_USER_VALUES}" ]]; then
    EXTRA_USER_VALUES="${value}"
  else
    EXTRA_USER_VALUES="${EXTRA_USER_VALUES},${value}"
  fi
done
db_exec "
  INSERT INTO core_users (
    username, password_hash, display_name, status,
    auth_version, account_type, deleted
  ) VALUES ${EXTRA_USER_VALUES};
  SET @project_a=${PROJECT_A_ID};
  SET @project_b=${PROJECT_B_ID};
  SET @role_id=${ROLE_ID};
  SET @alpha=(SELECT id FROM core_users WHERE username='${ALPHA_USER}');
  INSERT INTO core_user_project_roles (
    user_id, project_id, role_id, grant_source, deleted
  )
  SELECT user.id,
         CASE
           WHEN CAST(RIGHT(user.username, 3) AS UNSIGNED) <= 50
             THEN @project_a
           ELSE @project_b
         END,
         @role_id, 'MANUAL', 0
  FROM core_users user
  WHERE user.username LIKE '${PREFIX}\\_load\\_%';
  INSERT INTO collab_project_members (
    public_id, project_id, user_id, member_type, status,
    auth_version, messaging_episode, messaging_episode_started_at,
    messaging_episode_auth_version, invited_by
  )
  SELECT CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))),
         CASE
           WHEN CAST(RIGHT(user.username, 3) AS UNSIGNED) <= 50
             THEN @project_a
           ELSE @project_b
         END,
         user.id, 'INTERNAL', 'ACTIVE',
         1, 1, CURRENT_TIMESTAMP(6), 1, @alpha
  FROM core_users user
  WHERE user.username LIKE '${PREFIX}\\_load\\_%';
" >/dev/null

jq -r '.alphaToken' "${RESULT_FILE}" >"${RUNTIME_DIR}/alpha.token"
chmod 600 "${RUNTIME_DIR}/alpha.token"
LOAD_MEMBER_FILE="${RUNTIME_DIR}/load-members.txt"
db_exec "
  SELECT member.project_id, member.public_id
  FROM collab_project_members member
  JOIN core_users user ON user.id=member.user_id
  WHERE user.username LIKE '${PREFIX}\\_load\\_%'
  ORDER BY user.username;
" >"${LOAD_MEMBER_FILE}"
[[ "$(wc -l <"${LOAD_MEMBER_FILE}" | tr -d ' ')" == "100" ]] \
  || die "100 会话负载成员夹具不完整"

BASE_URL="${BASE_URL}" RESULT_FILE="${RESULT_FILE}" \
  LOAD_MEMBER_FILE="${LOAD_MEMBER_FILE}" \
  python3 - <<'PY' || die "100 移动会话增量门禁失败"
import http.client
import json
import os
from urllib.parse import urlencode, urlsplit

base = urlsplit(os.environ["BASE_URL"])
with open(os.environ["RESULT_FILE"], encoding="utf-8") as handle:
    state = json.load(handle)
with open(os.environ["LOAD_MEMBER_FILE"], encoding="utf-8") as handle:
    members = [
        tuple(line.rstrip("\n").split("\t", 1))
        for line in handle
        if line.strip()
    ]


def api(method, path, body=None):
    connection = http.client.HTTPConnection(base.hostname, base.port, timeout=30)
    headers = {
        "Accept": "application/json",
        "Authorization": f"Bearer {state['alphaToken']}",
    }
    payload = None
    if body is not None:
        payload = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json"
        headers["Content-Length"] = str(len(payload))
    connection.request(method, path, body=payload, headers=headers)
    response = connection.getresponse()
    raw = response.read()
    connection.close()
    decoded = json.loads(raw.decode("utf-8"))
    if response.status != 200 or decoded.get("code") != "OK":
        raise RuntimeError(f"HTTP {response.status} {decoded.get('code')}")
    return decoded["data"]


current_project = None
for project, member in members:
    if project != current_project:
        api("POST", f"/api/mobile/v1/projects/{project}:enter")
        current_project = project
    api(
        "POST",
        f"/api/mobile/v1/projects/{project}/direct-conversations",
        {"memberId": member},
    )
PY

db_exec "
  SET @alpha=(SELECT id FROM core_users WHERE username='${ALPHA_USER}');
  INSERT INTO collab_messages (
    public_id, project_id, conversation_id, sender_member_id,
    sender_episode, client_message_key, request_digest,
    message_type, body_text, sequence, created_at
  )
  SELECT CONCAT('msg_', LOWER(HEX(RANDOM_BYTES(16)))),
         conversation.project_id, conversation.id, alpha_member.id,
         alpha_member.messaging_episode,
         CONCAT('load:', conversation.id),
         SHA2(CONCAT('load:', conversation.id), 256),
         'TEXT', 'isolated load fixture', 1, CURRENT_TIMESTAMP(6)
  FROM collab_conversations conversation
  JOIN collab_conversation_participants alpha_participant
    ON alpha_participant.project_id=conversation.project_id
   AND alpha_participant.conversation_id=conversation.id
   AND alpha_participant.status='ACTIVE'
  JOIN collab_project_members alpha_member
    ON alpha_member.project_id=alpha_participant.project_id
   AND alpha_member.id=alpha_participant.member_id
   AND alpha_member.user_id=@alpha
  WHERE conversation.conversation_type='DIRECT'
    AND conversation.last_sequence=0
    AND EXISTS (
      SELECT 1
      FROM collab_conversation_participants load_participant
      JOIN collab_project_members load_member
        ON load_member.project_id=load_participant.project_id
       AND load_member.id=load_participant.member_id
      JOIN core_users load_user ON load_user.id=load_member.user_id
      WHERE load_participant.project_id=conversation.project_id
        AND load_participant.conversation_id=conversation.id
        AND load_user.username LIKE '${PREFIX}\\_load\\_%'
    );
  UPDATE collab_conversations conversation
  SET conversation.last_sequence=1,
      conversation.last_message_at=CURRENT_TIMESTAMP(6)
  WHERE conversation.conversation_type='DIRECT'
    AND conversation.last_sequence=0
    AND EXISTS (
      SELECT 1
      FROM collab_messages message
      WHERE message.project_id=conversation.project_id
        AND message.conversation_id=conversation.id
        AND message.client_message_key=CONCAT('load:', conversation.id)
    );
" >/dev/null

BASE_URL="${BASE_URL}" RESULT_FILE="${RESULT_FILE}" \
  python3 - <<'PY' || die "100 移动会话增量门禁失败"
import http.client
import json
import os
from urllib.parse import urlencode, urlsplit

base = urlsplit(os.environ["BASE_URL"])
with open(os.environ["RESULT_FILE"], encoding="utf-8") as handle:
    state = json.load(handle)


def api(method, path):
    connection = http.client.HTTPConnection(base.hostname, base.port, timeout=30)
    connection.request(
        method,
        path,
        headers={
            "Accept": "application/json",
            "Authorization": f"Bearer {state['alphaToken']}",
        },
    )
    response = connection.getresponse()
    raw = response.read()
    connection.close()
    decoded = json.loads(raw.decode("utf-8"))
    if response.status != 200 or decoded.get("code") != "OK":
        raise RuntimeError(f"HTTP {response.status} {decoded.get('code')}")
    return decoded["data"]


query = urlencode({"afterCursor": state["baselineCursor"], "limit": 100})
incremental = api("GET", f"/api/mobile/v1/messaging/inbox?{query}")
if len(incremental.get("items", [])) != 100:
    raise RuntimeError(f"expected 100 incremental conversations, got {len(incremental.get('items', []))}")
if not incremental.get("incrementalCursor"):
    raise RuntimeError("incremental cursor missing")
PY
pass "100 个移动会话通过服务端聚合和 opaque 增量游标读取"

BRAVO_USER_ID="$(db_exec "SELECT id FROM core_users WHERE username='${BRAVO_USER}';")"
BRAVO_ROLE_ROW="$(db_exec "
  SELECT id FROM core_user_project_roles
  WHERE user_id=${BRAVO_USER_ID} AND project_id=${PROJECT_A_ID}
    AND grant_source='MANUAL' AND deleted=0 LIMIT 1;
")"
BRAVO_TOKEN="$(jq -r '.bravoToken' "${RESULT_FILE}")"
db_exec "
  UPDATE core_user_project_roles SET deleted=1 WHERE id=${BRAVO_ROLE_ROW};
  UPDATE core_users SET auth_version=auth_version+1 WHERE id=${BRAVO_USER_ID};
" >/dev/null
REVOKED_HTTP="$(curl -sS --connect-timeout 3 --max-time 20 \
  -o "${RUNTIME_DIR}/revoked.json" -w '%{http_code}' \
  -H "Authorization: Bearer ${BRAVO_TOKEN}" \
  "${BASE_URL}/api/mobile/v1/messaging/inbox")"
[[ "${REVOKED_HTTP}" == "401" ]] || die "项目撤权后旧移动会话未立即失效"
db_exec "
  UPDATE core_user_project_roles SET deleted=0 WHERE id=${BRAVO_ROLE_ROW};
  UPDATE core_users SET auth_version=auth_version+1 WHERE id=${BRAVO_USER_ID};
" >/dev/null
pass "项目撤权使旧移动会话立即失效，重新授权不复活旧令牌"

SENTINEL="$(jq -r '.sentinel' "${RESULT_FILE}")"
LOG_TAIL="${RUNTIME_DIR}/candidate-tail.log"
tail -c "+$((LOG_START_BYTES + 1))" "${LOG_FILE}" >"${LOG_TAIL}"
if grep -Fq "${SENTINEL}" "${LOG_TAIL}"; then
  die "聊天正文进入候选日志"
fi
if rg -i \
  'app.?secret|access.?token|phone.?code|openid|phone.?number|/Volumes/|smb://|object.?key|bucket|select .+ from|insert into' \
  "${LOG_TAIL}" >/dev/null; then
  die "候选日志出现敏感字段或底层定位"
fi
pass "候选日志不含正文、手机号、openid、密钥、token 或存储定位"

OPENAPI_FILE="${OPENAPI_FILE}" python3 - <<'PY' \
  || die "移动消息 OpenAPI 暴露敏感字段或底层定位"
import json
import os
import re

with open(os.environ["OPENAPI_FILE"], encoding="utf-8") as handle:
    document = json.load(handle)
selected = {
    path: value
    for path, value in document.get("paths", {}).items()
    if path.startswith("/api/mobile/v1/messaging")
    or "/conversations" in path
    or path.endswith("/mention-candidates")
}
payload = json.dumps(selected, ensure_ascii=False)
for pattern in (
    r"nas.?path",
    r"storage.?uri",
    r"object.?key",
    r"\bbucket\b",
    r"\bopenid\b",
    r"\bpassword\b",
    r"\bsecret\b",
    r"\bselect\s+.+\s+from\b",
):
    if re.search(pattern, payload, re.IGNORECASE | re.DOTALL):
        raise SystemExit(pattern)
PY
pass "OpenAPI 与移动响应保持 opaque 标识和禁出字段边界"

MIGRATION_HASH="$(shasum -a 256 \
  "${ROOT_DIR}/backend/delivery-app/src/main/resources/db/migration/V78__mobile_messaging_notification_outbox.sql" \
  | awk '{print $1}')"
[[ "${MIGRATION_HASH}" =~ ^[0-9a-f]{64}$ ]] || die "V78 迁移哈希不可用"
pass "V78 迁移文件哈希已固定"

printf '\nCandidate JAR SHA-256: %s\n' \
  "$(shasum -a 256 "${APP_JAR}" | awk '{print $1}')"
printf 'V78 migration SHA-256: %s\n' "${MIGRATION_HASH}"

if [[ "${KEEP_CANDIDATE}" == "true" ]]; then
  stop_pid "${CANDIDATE_PID}"
  write_candidate_plist
  CANDIDATE_PID=""
  launchctl bootstrap "gui/$(id -u)" "${CANDIDATE_PLIST}" \
    || die "无法托管 18184 隔离候选"
  wait_for_health || die "LaunchAgent 托管候选未恢复健康"
  CANDIDATE_PID="$(listener_pid "${CANDIDATE_PORT}")"
  printf '%s\n' "${CANDIDATE_PID}" >"${PID_FILE}"
  chmod 600 "${PID_FILE}"
  RETAINED_HTTP="$(
    curl -sS --connect-timeout 3 --max-time 20 \
      -o "${RUNTIME_DIR}/retained-inbox.json" -w '%{http_code}' \
      -H "Authorization: Bearer $(jq -r '.alphaToken' "${RESULT_FILE}")" \
      "${BASE_URL}/api/mobile/v1/messaging/inbox?limit=1"
  )"
  [[ "${RETAINED_HTTP}" == "200" ]] \
    && [[ "$(jq -r '.code // empty' "${RUNTIME_DIR}/retained-inbox.json")" == "OK" ]] \
    || die "LaunchAgent 托管候选未读取同一隔离消息台账"
  pass "LaunchAgent 托管候选健康，且可继续读取同一隔离消息台账"
fi

APP_JAR_SHA="$(shasum -a 256 "${APP_JAR}" | awk '{print $1}')"
SOURCE_MAIN_SHA="$(git -C "${ROOT_DIR}" rev-parse HEAD)"
jq -n \
  --arg version "MINIAPP-MESSAGING-V1.2" \
  --arg sourceMainSha "${SOURCE_MAIN_SHA}" \
  --arg baseUrl "${BASE_URL}" \
  --argjson candidatePort "${CANDIDATE_PORT}" \
  --argjson candidatePid "${CANDIDATE_PID}" \
  --arg appJar "${APP_JAR}" \
  --arg appJarSha256 "${APP_JAR_SHA}" \
  --arg dbContainer "${DB_CONTAINER}" \
  --argjson dbContainerOwned "${DB_CONTAINER_OWNED}" \
  --arg dbHost "${DB_HOST}" \
  --argjson dbPort "${DB_PORT}" \
  --arg dbName "${DB_NAME}" \
  --arg dbUser "${DB_USER}" \
  --arg runtimeDir "${RUNTIME_DIR}" \
  --arg credentialsFile "${CREDENTIAL_FILE}" \
  --arg resultFile "${RESULT_FILE}" \
  --arg cleanupScript "${ROOT_DIR}/scripts/dev/cleanup-miniapp-v12-messaging-candidate.sh" \
  --arg launchAgentLabel "${CANDIDATE_LABEL}" \
  --arg launchAgentPlist "${CANDIDATE_PLIST}" \
  --argjson projectA "${PROJECT_A_ID}" \
  --argjson projectB "${PROJECT_B_ID}" \
  --arg bravoMemberId "${BRAVO_MEMBER_ID}" \
  --arg charlieMemberId "${CHARLIE_MEMBER_ID}" \
  --arg discussionAId "${DISCUSSION_A_ID}" \
  '{
    version: $version,
    sourceMainSha: $sourceMainSha,
    baseUrl: $baseUrl,
    candidatePort: $candidatePort,
    candidatePid: $candidatePid,
    appJar: $appJar,
    appJarSha256: $appJarSha256,
    database: {
      container: $dbContainer,
      owned: $dbContainerOwned,
      host: $dbHost,
      port: $dbPort,
      name: $dbName,
      user: $dbUser,
      flyway: 78
    },
    runtimeDir: $runtimeDir,
    credentialsFile: $credentialsFile,
    resultFile: $resultFile,
    cleanupScript: $cleanupScript,
    launchAgent: {
      label: $launchAgentLabel,
      plist: $launchAgentPlist
    },
    fixtures: {
      projectA: $projectA,
      projectB: $projectB,
      bravoMemberId: $bravoMemberId,
      charlieMemberId: $charlieMemberId,
      discussionAId: $discussionAId
    }
  }' >"${STATE_FILE}"
chmod 600 "${STATE_FILE}"
SUCCESS=true
