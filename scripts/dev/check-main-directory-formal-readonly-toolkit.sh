#!/usr/bin/env bash
# Isolated MySQL 8.4 acceptance for the MAIN-DIRECTORY formal read-only
# fingerprint toolkit. This script never connects to the formal database.
set -Eeuo pipefail
set +x
umask 077

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
ACCOUNT_SCRIPT="${ROOT_DIR}/scripts/dev/main-directory-formal-readonly-account.sh"
FINGERPRINT_HELPER="${ROOT_DIR}/scripts/dev/main-directory-formal-readonly-fingerprint.sh"
DOCKER_BIN="${DOCKER_BIN:-$(command -v docker || true)}"
MYSQL_IMAGE="${MYSQL_IMAGE:-mysql:8.4}"

RUN_ID="mdro-$$_${RANDOM}_${RANDOM}"
SAFE_RUN_ID="${RUN_ID//[^A-Za-z0-9]/}"
CONTAINER="zhuoyu-main-directory-ro-${SAFE_RUN_ID}"
DATABASE="delivery_main_directory_ro_${SAFE_RUN_ID}"
READONLY_USER="md_fingerprint_${SAFE_RUN_ID:0:10}"
RUNTIME_DIR="/tmp/zhuoyu-main-directory-ro-${SAFE_RUN_ID}"
ROOT_PASSWORD=""
READONLY_PASSWORD=""
ADMIN_CONFIG="${RUNTIME_DIR}/admin.conf"
READONLY_CONFIG="${RUNTIME_DIR}/readonly.conf"
PASS=0
FAIL=0
CONTAINER_CREATED=false

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

cleanup() {
  if [[ "${CONTAINER_CREATED}" == "true" ]]; then
    "${DOCKER_BIN}" rm -f "${CONTAINER}" >/dev/null 2>&1 || true
  fi
  rm -rf -- "${RUNTIME_DIR}"
}
trap cleanup EXIT INT TERM

die() {
  fail "$1"
  exit 1
}

mysql_root() {
  MYSQL_PWD="${ROOT_PASSWORD}" "${DOCKER_BIN}" exec -i -e MYSQL_PWD \
    "${CONTAINER}" mysql --protocol=SOCKET --default-character-set=utf8mb4 \
    --batch --raw --skip-column-names -uroot "$@"
}

wait_for_mysql() {
  local attempt
  for attempt in $(seq 1 90); do
    if mysql_root -e 'SELECT 1' >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  return 1
}

write_configs() {
  cat >"${ADMIN_CONFIG}" <<EOF
schemaVersion=MAIN_DIRECTORY_FORMAL_ADMIN_CONFIG_V1
transport=DOCKER_EXEC_SOCKET
dockerBin=${DOCKER_BIN}
containerName=${CONTAINER}
database=${DATABASE}
username=root
accountHost=localhost
password=${ROOT_PASSWORD}
EOF
  cat >"${READONLY_CONFIG}" <<EOF
schemaVersion=MAIN_DIRECTORY_FORMAL_READONLY_CONFIG_V1
transport=DOCKER_EXEC_SOCKET
dockerBin=${DOCKER_BIN}
containerName=${CONTAINER}
database=${DATABASE}
username=${READONLY_USER}
accountHost=localhost
password=${READONLY_PASSWORD}
EOF
  chmod 600 "${ADMIN_CONFIG}" "${READONLY_CONFIG}"
}

