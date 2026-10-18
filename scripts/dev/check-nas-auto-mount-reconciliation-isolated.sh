#!/usr/bin/env bash
# NAS auto-mount and patrol reconciliation acceptance using disposable resources only.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
APP_JAR="${APP_JAR:-${ROOT_DIR}/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar}"
CANDIDATE_PORT="${CANDIDATE_PORT:-18184}"
MYSQL_IMAGE="${MYSQL_IMAGE:-mysql:8.4}"
MINIO_IMAGE="${MINIO_IMAGE:-minio/minio:RELEASE.2025-04-22T22-12-26Z}"
MC_IMAGE="${MC_IMAGE:-minio/mc:RELEASE.2025-04-16T18-13-26Z}"
APP_IMAGE="${APP_IMAGE:-maven:3.9-eclipse-temurin-21}"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$"
TMP_DIR="$(mktemp -d /tmp/zhuoyu-nas-auto-mount.XXXXXX)"
MYSQL_CONTAINER="zhuoyu-nas-mount-mysql-${RUN_ID}"
MINIO_CONTAINER="zhuoyu-nas-mount-minio-${RUN_ID}"
APP_CONTAINER="zhuoyu-nas-mount-app-${RUN_ID}"
NETWORK="zhuoyu-nas-mount-${RUN_ID}"
MYSQL_PASSWORD="$(openssl rand -hex 24)"
MINIO_ACCESS_KEY="nasmount${RANDOM}${RANDOM}"
MINIO_SECRET_KEY="$(openssl rand -hex 24)"
MOUNT_ROOT="${TMP_DIR}/nas/project"
HELPER="${TMP_DIR}/mount-helper.sh"
CONFIG="${TMP_DIR}/candidate.properties"
LOG_FILE="${TMP_DIR}/candidate.log"
PID=""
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

stop_pid() {
  local pid="${1:-}"
  [[ "${pid}" =~ ^[1-9][0-9]*$ ]] || return 0
  kill "${pid}" >/dev/null 2>&1 || true
  for _ in {1..60}; do
    kill -0 "${pid}" >/dev/null 2>&1 || return 0
    sleep 0.25
  done
  kill -9 "${pid}" >/dev/null 2>&1 || true
}

formal_fingerprint() {
  local pid jar sha health
  pid="$(listener_pid 8080)"
  jar=""
  sha=""
  health="DOWN"
  if [[ -n "${pid}" ]]; then
    jar="$(PID_VALUE="${pid}" python3 - <<'PY'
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
)"
  fi
  [[ -n "${jar}" && -f "${jar}" ]] && sha="$(shasum -a 256 "${jar}" | awk '{print $1}')"
  curl -fsS --connect-timeout 2 --max-time 8 http://127.0.0.1:8080/actuator/health \
    | grep -q '"status":"UP"' && health="UP" || true
  printf '%s|%s|%s|%s' "${pid}" "${jar}" "${sha}" "${health}"
}

