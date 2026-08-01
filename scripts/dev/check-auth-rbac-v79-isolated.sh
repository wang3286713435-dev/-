#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
RUN_ID="$(date +%Y%m%d%H%M%S)_$$_${RANDOM}"
CONTAINER="delivery-auth-rbac-v79-mysql-${RUN_ID}"
FRESH_DB="auth_rbac_v79_fresh_${RUN_ID}"
UPGRADE_DB="auth_rbac_v79_upgrade_${RUN_ID}"
DB_USER="auth_rbac_v79_$$_${RANDOM}"
ROOT_PASSWORD="$(openssl rand -hex 24)"
DB_PASSWORD="$(openssl rand -hex 24)"
RUNTIME_DIR="$(mktemp -d /tmp/auth-rbac-v79.XXXXXX)"

cleanup() {
  local exit_code=$?
  trap - EXIT INT TERM
  docker rm -f "${CONTAINER}" >/dev/null 2>&1 || true
  rm -rf "${RUNTIME_DIR}"
  exit "${exit_code}"
}
trap cleanup EXIT INT TERM

mysql_root() {
  docker exec -e MYSQL_PWD="${ROOT_PASSWORD}" "${CONTAINER}" \
    mysql --default-character-set=utf8mb4 -uroot -N -B -e "$1"
}

printf 'AUTH-RBAC V79 isolated migration gate\n'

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
  printf 'MySQL 8.4 did not become ready\n' >&2
  exit 1
fi

mysql_root "
  CREATE DATABASE \`${FRESH_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE DATABASE \`${UPGRADE_DB}\`
    CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
  CREATE USER '${DB_USER}'@'%' IDENTIFIED BY '${DB_PASSWORD}';
  GRANT ALL PRIVILEGES ON \`${FRESH_DB}\`.* TO '${DB_USER}'@'%';
  GRANT ALL PRIVILEGES ON \`${UPGRADE_DB}\`.* TO '${DB_USER}'@'%';
"

DB_PORT="$(
  docker port "${CONTAINER}" 3306/tcp \
    | sed -nE 's#.*:([0-9]+)$#\1#p' \
    | head -1
)"
JDBC_SUFFIX='?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8'
export AUTH_RBAC_V79_FRESH_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${FRESH_DB}${JDBC_SUFFIX}"
export AUTH_RBAC_V79_UPGRADE_URL="jdbc:mysql://127.0.0.1:${DB_PORT}/${UPGRADE_DB}${JDBC_SUFFIX}"
export AUTH_RBAC_V79_TEST_USERNAME="${DB_USER}"
export AUTH_RBAC_V79_TEST_PASSWORD="${DB_PASSWORD}"

"${BACKEND_DIR}/mvnw" -f "${BACKEND_DIR}/pom.xml" \
  -pl delivery-app -am \
  -Dtest=UnifiedAuthorizationV79MigrationContractTest,UnifiedAuthorizationV79MigrationMysqlIntegrationTest,AuthorizationChangeTokenServiceTest,AuthorizationChangeApplicationServiceTest,AuthorizationChangeControllerContractTest,ProjectAuthorizationApplicationServiceTest,PermissionRepositoryTest,SystemRoleApplicationServiceTest,SystemRoleRepositoryContractTest,EmployeeManagementMultiRoleApplicationServiceTest \
  -Dsurefire.failIfNoSpecifiedTests=false test

for database in "${FRESH_DB}" "${UPGRADE_DB}"; do
  result="$(mysql_root "
    SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 0))
    FROM \`${database}\`.flyway_schema_history
    WHERE version IS NOT NULL;
  ")"
  if [[ "${result}" != '79:0' ]]; then
    printf '%s did not finish cleanly at V79: %s\n' "${database}" "${result}" >&2
    exit 1
  fi
done

printf 'AUTH-RBAC V79 gate passed: fresh=V79, upgrade=V78->V79\n'