seed_schema() {
  mysql_root <<SQL
CREATE DATABASE \`${DATABASE}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE \`${DATABASE}\`;
CREATE TABLE flyway_schema_history (
  installed_rank INT NOT NULL PRIMARY KEY,
  version VARCHAR(50), description VARCHAR(200) NOT NULL,
  type VARCHAR(20) NOT NULL, script VARCHAR(1000) NOT NULL,
  checksum INT, installed_by VARCHAR(100) NOT NULL,
  installed_on TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  execution_time INT NOT NULL, success TINYINT(1) NOT NULL
);
CREATE TABLE core_audit_logs (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NULL,
  module_code VARCHAR(64) NOT NULL,
  action_code VARCHAR(128) NOT NULL,
  target_type VARCHAR(64) NOT NULL,
  target_id VARCHAR(128) NULL,
  operator_id BIGINT NULL,
  trace_id VARCHAR(64) NULL,
  details_json JSON NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE core_projects (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);
CREATE TABLE core_users LIKE core_projects;
CREATE TABLE data_file_resources LIKE core_projects;
CREATE TABLE data_nas_directory_records LIKE core_projects;
CREATE TABLE data_project_storage_workspaces LIKE core_projects;
CREATE TABLE core_roles LIKE core_projects;
INSERT INTO flyway_schema_history
  (installed_rank, version, description, type, script, checksum, installed_by, execution_time, success)
VALUES
  (1, '1', 'init', 'SQL', 'V1__init.sql', 101, 'fixture', 1, 1),
  (2, '81', 'latest', 'SQL', 'V81__latest.sql', 181, 'fixture', 2, 1);
INSERT INTO core_audit_logs(
  project_id, module_code, action_code, target_type, target_id,
  operator_id, trace_id, details_json
) VALUES (
  1, 'fixture', 'fixture.readonly', 'FIXTURE', 'fixture-1',
  1, '00000000000000000000000000000001', JSON_OBJECT('outcome', 'FIXTURE')
);
INSERT INTO core_projects VALUES (1, CURRENT_TIMESTAMP);
INSERT INTO core_users VALUES (1, CURRENT_TIMESTAMP);
INSERT INTO data_file_resources VALUES (1, CURRENT_TIMESTAMP);
INSERT INTO data_nas_directory_records VALUES (1, CURRENT_TIMESTAMP);
INSERT INTO data_project_storage_workspaces VALUES (1, CURRENT_TIMESTAMP);
SQL
}

assert_valid_payload() {
  PAYLOAD="$1" EXPECTED_USER="${READONLY_USER}" EXPECTED_DB="${DATABASE}" python3 - <<'PY'
import json
import os
import re

payload = json.loads(os.environ["PAYLOAD"])
expected_keys = {
    "schemaVersion", "principalMode", "authenticatedPrincipal",
    "effectivePrincipal", "principalIsRoot", "sessionReadOnly",
    "requiredObjectsCovered", "missingRequiredObjects",
    "prohibitedPrivileges", "normalizedGrants", "flywayMaxVersion",
    "flywayFailedCount", "flywaySha256", "businessSha256", "grantsSha256",
    "auditBoundaryId", "auditMaxId", "auditAutoIncrement",
    "auditPrefixCount", "auditPrefixSha256", "auditDeltaCount",
    "auditDeltaAllowedCount", "auditDeltaUnexpectedCount",
    "auditDeltaMinId", "auditDeltaMaxId", "auditDeltaGapCount",
    "auditDeltaSha256", "auditAttribution",
}
assert set(payload) == expected_keys, sorted(set(payload) ^ expected_keys)
assert payload["schemaVersion"] == "MAIN_DIRECTORY_FORMAL_READONLY_V3"
assert payload["principalMode"] == "SELECT_ONLY_VERIFIED"
assert payload["authenticatedPrincipal"].split("@", 1)[0] == os.environ["EXPECTED_USER"]
assert payload["effectivePrincipal"] == os.environ["EXPECTED_USER"] + "@localhost"
assert payload["principalIsRoot"] is False
assert payload["sessionReadOnly"] is True
assert payload["requiredObjectsCovered"] is True
assert payload["missingRequiredObjects"] == []
assert payload["prohibitedPrivileges"] == []
assert payload["flywayMaxVersion"] == "81"
assert payload["flywayFailedCount"] == 0
expected_grants = [
    "core_audit_logs:SELECT",
    "core_projects:SELECT",
    "core_users:SELECT",
    "data_file_resources:SELECT",
    "data_nas_directory_records:SELECT",
    "data_project_storage_workspaces:SELECT",
    "flyway_schema_history:SELECT",
]
assert payload["normalizedGrants"] == expected_grants
for key in (
    "flywaySha256", "businessSha256", "grantsSha256",
    "auditPrefixSha256", "auditDeltaSha256",
):
    assert re.fullmatch(r"[0-9a-f]{64}", payload[key]), key
for key in (
    "auditBoundaryId", "auditMaxId", "auditAutoIncrement",
    "auditPrefixCount", "auditDeltaCount", "auditDeltaAllowedCount",
    "auditDeltaUnexpectedCount", "auditDeltaGapCount",
):
    assert isinstance(payload[key], int) and payload[key] >= 0, key
assert payload["auditBoundaryId"] == payload["auditMaxId"] == 1
assert payload["auditAutoIncrement"] >= 2
assert payload["auditPrefixCount"] == 1
assert payload["auditDeltaCount"] == 0
assert payload["auditDeltaAllowedCount"] == 0
assert payload["auditDeltaUnexpectedCount"] == 0
assert payload["auditDeltaMinId"] is None
assert payload["auditDeltaMaxId"] is None
assert payload["auditAttribution"] == "NO_AUDIT_DELTA"
PY
}

run_fingerprint() {
  local audit_after_id="${1:-}"
  FORMAL_READONLY_CONFIG_FILE="${READONLY_CONFIG}" \
  FORMAL_READONLY_REQUIRED_PRINCIPAL="${READONLY_USER}@localhost" \
  FORMAL_READONLY_AUDIT_AFTER_ID="${audit_after_id}" \
    "${FINGERPRINT_HELPER}"
}

assert_allowed_refresh_transition() {
  BEFORE_PAYLOAD="$1" AFTER_PAYLOAD="$2" python3 -I - <<'PY'
import json
import os

before = json.loads(os.environ["BEFORE_PAYLOAD"])
after = json.loads(os.environ["AFTER_PAYLOAD"])
assert after["auditBoundaryId"] == before["auditMaxId"]
assert after["auditPrefixCount"] == before["auditPrefixCount"]
assert after["auditPrefixSha256"] == before["auditPrefixSha256"]
assert after["auditDeltaCount"] == 1
assert after["auditDeltaAllowedCount"] == 1
assert after["auditDeltaUnexpectedCount"] == 0
assert after["auditDeltaGapCount"] == 0
assert after["auditAttribution"] == "ALLOWED_MOBILE_REFRESH_ONLY"
assert after["businessSha256"] == before["businessSha256"]
assert after["flywaySha256"] == before["flywaySha256"]
assert after["grantsSha256"] == before["grantsSha256"]
PY
}

assert_unexpected_audit_transition() {
  BEFORE_PAYLOAD="$1" AFTER_PAYLOAD="$2" python3 -I - <<'PY'
import json
import os

before = json.loads(os.environ["BEFORE_PAYLOAD"])
after = json.loads(os.environ["AFTER_PAYLOAD"])
assert after["auditBoundaryId"] == before["auditMaxId"]
assert after["auditPrefixSha256"] == before["auditPrefixSha256"]
assert after["auditDeltaCount"] >= 1
assert after["auditDeltaUnexpectedCount"] >= 1
assert after["auditAttribution"] == "UNEXPECTED_AUDIT_DELTA"
PY
}

assert_readonly_denied() {
  local label="$1" sql="$2"
  if MYSQL_PWD="${READONLY_PASSWORD}" "${DOCKER_BIN}" exec -i -e MYSQL_PWD \
    "${CONTAINER}" mysql --protocol=SOCKET -u"${READONLY_USER}" "${DATABASE}" \
    -e "${sql}" >/dev/null 2>&1; then
    fail "只读账号错误获得 ${label} 权限"
  else
    pass "${label} 被数据库权限拒绝"
  fi
}

[[ -n "${DOCKER_BIN}" && -x "${DOCKER_BIN}" ]] || die "docker 不可用"
[[ -x "${ACCOUNT_SCRIPT}" ]] || die "账号工具尚未实现或不可执行"
[[ -x "${FINGERPRINT_HELPER}" ]] || die "指纹 helper 尚未实现或不可执行"
mkdir -m 700 -- "${RUNTIME_DIR}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
READONLY_PASSWORD="$(openssl rand -hex 32)"
write_configs

MYSQL_ROOT_PASSWORD="${ROOT_PASSWORD}" "${DOCKER_BIN}" run -d --rm --name "${CONTAINER}" \
  --label "com.zhuoyu.acceptance.run-id=${RUN_ID}" \
  --label "com.zhuoyu.acceptance.purpose=main-directory-formal-readonly" \
  -e MYSQL_ROOT_PASSWORD \
  "${MYSQL_IMAGE}" >/dev/null
CONTAINER_CREATED=true
wait_for_mysql || die "隔离 MySQL 8.4 未就绪"
seed_schema
pass "隔离 MySQL 8.4 夹具已建立，未发布端口"

if FORMAL_READONLY_CONFIG_FILE="${READONLY_CONFIG}" \
  FORMAL_DATABASE_ADMIN_CONFIG_FILE="${ADMIN_CONFIG}" \
  "${ACCOUNT_SCRIPT}" create --confirmed >/dev/null 2>&1; then
  fail "缺少正式变更批准变量时错误创建账号"
else
  pass "账号创建缺少双重确认时关闭失败"
fi

FORMAL_READONLY_CONFIG_FILE="${READONLY_CONFIG}" \
FORMAL_DATABASE_ADMIN_CONFIG_FILE="${ADMIN_CONFIG}" \
FORMAL_READONLY_MUTATION_APPROVED=true \
  "${ACCOUNT_SCRIPT}" create --confirmed >/dev/null
pass "最小 SELECT-only 账号已在隔离库创建"

payload="$(run_fingerprint)"
assert_valid_payload "${payload}"
pass "V3 单快照逐行指纹、只读会话、主体与授权覆盖通过"

audit_boundary="$(PAYLOAD="${payload}" python3 -I -c \
  'import json,os; print(json.loads(os.environ["PAYLOAD"])["auditMaxId"])')"
mysql_root "${DATABASE}" -e "
  INSERT INTO core_audit_logs(
    project_id, module_code, action_code, target_type, target_id,
    operator_id, trace_id, details_json
  ) VALUES (
    NULL, 'mobile', 'mobile.security.refresh', 'MOBILE_AUTH_ATTEMPT',
    'AbCdEf0123_-XYz9', NULL, '0123456789abcdef0123456789abcdef',
    JSON_OBJECT('outcome', 'SUCCESS')
  );
"
allowed_payload="$(run_fingerprint "${audit_boundary}")"
assert_allowed_refresh_transition "${payload}" "${allowed_payload}"
[[ "${allowed_payload}" != *"AbCdEf0123_-XYz9"* \
  && "${allowed_payload}" != *"0123456789abcdef0123456789abcdef"* \
  && "${allowed_payload}" != *"mobile.security.refresh"* \
  && "${allowed_payload}" != *'"outcome"'* ]] \
  || die "V3 指纹泄露了原始审计标识或详情"
pass "合规移动会话续期只记脱敏增量摘要"

mysql_root "${DATABASE}" -e "
  INSERT INTO core_audit_logs(
    project_id, module_code, action_code, target_type, target_id,
    operator_id, trace_id, details_json
  ) VALUES (
    NULL, 'mobile', 'mobile.security.unknown', 'MOBILE_AUTH_ATTEMPT',
    'BcDeFg1234_-YZa0', NULL, '123456789abcdef0123456789abcdef0',
    JSON_OBJECT('outcome', 'SUCCESS')
  );
"
unexpected_payload="$(run_fingerprint "${audit_boundary}")"
assert_unexpected_audit_transition "${payload}" "${unexpected_payload}"
pass "未知审计增量被标记为 fail-closed"

business_before="$(PAYLOAD="${payload}" python3 -I -c \
  'import json,os; print(json.loads(os.environ["PAYLOAD"])["businessSha256"])')"
mysql_root "${DATABASE}" -e \
  "UPDATE core_projects SET updated_at='2030-01-01 00:00:00' WHERE id=1"
business_payload="$(run_fingerprint)"
business_after="$(PAYLOAD="${business_payload}" python3 -I -c \
  'import json,os; print(json.loads(os.environ["PAYLOAD"])["businessSha256"])')"
[[ "${business_before}" != "${business_after}" ]] \
  || die "行数和主键不变时的业务行修改未被逐行哈希捕获"
pass "业务逐行哈希捕获非结构聚合漂移"

mysql_root "${DATABASE}" -e \
  "UPDATE core_audit_logs SET action_code='fixture.changed' WHERE id=1"
prefix_payload="$(run_fingerprint "${audit_boundary}")"
PAYLOAD_BEFORE="${payload}" PAYLOAD_AFTER="${prefix_payload}" python3 -I - <<'PY'
import json
import os

before = json.loads(os.environ["PAYLOAD_BEFORE"])
after = json.loads(os.environ["PAYLOAD_AFTER"])
assert after["auditBoundaryId"] == before["auditMaxId"]
assert after["auditPrefixSha256"] != before["auditPrefixSha256"]
PY
pass "前置边界内的旧审计行漂移可被捕获"

if FORMAL_READONLY_CONFIG_FILE="${READONLY_CONFIG}" \
  FORMAL_READONLY_REQUIRED_PRINCIPAL="${READONLY_USER}@localhost" \
  FORMAL_READONLY_AUDIT_AFTER_ID='-1' \
  "${FINGERPRINT_HELPER}" >/dev/null 2>&1; then
  die "非法审计边界未被 helper 拒绝"
else
  pass "非法审计边界被关闭失败"
fi

assert_readonly_denied INSERT \
  "INSERT INTO core_projects VALUES (2, CURRENT_TIMESTAMP)"
assert_readonly_denied UPDATE \
  "UPDATE core_projects SET updated_at=CURRENT_TIMESTAMP WHERE id=1"
assert_readonly_denied DELETE \
  "DELETE FROM core_projects WHERE id=1"
assert_readonly_denied CREATE \
  "CREATE TABLE forbidden_write(id BIGINT PRIMARY KEY)"

mysql_root -e "GRANT SELECT ON \`${DATABASE}\`.\`core_roles\` TO '${READONLY_USER}'@'localhost'"
if FORMAL_READONLY_CONFIG_FILE="${READONLY_CONFIG}" \
  FORMAL_READONLY_REQUIRED_PRINCIPAL="${READONLY_USER}@localhost" \
  "${FINGERPRINT_HELPER}" >/dev/null 2>&1; then
  fail "额外表权限未被 helper 拒绝"
else
  pass "额外表权限被关闭失败"
fi
mysql_root -e "REVOKE SELECT ON \`${DATABASE}\`.\`core_roles\` FROM '${READONLY_USER}'@'localhost'"

mysql_root -e "REVOKE SELECT ON \`${DATABASE}\`.\`core_projects\` FROM '${READONLY_USER}'@'localhost'"
if FORMAL_READONLY_CONFIG_FILE="${READONLY_CONFIG}" \
  "${FINGERPRINT_HELPER}" >/dev/null 2>&1; then
  fail "缺少必需表权限未被 helper 拒绝"
else
  pass "缺少必需表权限被关闭失败"
fi
mysql_root -e "GRANT SELECT ON \`${DATABASE}\`.\`core_projects\` TO '${READONLY_USER}'@'localhost'"

cp "${READONLY_CONFIG}" "${RUNTIME_DIR}/unsafe.conf"
chmod 644 "${RUNTIME_DIR}/unsafe.conf"
if FORMAL_READONLY_CONFIG_FILE="${RUNTIME_DIR}/unsafe.conf" \
  "${FINGERPRINT_HELPER}" >/dev/null 2>&1; then
  fail "0644 配置未被拒绝"
else
  pass "非私有配置被拒绝"
fi
ln -s "${READONLY_CONFIG}" "${RUNTIME_DIR}/linked.conf"
if FORMAL_READONLY_CONFIG_FILE="${RUNTIME_DIR}/linked.conf" \
  "${FINGERPRINT_HELPER}" >/dev/null 2>&1; then
  fail "符号链接配置未被拒绝"
else
  pass "符号链接配置被拒绝"
fi

FORMAL_READONLY_CONFIG_FILE="${READONLY_CONFIG}" \
FORMAL_DATABASE_ADMIN_CONFIG_FILE="${ADMIN_CONFIG}" \
FORMAL_READONLY_MUTATION_APPROVED=true \
  "${ACCOUNT_SCRIPT}" revoke --confirmed >/dev/null
if MYSQL_PWD="${READONLY_PASSWORD}" "${DOCKER_BIN}" exec -i -e MYSQL_PWD \
  "${CONTAINER}" mysql --protocol=SOCKET -u"${READONLY_USER}" "${DATABASE}" \
  -e 'SELECT 1' >/dev/null 2>&1; then
  fail "撤销后账号仍可登录"
else
  pass "撤销仅删除目标只读账号"
fi

printf '\nMAIN-DIRECTORY formal read-only toolkit: PASS=%d FAIL=%d\n' "${PASS}" "${FAIL}"
[[ "${FAIL}" -eq 0 ]]
