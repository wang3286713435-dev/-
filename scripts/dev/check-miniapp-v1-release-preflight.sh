#!/usr/bin/env bash
# MINIAPP-V1 release preflight. Runs only against isolated MySQL/MinIO/ClamAV.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
SOURCE_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
PRIVATE_CONFIG="${MINIAPP_PRIVATE_CONFIG:-${HOME}/.zhuoyu-delivery/collaboration-poc.properties}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql-collab-g1c-20260717}"
FORMAL_DB_CONTAINER="${FORMAL_DB_CONTAINER:-delivery-mysql}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
KEEP_CANDIDATE="${KEEP_CANDIDATE:-true}"
MINIO_IMAGE="${MINIO_IMAGE:-minio/minio:RELEASE.2025-04-22T22-12-26Z}"
MINIO_MC_IMAGE="${MINIO_MC_IMAGE:-minio/mc:RELEASE.2025-04-16T18-13-26Z}"
CLAMAV_IMAGE="${CLAMAV_IMAGE:-clamav/clamav-debian@sha256:a73435b0fa51886e9e6dd1881656023ba9dce756e055f23981270badbb8ca3d7}"
RUN_ID="$(date +%Y%m%d-%H%M%S)-$$"
RUNTIME_DIR="${MINIAPP_PREFLIGHT_RUNTIME_DIR:-${HOME}/.zhuoyu-delivery/candidates/miniapp-v1-release-preflight-${RUN_ID}}"
DB_NAME="miniapp_release_${RUN_ID//[^0-9A-Za-z]/_}"
DB_USER="mini_rel_${RANDOM}_$$"
DB_PASSWORD="$(openssl rand -hex 24)"
JWT_SECRET="$(openssl rand -hex 32)"
MINIO_CONTAINER="delivery-minio-miniapp-release-${RUN_ID}"
CLAMAV_CONTAINER="delivery-clamav-miniapp-release-${RUN_ID}"
MINIO_PORT="${MINIO_PORT:-$((23000 + ($$ % 1500)))}"
CLAMAV_PORT="${CLAMAV_PORT:-$((25000 + ($$ % 1500)))}"
MINIO_ACCESS_KEY="miniapp${RANDOM}${RANDOM}"
MINIO_SECRET_KEY="$(openssl rand -hex 24)"
MINIO_BUCKET="miniapp-release-$(printf '%s' "${RUN_ID}" | tr '[:upper:]_' '[:lower:]-')"
CANDIDATE_PID=""
CANDIDATE_LABEL="com.zhuoyu.miniapp.release.${RUN_ID//[^A-Za-z0-9]/-}"
CANDIDATE_PLIST="${RUNTIME_DIR}/${CANDIDATE_LABEL}.plist"
JAVA_BIN="$(command -v java)"
FORMAL_PID=""
FORMAL_JAR=""
FORMAL_JAR_SHA=""
FORMAL_FLYWAY=""
FORMAL_DB_ROOT_PASSWORD=""
DB_ROOT_PASSWORD=""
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
print(parts[parts.index("-jar") + 1])
PY
}

container_env_value() {
  local container="$1"
  local key="$2"
  docker inspect --format '{{range .Config.Env}}{{println .}}{{end}}' "${container}" \
    | awk -F= -v wanted="${key}" '$1 == wanted {sub(/^[^=]*=/, ""); print; exit}'
}

mysql_server_exec() {
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B -e "$1"
}

mysql_exec() {
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B "${DB_NAME}" -e "$1"
}

formal_mysql_exec() {
  docker exec -e MYSQL_PWD="${FORMAL_DB_ROOT_PASSWORD}" "${FORMAL_DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B "${FORMAL_DB}" -e "$1"
}

formal_flyway_fingerprint() {
  formal_mysql_exec "
    SELECT CONCAT(
      COUNT(1), ':', COALESCE(MAX(CAST(version AS UNSIGNED)), 0), ':',
      SHA2(GROUP_CONCAT(
        CONCAT_WS('|', installed_rank, COALESCE(version, ''), script,
                  COALESCE(checksum, ''), success)
        ORDER BY installed_rank SEPARATOR '||'
      ), 256)
    )
    FROM flyway_schema_history;
  "
}

stop_candidate() {
  local pid="${1:-}"
  if [[ ! "${pid}" =~ ^[1-9][0-9]*$ ]] || ! kill -0 "${pid}" >/dev/null 2>&1; then
    return 0
  fi
  local command
  command="$(ps -p "${pid}" -o command= 2>/dev/null || true)"
  if [[ "${command}" != *"${RUNTIME_DIR}/delivery-app.jar"* ]]; then
    printf 'Refusing to stop unrelated PID %s\n' "${pid}" >&2
    return 1
  fi
  kill "${pid}" >/dev/null 2>&1 || true
  for _ in {1..40}; do
    kill -0 "${pid}" >/dev/null 2>&1 || return 0
    sleep 0.25
  done
  kill -9 "${pid}" >/dev/null 2>&1 || true
}

