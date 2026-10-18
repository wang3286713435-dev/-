#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
FORMAL_DB_CONTAINER="${FORMAL_DB_CONTAINER:-delivery-mysql}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
ISOLATED_DB_CONTAINER="${ISOLATED_DB_CONTAINER:-delivery-mysql-collab-g1c-20260717}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
RUN_REAL_SOURCE_READ="${RUN_REAL_SOURCE_READ:-0}"
RUN_ISOLATED_CANDIDATE="${RUN_ISOLATED_CANDIDATE:-0}"
APP_JAR="${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar"

PASS=0
FAIL=0
CANDIDATE_PID=""
CANDIDATE_DB=""
CANDIDATE_USER=""
CANDIDATE_PASSWORD=""
TMP_DIR=""
FORMAL_PID=""
FORMAL_JAR=""
FORMAL_JAR_SHA=""
FORMAL_FLYWAY=""
FORMAL_MINIO_CONFIG_SHA=""

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

container_password() {
  docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$1" \
    | sed -n 's/^MYSQL_ROOT_PASSWORD=//p' | head -1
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

formal_mysql_exec() {
  local password="$1"
  local sql="$2"
  docker exec -e MYSQL_PWD="${password}" "${FORMAL_DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B "${FORMAL_DB}" -e "${sql}"
}

isolated_mysql_server_exec() {
  local password="$1"
  local sql="$2"
  docker exec -e MYSQL_PWD="${password}" "${ISOLATED_DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B -e "${sql}"
}

stop_candidate() {
  if [[ -n "${CANDIDATE_PID}" ]] && kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
    kill "${CANDIDATE_PID}" >/dev/null 2>&1 || true
    for _ in {1..40}; do
      kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1 || return 0
      sleep 0.25
    done
    kill -9 "${CANDIDATE_PID}" >/dev/null 2>&1 || true
  fi
}

cleanup() {
  local exit_code=$?
  trap - EXIT INT TERM
  stop_candidate
  if [[ -n "${CANDIDATE_DB}" && -n "${CANDIDATE_USER}" ]]; then
    local isolated_password
    isolated_password="$(container_password "${ISOLATED_DB_CONTAINER}")"
    isolated_mysql_server_exec "${isolated_password}" "
      DROP DATABASE IF EXISTS \`${CANDIDATE_DB}\`;
      DROP USER IF EXISTS '${CANDIDATE_USER}'@'%';
    " >/dev/null 2>&1 || true
  fi
  [[ -z "${TMP_DIR}" || ! -d "${TMP_DIR}" ]] || rm -rf "${TMP_DIR}"

  local current_pid current_jar current_sha formal_password current_flyway current_minio
  current_pid="$(listener_pid 8080)"
  current_jar="$(process_jar "${current_pid}" 2>/dev/null || true)"
  current_sha=""
  [[ -z "${current_jar}" || ! -f "${current_jar}" ]] \
    || current_sha="$(shasum -a 256 "${current_jar}" | awk '{print $1}')"
  formal_password="$(container_password "${FORMAL_DB_CONTAINER}")"
  current_flyway="$(formal_mysql_exec "${formal_password}" \
    "SELECT COALESCE(MAX(CAST(version AS UNSIGNED)),0) FROM flyway_schema_history WHERE success=1;")"
  current_minio="$(shasum -a 256 \
    "${HOME}/.zhuoyu-delivery/application-nas-minio.properties" \
    "${HOME}/.zhuoyu-delivery/nas-minio.env" | shasum -a 256 | awk '{print $1}')"

  if [[ "${current_pid}" == "${FORMAL_PID}" \
    && "${current_jar}" == "${FORMAL_JAR}" \
    && "${current_sha}" == "${FORMAL_JAR_SHA}" ]]; then
    pass "正式 8080 PID、JAR 与 SHA-256 未变化"
  else
    fail "正式 8080 运行指纹发生变化"
    exit_code=1
  fi
  if [[ "${current_flyway}" == "${FORMAL_FLYWAY}" ]]; then
    pass "正式数据库 Flyway 未变化"
  else
    fail "正式数据库 Flyway 发生变化"
    exit_code=1
  fi
  if [[ "${current_minio}" == "${FORMAL_MINIO_CONFIG_SHA}" ]]; then
    pass "正式 MinIO 配置指纹未变化"
  else
    fail "正式 MinIO 配置指纹发生变化"
    exit_code=1
  fi
  if [[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]]; then
    pass "候选端口已清理"
  else
    fail "候选端口清理不完整"
    exit_code=1
  fi

  printf '\nBIM-LW objectification read port: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  exit "${exit_code}"
}
trap cleanup EXIT INT TERM

printf 'BIM-LW objectification read port gate\n'
cd "${ROOT_DIR}"

FORMAL_PID="$(listener_pid 8080)"
FORMAL_JAR="$(process_jar "${FORMAL_PID}" 2>/dev/null || true)"
if [[ -z "${FORMAL_PID}" || -z "${FORMAL_JAR}" || ! -f "${FORMAL_JAR}" ]]; then
  fail "无法取得正式 8080 指纹"
  exit 1
fi
FORMAL_JAR_SHA="$(shasum -a 256 "${FORMAL_JAR}" | awk '{print $1}')"
FORMAL_DB_PASSWORD="$(container_password "${FORMAL_DB_CONTAINER}")"
FORMAL_FLYWAY="$(formal_mysql_exec "${FORMAL_DB_PASSWORD}" \
  "SELECT COALESCE(MAX(CAST(version AS UNSIGNED)),0) FROM flyway_schema_history WHERE success=1;")"
FORMAL_MINIO_CONFIG_SHA="$(shasum -a 256 \
  "${HOME}/.zhuoyu-delivery/application-nas-minio.properties" \
  "${HOME}/.zhuoyu-delivery/nas-minio.env" | shasum -a 256 | awk '{print $1}')"
pass "正式服务只读指纹已记录"

./backend/mvnw -f backend/pom.xml -pl delivery-data-steward -am \
  -Dtest=ObjectificationReadPortTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
pass "精确对象版本、MinIO Range 下推及零写入单元门禁通过"

if [[ "${RUN_REAL_SOURCE_READ}" == "1" ]]; then
  set -a
  source "${HOME}/.zhuoyu-delivery/nas-minio.env"
  set +a

  RVT_FIXTURES="$(formal_mysql_exec "${FORMAL_DB_PASSWORD}" "
    SELECT CONCAT(
      file.project_id, ':', file.id, ':', revision.id, ':', source_binding.id, ':',
      object_version.id, ':', storage_object.id, ':',
      storage_object.object_version, ':',
      REPLACE(LOWER(revision.checksum), 'sha256:', ''), ':',
      revision.size_bytes, ':', LOWER(revision.mime_type), ':RVT')
    FROM data_file_resources file
    JOIN data_file_revisions revision
      ON revision.project_id=file.project_id
     AND revision.file_id=file.id
     AND revision.id=file.current_revision_id
     AND revision.status='READY'
    JOIN data_file_revision_objects source_binding
      ON source_binding.project_id=file.project_id
     AND source_binding.file_id=file.id
     AND source_binding.revision_id=revision.id
     AND source_binding.current_read=1
     AND source_binding.retired_at IS NULL
    JOIN data_file_object_versions object_version
      ON object_version.file_id=file.id
     AND object_version.id=source_binding.object_version_id
     AND object_version.active=1
     AND object_version.deleted=0
     AND object_version.storage_state='OBJECT_STORED'
    JOIN data_storage_objects storage_object
      ON storage_object.id=object_version.storage_object_id
     AND storage_object.deleted=0
     AND storage_object.storage_state='OBJECT_STORED'
     AND storage_object.provider='MINIO'
    WHERE file.deleted=0
      AND file.delete_token=0
      AND file.logical_quarantine_record_id IS NULL
      AND file.source_state='SOURCE_ACTIVE'
      AND LOWER(SUBSTRING_INDEX(file.original_name,'.',-1))='rvt'
      AND storage_object.object_version IS NOT NULL
      AND CHAR_LENGTH(TRIM(storage_object.object_version)) BETWEEN 1 AND 128
      AND storage_object.object_version NOT LIKE '%:%'
      AND LENGTH(REPLACE(LOWER(revision.checksum), 'sha256:', ''))=64
      AND REPLACE(LOWER(revision.checksum), 'sha256:', '')
          =REPLACE(LOWER(object_version.checksum), 'sha256:', '')
      AND REPLACE(LOWER(revision.checksum), 'sha256:', '')
          =REPLACE(LOWER(storage_object.checksum), 'sha256:', '')
      AND revision.size_bytes=object_version.size_bytes
      AND revision.size_bytes=storage_object.size_bytes
      AND revision.size_bytes>0
      AND revision.mime_type IS NOT NULL
      AND CHAR_LENGTH(TRIM(revision.mime_type))>2
    ORDER BY (file.id IN (3846,1237)) DESC, file.project_id, file.id
    LIMIT 2;
  ")"
  IFC_FIXTURES="$(formal_mysql_exec "${FORMAL_DB_PASSWORD}" "
    SELECT CONCAT(
      file.project_id, ':', file.id, ':', revision.id, ':', source_binding.id, ':',
      object_version.id, ':', storage_object.id, ':',
      storage_object.object_version, ':',
      REPLACE(LOWER(revision.checksum), 'sha256:', ''), ':',
      revision.size_bytes, ':', LOWER(revision.mime_type), ':IFC')
    FROM data_file_resources file
    JOIN data_file_revisions revision
      ON revision.project_id=file.project_id
     AND revision.file_id=file.id
     AND revision.id=file.current_revision_id
     AND revision.status='READY'
    JOIN data_file_revision_objects source_binding
      ON source_binding.project_id=file.project_id
     AND source_binding.file_id=file.id
     AND source_binding.revision_id=revision.id
     AND source_binding.current_read=1
     AND source_binding.retired_at IS NULL
    JOIN data_file_object_versions object_version
      ON object_version.file_id=file.id
     AND object_version.id=source_binding.object_version_id
     AND object_version.active=1
     AND object_version.deleted=0
     AND object_version.storage_state='OBJECT_STORED'
    JOIN data_storage_objects storage_object
      ON storage_object.id=object_version.storage_object_id
     AND storage_object.deleted=0
     AND storage_object.storage_state='OBJECT_STORED'
     AND storage_object.provider='MINIO'
    WHERE file.deleted=0
      AND file.delete_token=0
      AND file.logical_quarantine_record_id IS NULL
      AND file.source_state='SOURCE_ACTIVE'
      AND LOWER(SUBSTRING_INDEX(file.original_name,'.',-1))='ifc'
      AND storage_object.object_version IS NOT NULL
      AND CHAR_LENGTH(TRIM(storage_object.object_version)) BETWEEN 1 AND 128
      AND storage_object.object_version NOT LIKE '%:%'
      AND LENGTH(REPLACE(LOWER(revision.checksum), 'sha256:', ''))=64
      AND REPLACE(LOWER(revision.checksum), 'sha256:', '')
          =REPLACE(LOWER(object_version.checksum), 'sha256:', '')
      AND REPLACE(LOWER(revision.checksum), 'sha256:', '')
          =REPLACE(LOWER(storage_object.checksum), 'sha256:', '')
      AND revision.size_bytes=object_version.size_bytes
      AND revision.size_bytes=storage_object.size_bytes
      AND revision.size_bytes>0
      AND revision.mime_type IS NOT NULL
      AND CHAR_LENGTH(TRIM(revision.mime_type))>2
    ORDER BY (file.id IN (18497,18498)) DESC, file.project_id, file.id
    LIMIT 2;
  ")"
  FIXTURES="$(printf '%s\n%s\n' "${RVT_FIXTURES}" "${IFC_FIXTURES}" \
    | sed '/^$/d' | paste -sd, -)"
  if [[ "$(tr ',' '\n' <<<"${FIXTURES}" | wc -l | tr -d ' ')" != "4" ]]; then
    fail "无法取得 2 RVT + 2 IFC 的 active MinIO 对象版本"
    exit 1
  fi

  export BIM_LW_SOURCE_FIXTURES="${FIXTURES}"
  export BIM_LW_SOURCE_DB_URL="jdbc:mysql://127.0.0.1:3306/${FORMAL_DB}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8"
  export BIM_LW_SOURCE_DB_USERNAME=root
  export BIM_LW_SOURCE_DB_PASSWORD="${FORMAL_DB_PASSWORD}"
  export BIM_LW_SOURCE_MINIO_ENDPOINT="${DELIVERY_MINIO_ENDPOINT}"
  export BIM_LW_SOURCE_MINIO_ACCESS_KEY="${DELIVERY_MINIO_ACCESS_KEY}"
  export BIM_LW_SOURCE_MINIO_SECRET_KEY="${DELIVERY_MINIO_SECRET_KEY}"
  export BIM_LW_SOURCE_MINIO_BUCKET="${DELIVERY_MINIO_DEFAULT_BUCKET}"
  ./backend/mvnw -f backend/pom.xml -pl delivery-data-steward -am \
    -Dtest=ObjectificationReadPortRealSourceIntegrationTest \
    -Dsurefire.failIfNoSpecifiedTests=false test
  pass "2 RVT + 2 IFC 真实 active 对象版本的 1 KiB Range 抽检通过"
else
  pass "真实对象抽检未启用，默认门禁保持零正式数据访问"
fi

if [[ "${RUN_ISOLATED_CANDIDATE}" == "1" ]]; then
  if [[ -n "$(listener_pid "${CANDIDATE_PORT}")" ]]; then
    fail "候选端口 ${CANDIDATE_PORT} 已被占用"
    exit 1
  fi
  ISOLATED_DB_PASSWORD="$(container_password "${ISOLATED_DB_CONTAINER}")"
  RUN_ID="$(date +%Y%m%d%H%M%S)_$$"
  CANDIDATE_DB="bim_lw_source_${RUN_ID}"
  CANDIDATE_USER="blwsrc_$(date +%H%M%S)_$$"
  CANDIDATE_PASSWORD="$(openssl rand -hex 24)"
  TMP_DIR="$(mktemp -d /tmp/bim-lw-source.XXXXXX)"
  chmod 700 "${TMP_DIR}"
  isolated_mysql_server_exec "${ISOLATED_DB_PASSWORD}" "
    CREATE DATABASE \`${CANDIDATE_DB}\`
      CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
    CREATE USER '${CANDIDATE_USER}'@'%' IDENTIFIED BY '${CANDIDATE_PASSWORD}';
    GRANT ALL PRIVILEGES ON \`${CANDIDATE_DB}\`.* TO '${CANDIDATE_USER}'@'%';
  " >/dev/null

  DB_PORT="$(docker port "${ISOLATED_DB_CONTAINER}" 3306/tcp \
    | sed -nE 's#.*:([0-9]+)$#\1#p' | head -1)"
  ./backend/mvnw -f backend/pom.xml -pl delivery-app -am -DskipTests package
  CONFIG_FILE="${TMP_DIR}/candidate.properties"
  LOG_FILE="${TMP_DIR}/candidate.log"
  cat >"${CONFIG_FILE}" <<EOF
server.port=${CANDIDATE_PORT}
spring.datasource.url=jdbc:mysql://127.0.0.1:${DB_PORT}/${CANDIDATE_DB}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8
spring.datasource.username=${CANDIDATE_USER}
spring.datasource.password=${CANDIDATE_PASSWORD}
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.task.scheduling.enabled=false
delivery.asset.nas-scan-patrol.enabled=false
delivery.notification.data-steward.enabled=false
delivery.visualization.blender.enabled=false
bim.blender.enabled=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
delivery.collaboration.public-base-url=http://127.0.0.1:${CANDIDATE_PORT}
delivery.collaboration.viewer-cookie-secure=false
EOF
  chmod 600 "${CONFIG_FILE}"
  java -Djava.io.tmpdir="${TMP_DIR}" -jar "${APP_JAR}" \
    --spring.config.additional-location="file:${CONFIG_FILE}" \
    >"${LOG_FILE}" 2>&1 &
  CANDIDATE_PID=$!

  HEALTHY=false
  for _ in {1..120}; do
    if curl -fsS --connect-timeout 1 --max-time 3 \
      "http://127.0.0.1:${CANDIDATE_PORT}/actuator/health" 2>/dev/null \
      | grep -q '"status":"UP"'; then
      HEALTHY=true
      break
    fi
    kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1 || break
    sleep 0.5
  done
  if [[ "${HEALTHY}" == "true" \
    && "$(listener_pid "${CANDIDATE_PORT}")" == "${CANDIDATE_PID}" ]]; then
    pass "统一 JAR 在 18184 + 隔离 schema 健康启动"
  else
    fail "统一 JAR 候选启动失败"
    tail -80 "${LOG_FILE}" >&2 || true
    exit 1
  fi
else
  pass "18184 隔离候选未启用"
fi

if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
