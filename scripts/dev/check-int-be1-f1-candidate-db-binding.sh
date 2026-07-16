#!/usr/bin/env bash
# INT-BE-1-F1: legacy regression candidate database binding and fail-closed guard.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
BASE_URL="${BASE_URL:-http://127.0.0.1:18184}"
STATE_DIR="${INT_BE1_STATE_DIR:-/tmp/delivery-int-be1-runtime}"
STATE_FILE="${INT_BE1_STATE_FILE:-${STATE_DIR}/state.env}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_ROOT_USER="${DB_ROOT_USER:-root}"
DB_ROOT_PASSWORD="${DB_ROOT_PASSWORD:-root123}"
FORMAL_DB="${FORMAL_DB:-delivery_platform}"
REAL_GOVERNANCE_PROJECT_ID="${REAL_GOVERNANCE_PROJECT_ID:-518}"

PASS=0
FAIL=0
TMP_DIR="$(mktemp -d /tmp/delivery-int-be1-f1.XXXXXX)"
SCRIPTS=(
  "scripts/dev/check-m3y2a-ledger-governance-draft.sh"
  "scripts/dev/check-m3g8-object-first-read-fallback.sh"
  "scripts/dev/check-phase2-batch4-file-access.sh"
)

cleanup() {
  rm -rf "${TMP_DIR}"
}
trap cleanup EXIT

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

mysql_root_server_exec() {
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_ROOT_USER}" -N -B -e "$1"
}

mysql_root_exec() {
  docker exec -e MYSQL_PWD="${DB_ROOT_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_ROOT_USER}" -N -B "$1" -e "$2"
}

formal_flyway_summary() {
  mysql_root_exec "${FORMAL_DB}" "
    SELECT CONCAT(COUNT(1), ':', MAX(CAST(version AS UNSIGNED)), ':',
      SHA2(GROUP_CONCAT(CONCAT_WS('|', installed_rank, version, script, checksum, success)
        ORDER BY installed_rank SEPARATOR '||'), 256))
    FROM flyway_schema_history
    WHERE version IS NOT NULL;
  "
}

formal_business_snapshot() {
  {
    mysql_root_exec "${FORMAL_DB}" "SELECT CONCAT('core_projects|', COUNT(1)) FROM core_projects;"
    mysql_root_exec "${FORMAL_DB}" "SELECT CONCAT('core_users|', COUNT(1)) FROM core_users;"
    mysql_root_exec "${FORMAL_DB}" "SELECT CONCAT('data_file_resources|', COUNT(1)) FROM data_file_resources;"
    mysql_root_exec "${FORMAL_DB}" "SELECT CONCAT('data_storage_objects|', COUNT(1)) FROM data_storage_objects;"
    mysql_root_exec "${FORMAL_DB}" "SELECT CONCAT('collab_project_spaces|', COUNT(1)) FROM collab_project_spaces;"
    mysql_root_exec "${FORMAL_DB}" "SELECT CONCAT('collab_project_members|', COUNT(1)) FROM collab_project_members;"
    mysql_root_exec "${FORMAL_DB}" "SELECT CONCAT('collab_member_roles|', COUNT(1)) FROM collab_member_roles;"
    mysql_root_exec "${FORMAL_DB}" "SELECT CONCAT('collab_roles|', COUNT(1)) FROM collab_roles;"
    mysql_root_exec "${FORMAL_DB}" "SELECT CONCAT('governance_518_active|', COUNT(1)) FROM data_storage_reconciliation_batches WHERE project_id=${REAL_GOVERNANCE_PROJECT_ID} AND status IN ('DRAFT','IN_REVIEW');"
  } | shasum -a 256 | awk '{print $1}'
}

formal_runtime_fingerprint() {
  local pid jar sha
  pid="$(lsof -nP -tiTCP:8080 -sTCP:LISTEN 2>/dev/null | head -n 1 || true)"
  jar=""
  sha=""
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
    pass
PY
)"
  fi
  if [[ -n "${jar}" && -f "${jar}" ]]; then
    sha="$(shasum -a 256 "${jar}" | awk '{print $1}')"
  fi
  printf '%s|%s|%s' "${pid}" "${jar}" "${sha}"
}

assert_formal_unchanged() {
  local label="$1"
  if [[ "$(formal_business_snapshot)" == "${FORMAL_SNAPSHOT_BEFORE}" \
    && "$(formal_flyway_summary)" == "${FORMAL_FLYWAY_BEFORE}" \
    && "$(formal_runtime_fingerprint)" == "${FORMAL_RUNTIME_BEFORE}" ]]; then
    pass "${label}未改变正式数据库或 8080 指纹"
  else
    fail "${label}改变了正式数据库或 8080 指纹"
  fi
}

run_expected_guard_failure() {
  local label="$1"
  shift
  local log_file="${TMP_DIR}/guard-${PASS}-${FAIL}.log"
  if "$@" >"${log_file}" 2>&1; then
    fail "${label}未被 fail-closed 门禁拒绝"
  elif grep -Fq 'INT-BE-1 candidate database guard refused to run:' "${log_file}"; then
    pass "${label}在业务脚本启动前被门禁拒绝"
  else
    fail "${label}虽失败但未命中候选数据库门禁"
  fi
}

printf 'INT-BE-1-F1 candidate database binding guard\n'
cd "${ROOT_DIR}"