remove_isolated_resources() {
  launchctl bootout "gui/$(id -u)/${CANDIDATE_LABEL}" >/dev/null 2>&1 || true
  stop_candidate "${CANDIDATE_PID}" || true
  docker rm -f "${MINIO_CONTAINER}" "${CLAMAV_CONTAINER}" >/dev/null 2>&1 || true
  if [[ "${DB_NAME}" =~ ^miniapp_release_[A-Za-z0-9_]+$ \
    && "${DB_USER}" =~ ^mini_rel_[A-Za-z0-9_]+$ ]]; then
    mysql_server_exec "
      DROP DATABASE IF EXISTS \`${DB_NAME}\`;
      DROP USER IF EXISTS '${DB_USER}'@'%';
    " >/dev/null 2>&1 || true
  fi
}

assert_formal_unchanged() {
  local current_pid current_jar current_sha current_flyway
  current_pid="$(listener_pid 8080)"
  current_jar=""
  current_sha=""
  if [[ -n "${current_pid}" ]]; then
    current_jar="$(process_jar "${current_pid}" 2>/dev/null || true)"
    if [[ -n "${current_jar}" && -f "${current_jar}" ]]; then
      current_sha="$(shasum -a 256 "${current_jar}" | awk '{print $1}')"
    fi
  fi
  current_flyway="$(formal_flyway_fingerprint 2>/dev/null || true)"
  [[ "${current_pid}" == "${FORMAL_PID}" \
    && "${current_jar}" == "${FORMAL_JAR}" \
    && "${current_sha}" == "${FORMAL_JAR_SHA}" \
    && "${current_flyway}" == "${FORMAL_FLYWAY}" ]]
}

on_exit() {
  local exit_code=$?
  if [[ "${exit_code}" -ne 0 && "${FAIL}" -eq 0 ]]; then
    fail "脚本在完成全部验收断言前异常退出（exit=${exit_code}）"
  fi
  if [[ "${SUCCESS}" != "true" || "${KEEP_CANDIDATE}" != "true" ]]; then
    remove_isolated_resources
  fi
  if ! assert_formal_unchanged; then
    fail "正式 8080 PID/JAR/SHA 或 Flyway 指纹发生变化"
    exit_code=1
  else
    pass "正式 8080 PID/JAR/SHA 与 Flyway 保持不变"
  fi
  printf '\nMINIAPP-V1 release preflight: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  if [[ "${SUCCESS}" == "true" && "${KEEP_CANDIDATE}" == "true" ]]; then
    printf 'Candidate retained at %s\n' "${RUNTIME_DIR}"
    printf 'Candidate API: %s\n' "${BASE_URL}"
  fi
  if [[ "${FAIL}" -ne 0 ]]; then
    exit_code=1
  fi
  exit "${exit_code}"
}

wait_for_http_health() {
  for _ in {1..180}; do
    if [[ -n "${CANDIDATE_PID}" ]] && ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
      return 1
    fi
    if curl -fsS --connect-timeout 2 --max-time 5 "${BASE_URL}/actuator/health" 2>/dev/null \
      | grep -q '"status":"UP"'; then
      return 0
    fi
    sleep 1
  done
  return 1
}

wait_for_minio() {
  for _ in {1..120}; do
    if curl -fsS --connect-timeout 2 --max-time 3 \
      "http://127.0.0.1:${MINIO_PORT}/minio/health/ready" >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  return 1
}

clamav_ping() {
  CLAMAV_PORT_VALUE="${CLAMAV_PORT}" python3 - <<'PY'
import os
import socket

with socket.create_connection(("127.0.0.1", int(os.environ["CLAMAV_PORT_VALUE"])), 2) as sock:
    sock.settimeout(3)
    sock.sendall(b"zPING\0")
    response = sock.recv(64)
if b"PONG" not in response:
    raise SystemExit(1)
PY
}

wait_for_clamav() {
  for _ in {1..300}; do
    if clamav_ping >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  return 1
}

assert_clamav_detects_eicar() {
  CLAMAV_PORT_VALUE="${CLAMAV_PORT}" python3 - <<'PY'
import os
import socket
import struct

payload = b"X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*"
with socket.create_connection(("127.0.0.1", int(os.environ["CLAMAV_PORT_VALUE"])), 5) as sock:
    sock.settimeout(15)
    sock.sendall(b"zINSTREAM\0")
    sock.sendall(struct.pack(">I", len(payload)))
    sock.sendall(payload)
    sock.sendall(struct.pack(">I", 0))
    response = sock.recv(4096)
if b"FOUND" not in response:
    raise SystemExit(1)
PY
}

json_value() {
  local file="$1"
  local expression="$2"
  python3 - "${file}" "${expression}" <<'PY'
import json
import sys

value = json.load(open(sys.argv[1], encoding="utf-8"))
for part in sys.argv[2].split("."):
    value = value[part]
if isinstance(value, bool):
    print(str(value).lower())
elif value is None:
    print("")
else:
    print(value)
PY
}

login_mobile() {
  local login_name="$1"
  local password="$2"
  local device_id="$3"
  local request_file="$4"
  local response_file="$5"
  LOGIN_NAME_VALUE="${login_name}" PASSWORD_VALUE="${password}" DEVICE_ID_VALUE="${device_id}" \
    REQUEST_FILE_VALUE="${request_file}" python3 - <<'PY'
import json
import os

payload = {
    "loginName": os.environ["LOGIN_NAME_VALUE"],
    "password": os.environ["PASSWORD_VALUE"],
    "device": {
        "deviceId": os.environ["DEVICE_ID_VALUE"],
        "deviceName": "isolated release preflight",
        "platform": "WECHAT_MINIPROGRAM",
        "system": "isolated",
    },
}
with open(os.environ["REQUEST_FILE_VALUE"], "w", encoding="utf-8") as handle:
    json.dump(payload, handle, ensure_ascii=False)
PY
  chmod 600 "${request_file}"
  curl -fsS --connect-timeout 3 --max-time 30 \
    -H 'Content-Type: application/json' \
    --data-binary "@${request_file}" \
    "${BASE_URL}/api/mobile/v1/auth/password-login" >"${response_file}"
}

api_get() {
  local token="$1"
  local path="$2"
  local output="$3"
  curl -fsS --connect-timeout 3 --max-time 30 \
    -H "Authorization: Bearer ${token}" "${BASE_URL}${path}" >"${output}"
}

upload_file() {
  local token="$1"
  local project_id="$2"
  local file="$3"
  local idempotency_key="$4"
  local batch_id="$5"
  local output="$6"
  curl -fsS --connect-timeout 3 --max-time 180 \
    -H "Authorization: Bearer ${token}" \
    -H "Idempotency-Key: ${idempotency_key}" \
    -F "file=@${file}" \
    -F "batchId=${batch_id}" \
    -F 'batchSize=1' \
    -F 'batchIndex=0' \
    -F 'description=isolated release preflight' \
    "${BASE_URL}/api/mobile/v1/projects/${project_id}/uploads" >"${output}"
}

write_cleanup_script() {
  cat >"${RUNTIME_DIR}/cleanup.sh" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail

RUNTIME_DIR="$(cd "$(dirname "$0")" && pwd)"
STATE_FILE="${RUNTIME_DIR}/state.env"

state_value() {
  awk -F= -v wanted="$1" '$1 == wanted {sub(/^[^=]*=/, ""); print; exit}' "${STATE_FILE}"
}

pid="$(state_value CANDIDATE_PID)"
candidate_label="$(state_value CANDIDATE_LABEL)"
if [[ "${candidate_label}" =~ ^com\.zhuoyu\.miniapp\.release\.[A-Za-z0-9-]+$ ]]; then
  launchctl bootout "gui/$(id -u)/${candidate_label}" >/dev/null 2>&1 || true
fi
if [[ "${pid}" =~ ^[1-9][0-9]*$ ]] && kill -0 "${pid}" >/dev/null 2>&1; then
  command="$(ps -p "${pid}" -o command= 2>/dev/null || true)"
  if [[ "${command}" == *"${RUNTIME_DIR}/delivery-app.jar"* ]]; then
    kill "${pid}" >/dev/null 2>&1 || true
    for _ in {1..40}; do
      kill -0 "${pid}" >/dev/null 2>&1 || break
      sleep 0.25
    done
    kill -9 "${pid}" >/dev/null 2>&1 || true
  else
    printf 'Refusing to stop unrelated PID %s\n' "${pid}" >&2
    exit 1
  fi
fi

minio_container="$(state_value MINIO_CONTAINER)"
clamav_container="$(state_value CLAMAV_CONTAINER)"
[[ "${minio_container}" =~ ^delivery-minio-miniapp-release-[A-Za-z0-9-]+$ ]] \
  && docker rm -f "${minio_container}" >/dev/null 2>&1 || true
[[ "${clamav_container}" =~ ^delivery-clamav-miniapp-release-[A-Za-z0-9-]+$ ]] \
  && docker rm -f "${clamav_container}" >/dev/null 2>&1 || true

db_container="$(state_value DB_CONTAINER)"
db_name="$(state_value DB_NAME)"
db_user="$(state_value DB_USER)"
if [[ "${db_name}" =~ ^miniapp_release_[A-Za-z0-9_]+$ \
  && "${db_user}" =~ ^mini_rel_[A-Za-z0-9_]+$ ]]; then
  root_password="$(docker inspect --format '{{range .Config.Env}}{{println .}}{{end}}' "${db_container}" \
    | awk -F= '$1 == "MYSQL_ROOT_PASSWORD" {sub(/^[^=]*=/, ""); print; exit}')"
  docker exec -e MYSQL_PWD="${root_password}" "${db_container}" mysql -uroot -e \
    "DROP DATABASE IF EXISTS \`${db_name}\`; DROP USER IF EXISTS '${db_user}'@'%';" >/dev/null
fi

python3 - "${STATE_FILE}" <<'PY'
from pathlib import Path
import sys

path = Path(sys.argv[1])
lines = path.read_text(encoding="utf-8").splitlines()
path.write_text("\n".join(
    "CANDIDATE_PID=" if line.startswith("CANDIDATE_PID=") else line
    for line in lines
) + "\n", encoding="utf-8")
PY
chmod 600 "${STATE_FILE}"
printf 'Isolated miniapp V1 candidate cleaned.\n'
EOF
  chmod 700 "${RUNTIME_DIR}/cleanup.sh"
}

trap on_exit EXIT

[[ -f "${SOURCE_JAR}" ]] || die "统一 JAR 不存在，请先完成 delivery-app package"
[[ -f "${PRIVATE_CONFIG}" ]] || die "微信私密配置文件不存在"
[[ "$(stat -f '%Lp' "${PRIVATE_CONFIG}")" == "600" ]] \
  || die "微信私密配置权限不是 0600"
for key in \
  delivery.collaboration.identity.wechat.app-id \
  delivery.collaboration.identity.wechat.app-secret \
  delivery.collaboration.identity.subject-pepper; do
  value="$(awk -F= -v wanted="${key}" '$1 == wanted {sub(/^[^=]*=/, ""); print; exit}' "${PRIVATE_CONFIG}")"
  [[ -n "${value//[[:space:]]/}" ]] || die "微信生产私密配置状态为 MISSING"
done
pass "微信 AppID/AppSecret/subject pepper 私密配置状态为 READY（未读取输出真值）"

[[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] || die "候选端口 ${CANDIDATE_PORT} 已被占用"
docker inspect "${DB_CONTAINER}" >/dev/null 2>&1 || die "隔离 MySQL 容器不存在"
docker inspect "${FORMAL_DB_CONTAINER}" >/dev/null 2>&1 || die "正式 MySQL 容器不存在"
DB_ROOT_PASSWORD="$(container_env_value "${DB_CONTAINER}" MYSQL_ROOT_PASSWORD)"
FORMAL_DB_ROOT_PASSWORD="$(container_env_value "${FORMAL_DB_CONTAINER}" MYSQL_ROOT_PASSWORD)"
[[ -n "${DB_ROOT_PASSWORD}" && -n "${FORMAL_DB_ROOT_PASSWORD}" ]] \
  || die "无法安全读取 MySQL 容器凭据"

FORMAL_PID="$(listener_pid 8080)"
[[ "${FORMAL_PID}" =~ ^[1-9][0-9]*$ ]] || die "正式 8080 未运行"
FORMAL_JAR="$(process_jar "${FORMAL_PID}")"
FORMAL_JAR_SHA="$(shasum -a 256 "${FORMAL_JAR}" | awk '{print $1}')"
FORMAL_FLYWAY="$(formal_flyway_fingerprint)"
curl -fsS --max-time 5 http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"' \
  || die "正式 8080 健康检查失败"
pass "正式 8080 和 Flyway 只读指纹已冻结"

mkdir -p "${RUNTIME_DIR}/tmp" "${RUNTIME_DIR}/minio-data" "${RUNTIME_DIR}/clamav-db"
chmod 700 "${RUNTIME_DIR}"
cp "${SOURCE_JAR}" "${RUNTIME_DIR}/delivery-app.jar"
CANDIDATE_JAR_SHA="$(shasum -a 256 "${RUNTIME_DIR}/delivery-app.jar" | awk '{print $1}')"
[[ "${CANDIDATE_JAR_SHA}" == "$(shasum -a 256 "${SOURCE_JAR}" | awk '{print $1}')" ]] \
  || die "候选 JAR 复制后摘要不一致"
pass "候选使用当前统一 JAR 的逐字节副本"

mysql_server_exec "CREATE DATABASE \`${DB_NAME}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;" >/dev/null
mysql_server_exec "
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${DB_NAME}\`.* TO '${DB_USER}'@'%';
" >/dev/null
grants="$(mysql_server_exec "SHOW GRANTS FOR '${DB_USER}'@'%';")"
[[ "${grants}" == *"\`${DB_NAME}\`.*"* \
  && "${grants}" != *"ALL PRIVILEGES ON *.*"* ]] \
  || die "候选账号未被限制在隔离 schema"
pass "隔离数据库与受限账号已创建"

docker run -d --name "${MINIO_CONTAINER}" \
  -p "127.0.0.1:${MINIO_PORT}:9000" \
  -e "MINIO_ROOT_USER=${MINIO_ACCESS_KEY}" \
  -e "MINIO_ROOT_PASSWORD=${MINIO_SECRET_KEY}" \
  -v "${RUNTIME_DIR}/minio-data:/data" \
  "${MINIO_IMAGE}" server /data >/dev/null
wait_for_minio || die "隔离 MinIO 启动失败"
docker run --rm --network "container:${MINIO_CONTAINER}" \
  -e "MINIO_ACCESS_KEY=${MINIO_ACCESS_KEY}" \
  -e "MINIO_SECRET_KEY=${MINIO_SECRET_KEY}" \
  -e "MINIO_BUCKET=${MINIO_BUCKET}" \
  --entrypoint /bin/sh "${MINIO_MC_IMAGE}" -c '
    mc alias set isolated http://127.0.0.1:9000 "$MINIO_ACCESS_KEY" "$MINIO_SECRET_KEY" >/dev/null
    mc mb --ignore-existing "isolated/$MINIO_BUCKET" >/dev/null
  '
pass "隔离 MinIO 可写且 bucket 已就绪"

docker run -d --name "${CLAMAV_CONTAINER}" \
  -p "127.0.0.1:${CLAMAV_PORT}:3310" \
  -v "${RUNTIME_DIR}/clamav-db:/var/lib/clamav" \
  "${CLAMAV_IMAGE}" >/dev/null
wait_for_clamav || die "隔离 ClamAV 在时限内未就绪"
assert_clamav_detects_eicar || die "隔离 ClamAV 未检出 EICAR 测试串"
pass "隔离 ClamAV 已真实响应并阻断 EICAR"

cat >"${RUNTIME_DIR}/candidate.properties" <<EOF
server.port=${CANDIDATE_PORT}
spring.profiles.active=preprod,miniapp-preprod
spring.datasource.url=jdbc:mysql://127.0.0.1:13316/${DB_NAME}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8
spring.datasource.username=${DB_USER}
spring.datasource.password=${DB_PASSWORD}
spring.flyway.enabled=true
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.task.scheduling.enabled=false
delivery.security.jwt.secret=${JWT_SECRET}
delivery.asset.nas-scan-patrol.enabled=false
delivery.storage.objectification.integrity-sweep.enabled=false
delivery.storage.high-confidence-governance.auto-apply-enabled=false
delivery.notification.data-steward.enabled=false
delivery.mobile.enabled=true
delivery.mobile.development-password-login.enabled=false
delivery.mobile.registration.enabled=false
delivery.mobile.upload.enabled=true
delivery.mobile.upload.scanner-mode=CLAMAV
delivery.mobile.upload.require-external-scanner=true
delivery.mobile.upload.temporary-directory=${RUNTIME_DIR}/tmp
delivery.mobile.upload.clamav.host=127.0.0.1
delivery.mobile.upload.clamav.port=${CLAMAV_PORT}
delivery.mobile.viewer.enabled=false
delivery.storage.minio.enabled=true
delivery.storage.minio.endpoint=http://127.0.0.1:${MINIO_PORT}
delivery.storage.minio.access-key=${MINIO_ACCESS_KEY}
delivery.storage.minio.secret-key=${MINIO_SECRET_KEY}
delivery.storage.minio.default-bucket=${MINIO_BUCKET}
delivery.storage.s3-compatible.enabled=false
delivery.storage.read-policy.object-first-enabled=true
delivery.storage.read-policy.nas-fallback-enabled=false
delivery.collaboration.public-base-url=http://127.0.0.1:${CANDIDATE_PORT}
delivery.collaboration.viewer-cookie-secure=false
delivery.remote-download.enabled=false
delivery.feishu.bitable.enabled=false
EOF
chmod 600 "${RUNTIME_DIR}/candidate.properties"

PLIST_PATH_VALUE="${CANDIDATE_PLIST}" \
LABEL_VALUE="${CANDIDATE_LABEL}" \
JAVA_BIN_VALUE="${JAVA_BIN}" \
RUNTIME_DIR_VALUE="${RUNTIME_DIR}" \
PRIVATE_CONFIG_VALUE="${PRIVATE_CONFIG}" \
ROOT_DIR_VALUE="${ROOT_DIR}" python3 - <<'PY'
import os
import plistlib

runtime = os.environ["RUNTIME_DIR_VALUE"]
payload = {
    "Label": os.environ["LABEL_VALUE"],
    "ProgramArguments": [
        os.environ["JAVA_BIN_VALUE"],
        f"-Djava.io.tmpdir={runtime}/tmp",
        f"-Ddelivery.local-minio-env-file={runtime}/no-formal-minio.env",
        "-jar",
        f"{runtime}/delivery-app.jar",
        "--spring.config.additional-location="
        f"file:{os.environ['PRIVATE_CONFIG_VALUE']},"
        f"file:{runtime}/candidate.properties",
    ],
    "WorkingDirectory": os.environ["ROOT_DIR_VALUE"],
    "RunAtLoad": True,
    "KeepAlive": False,
    "ProcessType": "Background",
    "StandardOutPath": f"{runtime}/candidate.log",
    "StandardErrorPath": f"{runtime}/candidate.log",
}
with open(os.environ["PLIST_PATH_VALUE"], "wb") as handle:
    plistlib.dump(payload, handle, sort_keys=False)
PY
chmod 600 "${CANDIDATE_PLIST}"
launchctl bootstrap "gui/$(id -u)" "${CANDIDATE_PLIST}"
CANDIDATE_PID="$(launchctl print "gui/$(id -u)/${CANDIDATE_LABEL}" \
  | awk '/pid =/ {print $3; exit}')"
printf '%s\n' "${CANDIDATE_PID}" >"${RUNTIME_DIR}/candidate.pid"
chmod 600 "${RUNTIME_DIR}/candidate.pid"
wait_for_http_health || {
  tail -n 120 "${RUNTIME_DIR}/candidate.log" >&2 || true
  die "18184 隔离候选启动失败"
}
CANDIDATE_PID="$(listener_pid "${CANDIDATE_PORT}")"
[[ "$(process_jar "${CANDIDATE_PID}")" == "${RUNTIME_DIR}/delivery-app.jar" ]] \
  || die "18184 监听进程不属于本次候选 JAR"
pass "生产 profile 候选在 18184 健康启动"

candidate_flyway="$(mysql_exec "SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1;")"
[[ "${candidate_flyway}" == "68" ]] || die "隔离库未完成 fresh V1→V68 迁移"
pass "隔离数据库 fresh V1→V68 完成"

ADMIN_PASSWORD="$(openssl rand -base64 24 | tr -d '/+=')"
EMPLOYEE_PASSWORD="$(openssl rand -base64 24 | tr -d '/+=')"
ADMIN_HASH="{bcrypt}$(htpasswd -bnBC 10 '' "${ADMIN_PASSWORD}" | tr -d ':\n')"
EMPLOYEE_HASH="{bcrypt}$(htpasswd -bnBC 10 '' "${EMPLOYEE_PASSWORD}" | tr -d ':\n')"
mysql_exec "
  UPDATE core_users SET password_hash='${ADMIN_HASH}' WHERE id=1;
  UPDATE core_users SET password_hash='${EMPLOYEE_HASH}' WHERE id=2;
" >/dev/null
cat >"${RUNTIME_DIR}/tester-credentials.env" <<EOF
SUPER_ADMIN_LOGIN=admin
SUPER_ADMIN_PASSWORD=${ADMIN_PASSWORD}
EMPLOYEE_LOGIN=delivery.engineer
EMPLOYEE_PASSWORD=${EMPLOYEE_PASSWORD}
EOF
chmod 600 "${RUNTIME_DIR}/tester-credentials.env"

login_mobile admin "${ADMIN_PASSWORD}" miniapp-release-admin \
  "${RUNTIME_DIR}/admin-login-request.json" "${RUNTIME_DIR}/admin-login.json"
login_mobile delivery.engineer "${EMPLOYEE_PASSWORD}" miniapp-release-employee \
  "${RUNTIME_DIR}/employee-login-request.json" "${RUNTIME_DIR}/employee-login.json"
ADMIN_TOKEN="$(json_value "${RUNTIME_DIR}/admin-login.json" data.accessToken)"
EMPLOYEE_TOKEN="$(json_value "${RUNTIME_DIR}/employee-login.json" data.accessToken)"
[[ -n "${ADMIN_TOKEN}" && -n "${EMPLOYEE_TOKEN}" ]] || die "生产密码兜底未签发移动会话"
pass "SUPER_ADMIN 与普通员工生产密码兜底均签发移动会话"

api_get "${ADMIN_TOKEN}" /api/mobile/v1/projects "${RUNTIME_DIR}/admin-projects.json"
api_get "${EMPLOYEE_TOKEN}" /api/mobile/v1/projects "${RUNTIME_DIR}/employee-projects.json"
python3 - "${RUNTIME_DIR}/admin-projects.json" "${RUNTIME_DIR}/employee-projects.json" <<'PY'
import json
import sys

admin = json.load(open(sys.argv[1], encoding="utf-8"))["data"]
employee = json.load(open(sys.argv[2], encoding="utf-8"))["data"]
assert {row["projectId"] for row in admin} == {1, 2}
assert {row["projectId"] for row in employee} == {1}
PY
pass "SUPER_ADMIN 可见全部有效项目，普通员工仅见授权项目"

python3 - "${RUNTIME_DIR}/fixture.png" <<'PY'
import base64
import sys

payload = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
open(sys.argv[1], "wb").write(base64.b64decode(payload))
PY
cat >"${RUNTIME_DIR}/fixture.pdf" <<'EOF'
%PDF-1.7
1 0 obj
<< /Type /Catalog >>
endobj
%%EOF
EOF

cross_code="$(curl -sS --connect-timeout 3 --max-time 60 \
  -o "${RUNTIME_DIR}/cross-project.json" -w '%{http_code}' \
  -H "Authorization: Bearer ${EMPLOYEE_TOKEN}" \
  -H "Idempotency-Key: cross-project-${RUN_ID}" \
  -F "file=@${RUNTIME_DIR}/fixture.pdf;filename=cross-project.pdf" \
  -F "batchId=cross-project-${RUN_ID}" -F 'batchSize=1' -F 'batchIndex=0' \
  "${BASE_URL}/api/mobile/v1/projects/2/uploads")"
[[ "${cross_code}" == "403" || "${cross_code}" == "404" ]] \
  || die "普通员工跨项目上传未被拒绝"
pass "普通员工跨项目上传被 fail-closed 拒绝"

PNG_KEY="png-upload-${RUN_ID}"
PDF_KEY="pdf-upload-${RUN_ID}"
upload_file "${EMPLOYEE_TOKEN}" 1 "${RUNTIME_DIR}/fixture.png" "${PNG_KEY}" \
  "png-batch-${RUN_ID}" "${RUNTIME_DIR}/upload-png.json"
upload_file "${EMPLOYEE_TOKEN}" 1 "${RUNTIME_DIR}/fixture.pdf" "${PDF_KEY}" \
  "pdf-batch-${RUN_ID}" "${RUNTIME_DIR}/upload-pdf.json"
PNG_FILE_ID="$(json_value "${RUNTIME_DIR}/upload-png.json" data.fileId)"
PDF_FILE_ID="$(json_value "${RUNTIME_DIR}/upload-pdf.json" data.fileId)"
[[ "$(json_value "${RUNTIME_DIR}/upload-png.json" data.state)" == "AVAILABLE" \
  && "$(json_value "${RUNTIME_DIR}/upload-pdf.json" data.state)" == "AVAILABLE" \
  && "${PNG_FILE_ID}" =~ ^[1-9][0-9]*$ \
  && "${PDF_FILE_ID}" =~ ^[1-9][0-9]*$ ]] \
  || die "PNG/PDF 未进入 AVAILABLE"
pass "真实 PNG 与 PDF 通过 ClamAV 并进入 AVAILABLE"

upload_file "${EMPLOYEE_TOKEN}" 1 "${RUNTIME_DIR}/fixture.pdf" "${PDF_KEY}" \
  "pdf-batch-${RUN_ID}" "${RUNTIME_DIR}/upload-pdf-retry.json"
[[ "$(json_value "${RUNTIME_DIR}/upload-pdf-retry.json" data.fileId)" == "${PDF_FILE_ID}" ]] \
  || die "相同幂等键重复上传创建了新文件"
pass "上传幂等重放复用原文件记录"

ledger_count="$(mysql_exec "
  SELECT COUNT(1)
  FROM data_file_resources file
  JOIN data_nas_directory_records directory
    ON directory.id=file.logical_directory_id
   AND directory.project_id=file.project_id
   AND directory.system_key='FIELD_UPLOAD_INBOX'
   AND directory.relative_path='移动端上传'
   AND directory.display_name='移动端上传'
   AND directory.status='ACTIVE' AND directory.deleted=0
  JOIN data_file_object_versions version
    ON version.file_id=file.id AND version.active=1 AND version.deleted=0
   AND version.storage_state='OBJECT_STORED'
  JOIN data_storage_objects object
    ON object.id=version.storage_object_id AND object.deleted=0
   AND object.provider='MINIO'
  WHERE file.id IN (${PNG_FILE_ID}, ${PDF_FILE_ID})
    AND file.project_id=1 AND file.deleted=0
    AND version.checksum=object.checksum
    AND version.size_bytes=object.size_bytes;
")"
directory_count="$(mysql_exec "
  SELECT COUNT(1) FROM data_nas_directory_records
  WHERE project_id=1 AND system_key='FIELD_UPLOAD_INBOX'
    AND relative_path='移动端上传' AND display_name='移动端上传'
    AND status='ACTIVE' AND deleted=0;
")"
[[ "${ledger_count}" == "2" && "${directory_count}" == "1" ]] \
  || die "DataHub 同账、对象版本或移动端上传目录不满足唯一性"
pass "两文件进入 DataHub 同一台账、active object version 和唯一移动端上传目录"

range_check_file() {
  local file_id="$1"
  local expected_prefix="$2"
  local object_key share_json share_url range_file range_meta status_code content_range
  object_key="$(mysql_exec "
    SELECT object.object_key
    FROM data_file_object_versions version
    JOIN data_storage_objects object ON object.id=version.storage_object_id
    WHERE version.file_id=${file_id} AND version.active=1 AND version.deleted=0
      AND object.deleted=0 LIMIT 1;
  ")"
  [[ -n "${object_key}" ]] || return 1
  share_json="$(docker run --rm --network "container:${MINIO_CONTAINER}" \
    -e "MINIO_ACCESS_KEY=${MINIO_ACCESS_KEY}" \
    -e "MINIO_SECRET_KEY=${MINIO_SECRET_KEY}" \
    -e "MINIO_BUCKET=${MINIO_BUCKET}" \
    -e "MINIO_OBJECT_KEY=${object_key}" \
    --entrypoint /bin/sh "${MINIO_MC_IMAGE}" -c '
      mc alias set isolated http://127.0.0.1:9000 "$MINIO_ACCESS_KEY" "$MINIO_SECRET_KEY" >/dev/null
      mc stat "isolated/$MINIO_BUCKET/$MINIO_OBJECT_KEY" >/dev/null
      mc share download --json --expire 5m "isolated/$MINIO_BUCKET/$MINIO_OBJECT_KEY"
    ')" || return 1
  share_url="$(SHARE_JSON_VALUE="${share_json}" python3 - <<'PY'
import json
import os

payload = json.loads(os.environ["SHARE_JSON_VALUE"])
print(payload.get("share", payload.get("url", "")))
PY
  )"
  [[ "${share_url}" == http://* || "${share_url}" == https://* ]] || return 1
  range_file="${RUNTIME_DIR}/range-${file_id}.bin"
  range_meta="${RUNTIME_DIR}/range-${file_id}.meta"
  docker run --rm --network "container:${MINIO_CONTAINER}" \
    -e "SHARE_URL=${share_url}" \
    -e "FILE_ID=${file_id}" \
    -v "${RUNTIME_DIR}:/output" \
    --entrypoint python python:3.12-slim -c '
from pathlib import Path
import os
from urllib.request import Request, urlopen

request = Request(os.environ["SHARE_URL"], headers={"Range": "bytes=0-7"})
with urlopen(request, timeout=30) as response:
    body = response.read()
    status = response.status
    content_range = response.headers.get("Content-Range", "")
file_id = os.environ["FILE_ID"]
Path(f"/output/range-{file_id}.bin").write_bytes(body)
Path(f"/output/range-{file_id}.meta").write_text(
    f"{status}\n{content_range}\n", encoding="utf-8"
)
' >/dev/null || return 1
  status_code="$(sed -n '1p' "${range_meta}")"
  content_range="$(sed -n '2p' "${range_meta}")"
  [[ "${status_code}" == "206" \
    && "${content_range}" =~ ^bytes\ 0-7/[1-9][0-9]*$ \
    && "$(wc -c <"${range_file}" | tr -d '[:space:]')" == "8" \
    && "$(xxd -p "${range_file}" | tr -d '\n')" == "${expected_prefix}" ]]
}
range_check_file "${PNG_FILE_ID}" 89504e470d0a1a0a || die "PNG 对象 Range 前缀不一致"
range_check_file "${PDF_FILE_ID}" 255044462d312e37 || die "PDF 对象 Range 前缀不一致"
pass "两份对象均实际存在并通过 8-byte Range 与文件头校验"

audit_count="$(mysql_exec "
  SELECT COUNT(1) FROM core_audit_logs
  WHERE action_code IN ('mobile.security.password_login', 'mobile.file.upload');
")"
event_count="$(mysql_exec "
  SELECT COUNT(1) FROM data_asset_events
  WHERE action_code='field_upload.available' AND source_type='MOBILE';
")"
[[ "${audit_count}" -ge 4 && "${event_count}" == "2" ]] \
  || die "移动登录/上传审计或事件证据不完整"
pass "移动登录、mobile.file.upload 与 field_upload.available 审计事件完整"

permission_id="$(mysql_exec "SELECT id FROM core_permissions WHERE code='DATA_STEWARD_FIELD_UPLOAD' AND deleted=0;")"
employee_role_id="$(mysql_exec "SELECT id FROM core_roles WHERE code='DELIVERY_ENGINEER' AND deleted=0;")"
mysql_exec "
  UPDATE core_role_permissions SET deleted=1
  WHERE role_id=${employee_role_id} AND permission_id=${permission_id};
" >/dev/null
permission_code="$(curl -sS --connect-timeout 3 --max-time 60 \
  -o "${RUNTIME_DIR}/permission-revoked.json" -w '%{http_code}' \
  -H "Authorization: Bearer ${EMPLOYEE_TOKEN}" \
  -H "Idempotency-Key: permission-revoked-${RUN_ID}" \
  -F "file=@${RUNTIME_DIR}/fixture.pdf;filename=permission-revoked.pdf" \
  -F "batchId=permission-revoked-${RUN_ID}" -F 'batchSize=1' -F 'batchIndex=0' \
  "${BASE_URL}/api/mobile/v1/projects/1/uploads")"
mysql_exec "
  UPDATE core_role_permissions SET deleted=0
  WHERE role_id=${employee_role_id} AND permission_id=${permission_id};
" >/dev/null
[[ "${permission_code}" == "403" ]] || die "上传权限撤销后请求未被拒绝"
pass "上传动作逐次复核权限，撤权后旧会话不能继续上传"

mysql_exec "UPDATE core_projects SET status='PAUSED' WHERE id=1;" >/dev/null
project_code="$(curl -sS --connect-timeout 3 --max-time 60 \
  -o "${RUNTIME_DIR}/project-paused.json" -w '%{http_code}' \
  -H "Authorization: Bearer ${EMPLOYEE_TOKEN}" \
  -H "Idempotency-Key: project-paused-${RUN_ID}" \
  -F "file=@${RUNTIME_DIR}/fixture.pdf;filename=project-paused.pdf" \
  -F "batchId=project-paused-${RUN_ID}" -F 'batchSize=1' -F 'batchIndex=0' \
  "${BASE_URL}/api/mobile/v1/projects/1/uploads")"
mysql_exec "UPDATE core_projects SET status='ACTIVE' WHERE id=1;" >/dev/null
[[ "${project_code}" == "403" || "${project_code}" == "404" ]] \
  || die "项目停用后上传请求未被拒绝"
pass "项目停用后上传 fail-closed"

mysql_exec "
  UPDATE core_user_project_roles
  SET deleted=1
  WHERE user_id=2 AND project_id=1 AND grant_source='MANUAL';
  UPDATE core_users SET auth_version=auth_version+1 WHERE id=2;
" >/dev/null
stale_code="$(curl -sS --connect-timeout 3 --max-time 30 \
  -o "${RUNTIME_DIR}/stale-session.json" -w '%{http_code}' \
  -H "Authorization: Bearer ${EMPLOYEE_TOKEN}" "${BASE_URL}/api/mobile/v1/projects")"
mysql_exec "
  UPDATE core_user_project_roles
  SET deleted=0
  WHERE user_id=2 AND project_id=1 AND grant_source='MANUAL';
  UPDATE core_users SET auth_version=auth_version+1 WHERE id=2;
" >/dev/null
[[ "${stale_code}" == "401" ]] || die "项目撤权/authVersion 变化后旧移动会话仍可用"
pass "项目撤权后 authVersion 使旧会话立即失效，人工授权可独立恢复"

if rg -n -i '(app-secret|appsecret|password=|secret-key=|bucket|object[_-]?key|nas[/_ -]?path|storage_uri)' \
  "${RUNTIME_DIR}"/*.json >/dev/null 2>&1; then
  die "候选公开 JSON 暴露敏感配置或底层存储定位"
fi
pass "候选 API 响应未暴露密钥、bucket、object key、NAS 路径或 storage URI"

cat >"${RUNTIME_DIR}/state.env" <<EOF
DB_CONTAINER=${DB_CONTAINER}
DB_NAME=${DB_NAME}
DB_USER=${DB_USER}
MINIO_CONTAINER=${MINIO_CONTAINER}
CLAMAV_CONTAINER=${CLAMAV_CONTAINER}
RUNTIME_DIR=${RUNTIME_DIR}
CANDIDATE_PID=${CANDIDATE_PID}
CANDIDATE_LABEL=${CANDIDATE_LABEL}
CANDIDATE_SHA=$(git -C "${ROOT_DIR}" rev-parse HEAD)
JAR_SHA=${CANDIDATE_JAR_SHA}
EOF
chmod 600 "${RUNTIME_DIR}/state.env"
write_cleanup_script

cat >"${RUNTIME_DIR}/acceptance-summary.md" <<EOF
# Miniapp V1 release preflight

- Source commit: \`$(git -C "${ROOT_DIR}" rev-parse HEAD)\`
- Candidate JAR SHA-256: \`${CANDIDATE_JAR_SHA}\`
- Candidate API: \`${BASE_URL}\`
- Candidate Flyway: \`V68\` (isolated database only)
- WeChat private configuration: READY (values not recorded)
- External scanner: isolated ClamAV, EICAR detection PASS
- PNG/PDF upload, idempotency, project isolation, permission recheck, DataHub ledger,
  MinIO object and Range verification: PASS
- Formal 8080 and formal Flyway: unchanged

The candidate remains local and isolated. Real WeChat one-time code exchange and
true-device upload are still required. This is not a formal release.
EOF

SUCCESS=true
pass "隔离候选与 0600 凭据、状态及 PID=0 安全 cleanup 已保留"