cleanup() {
  local exit_status=$?
  set +e
  stop_candidate
  if [[ "${exit_status}" -ne 0 ]]; then
    docker inspect "${MYSQL_CONTAINER}" \
      --format 'isolated mysql state={{.State.Status}} exit={{.State.ExitCode}} oom={{.State.OOMKilled}}' \
      >&2 2>/dev/null || true
    docker logs --tail 120 "${MYSQL_CONTAINER}" >&2 2>/dev/null || true
  fi
  docker rm -fv "${APP_CONTAINER}" "${MYSQL_CONTAINER}" "${MINIO_CONTAINER}" >/dev/null 2>&1 || true
  docker network rm "${NETWORK}" >/dev/null 2>&1 || true
  rm -rf "${TMP_DIR}"
  if [[ "$(formal_fingerprint)" == "${FORMAL_BEFORE:-}" ]]; then
    pass "正式 8080 PID、JAR、SHA-256 和健康状态未变化"
  else
    fail "正式 8080 指纹发生变化"
  fi
  printf '\nNAS auto-mount isolated result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  if [[ "${exit_status}" -ne 0 || "${FAIL}" -ne 0 ]]; then
    exit 1
  fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

mysql_exec() {
  docker exec -e MYSQL_PWD="${MYSQL_PASSWORD}" "${MYSQL_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B delivery_isolated -e "$1"
}

wait_mysql() {
  for _ in {1..120}; do
    if docker exec -e MYSQL_PWD="${MYSQL_PASSWORD}" "${MYSQL_CONTAINER}" \
      mysqladmin -uroot ping --silent >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  return 1
}

wait_http() {
  for _ in {1..180}; do
    if curl -fsS --connect-timeout 1 --max-time 3 \
      "http://127.0.0.1:${CANDIDATE_PORT}/actuator/health" \
      2>/dev/null | grep -q '"status":"UP"'; then
      return 0
    fi
    [[ "$(docker inspect -f '{{.State.Running}}' "${APP_CONTAINER}" 2>/dev/null || true)" == "true" ]] \
      || return 1
    sleep 1
  done
  return 1
}

wait_sql_equals() {
  local sql="$1"
  local expected="$2"
  local timeout="${3:-120}"
  for _ in $(seq 1 "${timeout}"); do
    [[ "$(mysql_exec "${sql}")" == "${expected}" ]] && return 0
    sleep 1
  done
  return 1
}

write_config() {
  local scheduling="$1"
  local patrol="$2"
  local flyway_target="${3:-}"
  cat >"${CONFIG}" <<EOF
server.port=${CANDIDATE_PORT}
spring.datasource.url=jdbc:mysql://mysql:3306/delivery_isolated?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8
spring.datasource.username=root
spring.datasource.password=${MYSQL_PASSWORD}
spring.flyway.clean-disabled=true
spring.flyway.validate-on-migrate=true
spring.task.scheduling.enabled=${scheduling}
delivery.asset.job-worker.enabled=false
delivery.asset.nas-scan-patrol.enabled=${patrol}
delivery.asset.nas-scan-patrol.initial-delay-ms=1000
delivery.asset.nas-scan-patrol.interval-ms=1000
delivery.asset.nas-scan-patrol.stale-task-timeout-ms=60000
delivery.asset.nas-scan-patrol.max-mappings-per-run=1
delivery.asset.nas-scan-patrol.stability-follow-up-delay-ms=60000
delivery.asset.nas-scan-patrol.max-stability-follow-ups-per-run=1
delivery.asset.nas-auto-mount.enabled=true
delivery.asset.nas-auto-mount.helper-path=${HELPER}
delivery.asset.nas-auto-mount.timeout-ms=5000
delivery.asset.nas-auto-mount.cooldown-ms=1000
delivery.storage.objectification.queue-worker.enabled=false
delivery.storage.objectification.autopilot.initial-delay-ms=1000
delivery.storage.objectification.autopilot.interval-ms=1000
delivery.storage.objectification.minimum-free-bytes=1
delivery.storage.objectification.minimum-free-ratio=0.000001
delivery.notification.data-steward.enabled=false
delivery.visualization.blender.enabled=false
delivery.bim-lw.activation.worker=false
delivery.bim-lw.activation.retry=false
delivery.mobile.enabled=false
delivery.storage.minio.enabled=true
delivery.storage.minio.endpoint=http://minio:9000
delivery.storage.minio.access-key=${MINIO_ACCESS_KEY}
delivery.storage.minio.secret-key=${MINIO_SECRET_KEY}
delivery.storage.minio.default-bucket=nas-mount-isolated
EOF
  if [[ -n "${flyway_target}" ]]; then
    printf 'spring.flyway.target=%s\n' "${flyway_target}" >>"${CONFIG}"
  fi
  chmod 600 "${CONFIG}"
}

start_candidate() {
  : >"${LOG_FILE}"
  docker rm -f "${APP_CONTAINER}" >/dev/null 2>&1 || true
  docker run -d --name "${APP_CONTAINER}" --network "${NETWORK}" \
    -p "127.0.0.1:${CANDIDATE_PORT}:${CANDIDATE_PORT}" \
    -v "${APP_JAR}:/app/delivery-app.jar:ro" \
    -v "${TMP_DIR}:${TMP_DIR}" \
    "${APP_IMAGE}" java -Djava.io.tmpdir="${TMP_DIR}" -jar /app/delivery-app.jar \
    --spring.config.additional-location="file:${CONFIG}" >/dev/null
  wait_http
  docker logs "${APP_CONTAINER}" >"${LOG_FILE}" 2>&1 || true
  [[ -n "$(listener_pid "${CANDIDATE_PORT}")" ]]
}

stop_candidate() {
  docker logs "${APP_CONTAINER}" >"${LOG_FILE}" 2>&1 || true
  docker rm -f "${APP_CONTAINER}" >/dev/null 2>&1 || true
  PID=""
}

dump_candidate_logs() {
  docker logs --tail 160 "${APP_CONTAINER}" 2>/dev/null || tail -n 160 "${LOG_FILE}" 2>/dev/null || true
}

printf 'NAS auto-mount and reconciliation isolated acceptance\n'
[[ -f "${APP_JAR}" ]] || { fail "统一候选 JAR 不存在"; exit 1; }
[[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] || { fail "${CANDIDATE_PORT} 已被占用"; exit 1; }
FORMAL_BEFORE="$(formal_fingerprint)"
[[ "${FORMAL_BEFORE##*|}" == "UP" ]] || { fail "正式 8080 启动前不健康"; exit 1; }
pass "正式 8080 启动前健康且指纹已记录"

mkdir -p "${TMP_DIR}"
chmod 700 "${TMP_DIR}"
cat >"${HELPER}" <<EOF
#!/bin/sh
set -eu
mkdir -p '${MOUNT_ROOT}/incoming'
printf 'isolated NAS fixture\n' >'${MOUNT_ROOT}/incoming/new-file.pdf'
EOF
chmod 700 "${HELPER}"

docker network create "${NETWORK}" >/dev/null
docker run -d --name "${MYSQL_CONTAINER}" --network "${NETWORK}" \
  --network-alias mysql \
  -e MYSQL_ROOT_PASSWORD="${MYSQL_PASSWORD}" -e MYSQL_DATABASE=delivery_isolated \
  -p 127.0.0.1::3306 "${MYSQL_IMAGE}" \
  --character-set-server=utf8mb4 --collation-server=utf8mb4_unicode_ci >/dev/null
docker run -d --name "${MINIO_CONTAINER}" --network "${NETWORK}" --network-alias minio \
  -e MINIO_ROOT_USER="${MINIO_ACCESS_KEY}" -e MINIO_ROOT_PASSWORD="${MINIO_SECRET_KEY}" \
  -p 127.0.0.1::9000 "${MINIO_IMAGE}" server /data >/dev/null
MYSQL_PORT="$(docker port "${MYSQL_CONTAINER}" 3306/tcp | sed -E 's/.*:([0-9]+)$/\1/')"
MINIO_PORT="$(docker port "${MINIO_CONTAINER}" 9000/tcp | sed -E 's/.*:([0-9]+)$/\1/')"
wait_mysql || { fail "一次性 MySQL 8.4 未就绪"; exit 1; }
for _ in {1..90}; do
  curl -fsS --connect-timeout 1 --max-time 2 "http://127.0.0.1:${MINIO_PORT}/minio/health/live" \
    >/dev/null 2>&1 && break
  sleep 1
done
curl -fsS --connect-timeout 1 --max-time 2 "http://127.0.0.1:${MINIO_PORT}/minio/health/live" \
  >/dev/null || { fail "一次性 MinIO 未就绪"; exit 1; }
docker run --rm --network "${NETWORK}" --entrypoint /bin/sh "${MC_IMAGE}" -c "
  mc alias set isolated http://minio:9000 '${MINIO_ACCESS_KEY}' '${MINIO_SECRET_KEY}' >/dev/null &&
  mc mb --ignore-existing isolated/nas-mount-isolated >/dev/null
"
pass "一次性 MySQL 8.4 与 MinIO 已就绪"

write_config false false 59
start_candidate || { dump_candidate_logs >&2; fail "18184 fresh V1→V59 候选启动失败"; exit 1; }
[[ "$(mysql_exec "SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1;")" == "59" ]] \
  || { fail "fresh V1→V59 迁移异常"; exit 1; }
pass "18184 fresh V1→V59 预迁移健康"
stop_candidate

write_config false false
start_candidate || { dump_candidate_logs >&2; fail "18184 V59→latest 迁移候选启动失败"; exit 1; }
LATEST_MIGRATION="$(mysql_exec "SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1;")"
FAILED_MIGRATIONS="$(mysql_exec "SELECT COUNT(1) FROM flyway_schema_history WHERE success=0;")"
[[ -n "${LATEST_MIGRATION}" && "${FAILED_MIGRATIONS}" == "0" ]] \
  || { fail "fresh Flyway 迁移异常"; exit 1; }
pass "18184 fresh V1→V${LATEST_MIGRATION} 健康，Flyway 失败为 0"
stop_candidate

mysql_exec "
  INSERT INTO core_projects (
    code, name, industry_type, status, asset_status, asset_source,
    created_by, updated_by, deleted
  ) VALUES (
    'NAS-AUTO-${RUN_ID}', 'NAS 自动挂载验收项目', 'BUILDING_MEP', 'ACTIVE',
    'ACTIVE', 'NAS_SYNC', 1, 1, 0
  );
  SET @project_id = LAST_INSERT_ID();
  INSERT INTO data_asset_project_path_mappings (
    project_id, provider_code, nas_path, match_strategy, enabled, sort_order,
    remark, created_by, updated_by, deleted
  ) VALUES (
    @project_id, 'NAS', '${MOUNT_ROOT}', 'PREFIX', 1, 0,
    'NAS_AUTO_MOUNT_ISOLATED', 1, 1, 0
  );
  INSERT INTO core_user_project_roles (
    user_id, project_id, role_id, grant_source, created_by, updated_by, deleted
  )
  SELECT 1, @project_id, role.id, 'MANUAL', 1, 1, 0
  FROM core_roles role
  WHERE role.code='PROJECT_ADMIN' AND role.deleted=0;
  INSERT INTO data_asset_scan_tasks (
    root_code, root_path, project_id, project_code, \`recursive\`, extensions,
    status, progress_message, created_at, updated_at, created_by, updated_by, deleted
  ) VALUES (
    'HOURLY_PATROL_STALE', '${MOUNT_ROOT}', @project_id, 'NAS-AUTO-${RUN_ID}', 1,
    'pdf', 'PENDING', 'stale isolated fixture',
    DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 2 HOUR),
    DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 2 HOUR), 1, 1, 0
  );
  UPDATE data_objectification_autopilot
  SET autopilot_status='RUNNING', operator_user_id=1, pause_reason=NULL
  WHERE id=1;
" >/dev/null
PROJECT_ID="$(mysql_exec "SELECT id FROM core_projects WHERE code='NAS-AUTO-${RUN_ID}';")"
MAPPING_ID="$(mysql_exec "SELECT id FROM data_asset_project_path_mappings WHERE project_id=${PROJECT_ID};")"

write_config true true
start_candidate || { dump_candidate_logs >&2; fail "18184 自动挂载候选启动失败"; exit 1; }
wait_sql_equals "SELECT COUNT(1) FROM data_asset_scan_tasks WHERE project_id=${PROJECT_ID} AND status='SUCCEEDED';" "1" 180 \
  || { dump_candidate_logs >&2; fail "挂载恢复后未完成首次巡检"; exit 1; }
[[ -f "${MOUNT_ROOT}/incoming/new-file.pdf" ]] || { fail "假挂载助手未恢复临时 NAS"; exit 1; }
[[ "$(mysql_exec "SELECT COUNT(1) FROM data_asset_scan_tasks WHERE project_id=${PROJECT_ID} AND failure_reason='SCAN_LEASE_EXPIRED';")" == "1" ]] \
  || { fail "过期巡检未按租约回收"; exit 1; }
[[ "$(mysql_exec "SELECT COUNT(1) FROM data_file_source_bindings WHERE project_id=${PROJECT_ID} AND deleted=0;")" == "1" ]] \
  || { fail "新 NAS 文件未进入统一 source binding 台账"; exit 1; }
FILE_ID="$(mysql_exec "SELECT file_id FROM data_file_source_bindings WHERE project_id=${PROJECT_ID} AND deleted=0 LIMIT 1;")"
ASSET_UUID="$(mysql_exec "SELECT asset_uuid FROM data_file_resources WHERE id=${FILE_ID};")"
[[ -n "${FILE_ID}" && -n "${ASSET_UUID}" ]] || { fail "稳定文件身份未创建"; exit 1; }
pass "自动挂载恢复、过期租约回收与新 NAS 文件首次收录通过"

mysql_exec "
  UPDATE data_file_source_bindings
  SET last_seen_at=DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 2 MINUTE)
  WHERE project_id=${PROJECT_ID} AND deleted=0;
  UPDATE data_asset_project_path_mappings
  SET last_patrol_attempt_at=DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 2 MINUTE),
      last_patrol_completed_at=DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 2 MINUTE)
  WHERE id=${MAPPING_ID};
  UPDATE data_asset_scan_tasks
  SET completed_at=DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 2 MINUTE),
      updated_at=DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 2 MINUTE)
  WHERE project_id=${PROJECT_ID} AND status='SUCCEEDED';
" >/dev/null
wait_sql_equals "SELECT COUNT(1) FROM data_file_source_bindings WHERE project_id=${PROJECT_ID} AND stable_observation_count>=2 AND content_state='NEW_CONTENT_READY' AND deleted=0;" "1" 180 \
  || { dump_candidate_logs >&2; fail "新文件第二次稳定观察未完成"; exit 1; }
wait_sql_equals "SELECT COUNT(DISTINCT job.id) FROM data_objectification_jobs job JOIN data_objectification_job_items item ON item.job_id=job.id AND item.deleted=0 WHERE item.project_id=${PROJECT_ID} AND job.autopilot_managed=1 AND job.deleted=0;" "1" 120 \
  || { dump_candidate_logs >&2; fail "稳定新文件未进入现有对象化队列"; exit 1; }
[[ "$(mysql_exec "SELECT file_id FROM data_file_source_bindings WHERE project_id=${PROJECT_ID} AND stable_observation_count>=2 AND deleted=0;")" == "${FILE_ID}" ]] \
  || { fail "第二次观察改变了稳定文件身份"; exit 1; }
pass "新文件两次稳定观察后复用现有对象化队列，fileId/assetUuid 保持稳定"

printf '0123456789abcdef' >"${TMP_DIR}/range.bin"
docker run --rm --network "${NETWORK}" -v "${TMP_DIR}:/work:ro" --entrypoint /bin/sh \
  "${MC_IMAGE}" -c "
    mc alias set isolated http://minio:9000 '${MINIO_ACCESS_KEY}' '${MINIO_SECRET_KEY}' >/dev/null &&
    mc cp /work/range.bin isolated/nas-mount-isolated/range.bin >/dev/null &&
    test \"\$(mc cat --offset 4 isolated/nas-mount-isolated/range.bin | cut -c1-4)\" = '4567'
  "
pass "一次性 MinIO 对象写入与 Range 读取通过"

docker logs "${APP_CONTAINER}" >"${LOG_FILE}" 2>&1 || true
if rg -n '(password|secret|token|smb://|nas://)' "${LOG_FILE}" \
  | rg -v '(password authentication|generated security password|PropertySource|secret-key)' >/dev/null; then
  fail "候选日志出现敏感定位或凭据字段"
  exit 1
fi
pass "候选日志未暴露 SMB 凭据、NAS URI、bucket 或 object key"

stop_candidate
[[ -z "$(listener_pid "${CANDIDATE_PORT}")" ]] || { fail "18184 候选未停止"; exit 1; }
pass "18184 候选已停止，隔离资源进入清理"