if [[ ! -f "${STATE_FILE}" || -L "${STATE_FILE}" || "$(stat -f '%Lp' "${STATE_FILE}" 2>/dev/null || stat -c '%a' "${STATE_FILE}")" != "600" ]]; then
  fail "候选 0600 状态文件不存在或不安全"
  printf '\nINT-BE-1-F1 result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  exit 1
fi
# shellcheck disable=SC1090
source "${STATE_FILE}"
if [[ -n "${CANDIDATE_PID:-}" ]] \
  && kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1 \
  && lsof -nP -tiTCP:"${CANDIDATE_PORT}" -sTCP:LISTEN 2>/dev/null | grep -Fxq "${CANDIDATE_PID}"; then
  pass "候选 PID 与监听端口有效"
else
  fail "候选 PID 或监听端口失效"
  printf '\nINT-BE-1-F1 result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
  exit 1
fi

for script in "${SCRIPTS[@]}"; do
  guard_line="$(rg -n '^int_be1_bind_candidate_db$' "${script}" | cut -d: -f1 | head -n 1)"
  trap_line="$(rg -n '^trap .* EXIT$' "${script}" | cut -d: -f1 | head -n 1)"
  if [[ -n "${guard_line}" && -n "${trap_line}" && "${guard_line}" -lt "${trap_line}" ]]; then
    pass "${script} 在 EXIT trap 前执行候选门禁"
  else
    fail "${script} 的候选门禁顺序不安全"
  fi
done
if ! rg -n -- '-p"?\$\{DB_PASSWORD\}' "${SCRIPTS[@]}" >/dev/null; then
  pass "三支旧回归不再通过 mysql 命令参数传递密码"
else
  fail "旧回归仍通过 mysql 命令参数传递密码"
fi

FORMAL_SNAPSHOT_BEFORE="$(formal_business_snapshot)"
FORMAL_FLYWAY_BEFORE="$(formal_flyway_summary)"
FORMAL_RUNTIME_BEFORE="$(formal_runtime_fingerprint)"
if [[ "${FORMAL_SNAPSHOT_BEFORE}" == "${FORMAL_DB_SNAPSHOT:-}" \
  && "${FORMAL_FLYWAY_BEFORE}" == "${FORMAL_FLYWAY_SUMMARY:-}" ]]; then
  pass "F1 负向测试前正式数据库与候选启动基线一致"
else
  fail "F1 负向测试前正式数据库已偏离候选启动基线"
fi

for script in "${SCRIPTS[@]}"; do
  run_expected_guard_failure "${script} 显式指向正式 schema" \
    env BASE_URL="${BASE_URL}" DB_NAME="${FORMAL_DB}" bash "${script}"
  assert_formal_unchanged "${script} 正式 schema 负向测试"
done

MISSING_STATE_FILE="${TMP_DIR}/missing-state.env"
for script in "${SCRIPTS[@]}"; do
  run_expected_guard_failure "${script} 缺少候选状态文件" \
    env BASE_URL="${BASE_URL}" INT_BE1_STATE_FILE="${MISSING_STATE_FILE}" bash "${script}"
  assert_formal_unchanged "${script} 缺状态负向测试"
done

UNSAFE_STATE_FILE="${TMP_DIR}/unsafe-state.env"
cp "${STATE_FILE}" "${UNSAFE_STATE_FILE}"
chmod 644 "${UNSAFE_STATE_FILE}"
run_expected_guard_failure "不安全状态文件权限" \
  env BASE_URL="${BASE_URL}" INT_BE1_STATE_FILE="${UNSAFE_STATE_FILE}" \
    bash scripts/dev/check-m3g8-object-first-read-fallback.sh

DEAD_STATE_FILE="${TMP_DIR}/dead-state.env"
cp "${STATE_FILE}" "${DEAD_STATE_FILE}"
printf 'CANDIDATE_PID=99999999\n' >>"${DEAD_STATE_FILE}"
chmod 600 "${DEAD_STATE_FILE}"
run_expected_guard_failure "失效候选 PID" \
  env BASE_URL="${BASE_URL}" INT_BE1_STATE_FILE="${DEAD_STATE_FILE}" \
    bash scripts/dev/check-m3g8-object-first-read-fallback.sh

run_expected_guard_failure "显式 root 账号越过受限账号" \
  env BASE_URL="${BASE_URL}" DB_USER=root bash scripts/dev/check-m3g8-object-first-read-fallback.sh

if docker exec -e MYSQL_PWD="${CANDIDATE_PASSWORD}" "${CANDIDATE_DB_CONTAINER}" \
  mysql --default-character-set=utf8mb4 -u"${CANDIDATE_USER}" -N -B \
    "${CANDIDATE_SCHEMA}" -e 'SELECT 1;' >/dev/null 2>&1 \
  && ! docker exec -e MYSQL_PWD="${CANDIDATE_PASSWORD}" "${CANDIDATE_DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${CANDIDATE_USER}" -N -B \
      "${CANDIDATE_FORMAL_SCHEMA}" -e 'SELECT 1;' >/dev/null 2>&1; then
  pass "候选受限账号可访问隔离 schema 且不能访问正式 schema"
else
  fail "候选受限账号权限边界不符合要求"
fi
assert_formal_unchanged "全部 fail-closed 负向测试"

printf '\nINT-BE-1-F1 result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
