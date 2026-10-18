#!/usr/bin/env bash
# Provision, verify or revoke the dedicated MAIN-DIRECTORY fingerprint account.
# Formal create/revoke requires both an approval environment variable and the
# explicit --confirmed argument. No formal action is performed by this file at
# install or test time.
set -Eeuo pipefail
set +x
umask 077

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
FINGERPRINT_HELPER="${MAIN_DIRECTORY_FINGERPRINT_HELPER:-${ROOT_DIR}/scripts/dev/main-directory-formal-readonly-fingerprint.sh}"
READONLY_CONFIG_FILE="${FORMAL_READONLY_CONFIG_FILE:-}"
ADMIN_CONFIG_FILE="${FORMAL_DATABASE_ADMIN_CONFIG_FILE:-}"
MODE="${1:-}"
CONFIRMATION="${2:-}"

die() {
  printf 'formal read-only account operation rejected: %s\n' "$1" >&2
  exit 1
}

require_private_config() {
  local path="$1"
  [[ "${path}" == /* && -f "${path}" && ! -L "${path}" ]] \
    || die "private config is required"
  FILE_TO_CHECK="${path}" python3 -I - <<'PY' \
    || die "private config owner or mode is invalid"
import os
import stat

info = os.lstat(os.environ["FILE_TO_CHECK"])
ok = (
    stat.S_ISREG(info.st_mode)
    and info.st_uid == os.getuid()
    and info.st_mode & 0o077 == 0
)
raise SystemExit(0 if ok else 1)
PY
}

parse_config() {
  local path="$1" expected_schema="$2" prefix="$3"
  local line key value
  local schema="" transport="" docker_bin="" container="" database=""
  local username="" account_host="" password=""
  local seen_schema=false seen_transport=false seen_docker=false
  local seen_container=false seen_database=false seen_username=false
  local seen_host=false seen_password=false

  require_private_config "${path}"
  while IFS= read -r line || [[ -n "${line}" ]]; do
    [[ -z "${line}" || "${line}" == \#* ]] && continue
    [[ "${line}" != *$'\r'* && "${line}" == *=* ]] \
      || die "config syntax is invalid"
    key="${line%%=*}"
    value="${line#*=}"
    [[ -n "${key}" && -n "${value}" ]] || die "config value is missing"
    case "${key}" in
      schemaVersion)
        [[ "${seen_schema}" == false ]] || die "duplicate config key"
        schema="${value}"; seen_schema=true ;;
      transport)
        [[ "${seen_transport}" == false ]] || die "duplicate config key"
        transport="${value}"; seen_transport=true ;;
      dockerBin)
        [[ "${seen_docker}" == false ]] || die "duplicate config key"
        docker_bin="${value}"; seen_docker=true ;;
      containerName)
        [[ "${seen_container}" == false ]] || die "duplicate config key"
        container="${value}"; seen_container=true ;;
      database)
        [[ "${seen_database}" == false ]] || die "duplicate config key"
        database="${value}"; seen_database=true ;;
      username)
        [[ "${seen_username}" == false ]] || die "duplicate config key"
        username="${value}"; seen_username=true ;;
      accountHost)
        [[ "${seen_host}" == false ]] || die "duplicate config key"
        account_host="${value}"; seen_host=true ;;
      password)
        [[ "${seen_password}" == false ]] || die "duplicate config key"
        password="${value}"; seen_password=true ;;
      *) die "unknown config key" ;;
    esac
  done <"${path}"

  [[ "${seen_schema}" == true && "${seen_transport}" == true \
    && "${seen_docker}" == true && "${seen_container}" == true \
    && "${seen_database}" == true && "${seen_username}" == true \
    && "${seen_host}" == true && "${seen_password}" == true ]] \
    || die "required config key is missing"
  [[ "${schema}" == "${expected_schema}" ]] || die "config schema is unsupported"
  [[ "${transport}" == "DOCKER_EXEC_SOCKET" ]] || die "transport is unsupported"
  [[ "${docker_bin}" == /* && -x "${docker_bin}" ]] || die "docker binary is invalid"
  [[ "${container}" =~ ^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$ ]] \
    || die "container name is invalid"
  [[ "${database}" =~ ^[A-Za-z][A-Za-z0-9_]{0,63}$ ]] \
    || die "database name is invalid"
  [[ "${username}" =~ ^[A-Za-z][A-Za-z0-9_]{2,31}$ ]] \
    || die "username is invalid"
  [[ "${account_host}" == "localhost" ]] || die "account host must be localhost"
  [[ -n "${password}" && "${password}" != *$'\n'* ]] || die "password is invalid"
  if [[ "${prefix}" == "RO" ]]; then
    [[ "${password}" =~ ^[A-Za-z0-9_-]{32,128}$ ]] \
      || die "read-only password format is invalid"
  fi

  printf -v "${prefix}_DOCKER_BIN" '%s' "${docker_bin}"
  printf -v "${prefix}_CONTAINER" '%s' "${container}"
  printf -v "${prefix}_DATABASE" '%s' "${database}"
  printf -v "${prefix}_USERNAME" '%s' "${username}"
  printf -v "${prefix}_ACCOUNT_HOST" '%s' "${account_host}"
  printf -v "${prefix}_PASSWORD" '%s' "${password}"
}

mysql_admin() {
  local sql="$1" output error_file
  error_file="$(mktemp /tmp/main-directory-ro-admin.XXXXXX)"
  if ! output="$(printf '%s\n' "${sql}" | MYSQL_PWD="${ADMIN_PASSWORD}" \
      "${ADMIN_DOCKER_BIN}" exec -i -e MYSQL_PWD "${ADMIN_CONTAINER}" \
      mysql --protocol=SOCKET --connect-timeout=5 \
      --default-character-set=utf8mb4 --batch --raw --skip-column-names \
      -u"${ADMIN_USERNAME}" 2>"${error_file}")"; then
    rm -f -- "${error_file}"
    printf 'formal read-only account operation rejected: administrator query failed\n' >&2
    return 1
  fi
  rm -f -- "${error_file}"
  printf '%s' "${output}"
}

require_mutation_confirmation() {
  [[ "${FORMAL_READONLY_MUTATION_APPROVED:-}" == "true" \
    && "${CONFIRMATION}" == "--confirmed" ]] \
    || die "explicit formal approval and --confirmed are required"
}

load_configs() {
  parse_config "${READONLY_CONFIG_FILE}" \
    MAIN_DIRECTORY_FORMAL_READONLY_CONFIG_V1 RO
  if [[ "${MODE}" == "create" || "${MODE}" == "revoke" ]]; then
    parse_config "${ADMIN_CONFIG_FILE}" \
      MAIN_DIRECTORY_FORMAL_ADMIN_CONFIG_V1 ADMIN
    [[ "${RO_DOCKER_BIN}" == "${ADMIN_DOCKER_BIN}" \
      && "${RO_CONTAINER}" == "${ADMIN_CONTAINER}" \
      && "${RO_DATABASE}" == "${ADMIN_DATABASE}" ]] \
      || die "administrator and read-only configs target different databases"
  fi
}

required_tables=(
  core_audit_logs
  core_projects
  core_users
  data_file_resources
  data_nas_directory_records
  data_project_storage_workspaces
  flyway_schema_history
)

case "${MODE}" in
  plan)
    load_configs
    printf 'schemaVersion=MAIN_DIRECTORY_FORMAL_READONLY_PLAN_V1\n'
    printf 'principal=%s@localhost\n' "${RO_USERNAME}"
    printf 'database=%s\n' "${RO_DATABASE}"
    printf 'transport=DOCKER_EXEC_SOCKET\n'
    printf 'privileges=SELECT_ONLY\n'
    printf 'tables=%s\n' "$(IFS=,; printf '%s' "${required_tables[*]}")"
    ;;
  verify)
    load_configs
    [[ -x "${FINGERPRINT_HELPER}" ]] || die "fingerprint helper is not executable"
    FORMAL_READONLY_CONFIG_FILE="${READONLY_CONFIG_FILE}" \
    FORMAL_READONLY_REQUIRED_PRINCIPAL="${RO_USERNAME}@localhost" \
      "${FINGERPRINT_HELPER}"
    ;;
  create)
    require_mutation_confirmation
    load_configs
    [[ "${ADMIN_USERNAME}" == "root" ]] \
      || die "account provisioning requires the reviewed root admin config"
    [[ "$("${ADMIN_DOCKER_BIN}" inspect --format '{{.State.Running}}' \
      "${ADMIN_CONTAINER}" 2>/dev/null || true)" == "true" ]] \
      || die "configured container is not running"
    account_count="$(mysql_admin "
      SELECT COUNT(*) FROM mysql.user
      WHERE User='${RO_USERNAME}' AND Host='localhost';
    ")" || die "unable to inspect target account"
    [[ "${account_count}" == "0" ]] || die "target account already exists"
    create_sql="CREATE USER '${RO_USERNAME}'@'localhost' IDENTIFIED BY '${RO_PASSWORD}' WITH MAX_USER_CONNECTIONS 2 PASSWORD EXPIRE NEVER ACCOUNT UNLOCK;"
    for table in "${required_tables[@]}"; do
      create_sql="${create_sql} GRANT SELECT ON \`${RO_DATABASE}\`.\`${table}\` TO '${RO_USERNAME}'@'localhost';"
    done
    if ! mysql_admin "${create_sql}" >/dev/null; then
      mysql_admin "DROP USER IF EXISTS '${RO_USERNAME}'@'localhost';" >/dev/null 2>&1 || true
      die "account creation failed and was rolled back"
    fi
    [[ -x "${FINGERPRINT_HELPER}" ]] || {
      mysql_admin "DROP USER IF EXISTS '${RO_USERNAME}'@'localhost';" >/dev/null
      die "fingerprint helper is not executable"
    }
    if ! FORMAL_READONLY_CONFIG_FILE="${READONLY_CONFIG_FILE}" \
      FORMAL_READONLY_REQUIRED_PRINCIPAL="${RO_USERNAME}@localhost" \
      "${FINGERPRINT_HELPER}" >/dev/null; then
      mysql_admin "DROP USER IF EXISTS '${RO_USERNAME}'@'localhost';" >/dev/null
      die "created account did not pass the read-only contract and was revoked"
    fi
    printf 'CREATED_AND_VERIFIED %s@localhost\n' "${RO_USERNAME}"
    ;;
  revoke)
    require_mutation_confirmation
    load_configs
    [[ "${ADMIN_USERNAME}" == "root" ]] \
      || die "account revocation requires the reviewed root admin config"
    mysql_admin "DROP USER IF EXISTS '${RO_USERNAME}'@'localhost';" >/dev/null \
      || die "target account revocation failed"
    remaining="$(mysql_admin "
      SELECT COUNT(*) FROM mysql.user
      WHERE User='${RO_USERNAME}' AND Host='localhost';
    ")" || die "unable to verify account revocation"
    [[ "${remaining}" == "0" ]] || die "target account revocation failed"
    printf 'REVOKED %s@localhost\n' "${RO_USERNAME}"
    ;;
  *)
    die "usage: $0 {plan|verify|create --confirmed|revoke --confirmed}"
    ;;
esac
