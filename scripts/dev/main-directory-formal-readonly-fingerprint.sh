#!/usr/bin/env bash
# Emit a fixed, SELECT-only formal database fingerprint for MAIN-DIRECTORY
# candidate gates. The helper is self-contained so it can be copied to a
# private 0700 path and executed with a sanitized environment.
set -Eeuo pipefail
set +x
umask 077

CONFIG_FILE="${FORMAL_READONLY_CONFIG_FILE:-}"
REQUIRED_PRINCIPAL="${FORMAL_READONLY_REQUIRED_PRINCIPAL:-}"

die() {
  printf 'formal read-only fingerprint rejected: %s\n' "$1" >&2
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
  local line key value
  local seen_schema=false seen_transport=false seen_docker=false
  local seen_container=false seen_database=false seen_username=false
  local seen_host=false seen_password=false

  CONFIG_SCHEMA=""
  CONFIG_TRANSPORT=""
  CONFIG_DOCKER_BIN=""
  CONFIG_CONTAINER=""
  CONFIG_DATABASE=""
  CONFIG_USERNAME=""
  CONFIG_ACCOUNT_HOST=""
  CONFIG_PASSWORD=""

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
        CONFIG_SCHEMA="${value}"; seen_schema=true ;;
      transport)
        [[ "${seen_transport}" == false ]] || die "duplicate config key"
        CONFIG_TRANSPORT="${value}"; seen_transport=true ;;
      dockerBin)
        [[ "${seen_docker}" == false ]] || die "duplicate config key"
        CONFIG_DOCKER_BIN="${value}"; seen_docker=true ;;
      containerName)
        [[ "${seen_container}" == false ]] || die "duplicate config key"
        CONFIG_CONTAINER="${value}"; seen_container=true ;;
      database)
        [[ "${seen_database}" == false ]] || die "duplicate config key"
        CONFIG_DATABASE="${value}"; seen_database=true ;;
      username)
        [[ "${seen_username}" == false ]] || die "duplicate config key"
        CONFIG_USERNAME="${value}"; seen_username=true ;;
      accountHost)
        [[ "${seen_host}" == false ]] || die "duplicate config key"
        CONFIG_ACCOUNT_HOST="${value}"; seen_host=true ;;
      password)
        [[ "${seen_password}" == false ]] || die "duplicate config key"
        CONFIG_PASSWORD="${value}"; seen_password=true ;;
      *) die "unknown config key" ;;
    esac
  done <"${CONFIG_FILE}"

  [[ "${seen_schema}" == true && "${seen_transport}" == true \
    && "${seen_docker}" == true && "${seen_container}" == true \
    && "${seen_database}" == true && "${seen_username}" == true \
    && "${seen_host}" == true && "${seen_password}" == true ]] \
    || die "required config key is missing"
  [[ "${CONFIG_SCHEMA}" == "MAIN_DIRECTORY_FORMAL_READONLY_CONFIG_V1" ]] \
    || die "config schema is unsupported"
  [[ "${CONFIG_TRANSPORT}" == "DOCKER_EXEC_SOCKET" ]] \
    || die "transport is unsupported"
  [[ "${CONFIG_DOCKER_BIN}" == /* && -x "${CONFIG_DOCKER_BIN}" ]] \
    || die "docker binary is invalid"
  [[ "${CONFIG_CONTAINER}" =~ ^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$ ]] \
    || die "container name is invalid"
  [[ "${CONFIG_DATABASE}" =~ ^[A-Za-z][A-Za-z0-9_]{0,63}$ ]] \
    || die "database name is invalid"
  [[ "${CONFIG_USERNAME}" =~ ^[A-Za-z][A-Za-z0-9_]{2,31}$ ]] \
    || die "username is invalid"
  [[ "${CONFIG_ACCOUNT_HOST}" == "localhost" ]] \
    || die "account host must be localhost"
  [[ "${CONFIG_PASSWORD}" =~ ^[A-Za-z0-9_-]{32,128}$ ]] \
    || die "password format is invalid"
}

mysql_readonly() {
  local stage="$1" sql="$2" output error_file
  error_file="$(mktemp /tmp/main-directory-ro-helper.XXXXXX)"
  if ! output="$(MYSQL_PWD="${CONFIG_PASSWORD}" \
      "${CONFIG_DOCKER_BIN}" exec -i -e MYSQL_PWD "${CONFIG_CONTAINER}" \
      mysql --protocol=SOCKET --connect-timeout=5 \
      --default-character-set=utf8mb4 --batch --raw --skip-column-names \
      --init-command='SET SESSION TRANSACTION READ ONLY' \
      -u"${CONFIG_USERNAME}" "${CONFIG_DATABASE}" -e "${sql}" \
      2>"${error_file}")"; then
    if [[ "${MAIN_DIRECTORY_READONLY_DEBUG:-false}" == "true" ]]; then
      sed -E 's/(password|token|secret|code|phone)[^ ]*/[redacted]/Ig' \
        "${error_file}" >&2 || true
    fi
    rm -f -- "${error_file}"
    die "database query failed at ${stage}"
  fi
  rm -f -- "${error_file}"
  printf '%s' "${output}"
}

sha256_text() {
  printf '%s\n' "$1" | shasum -a 256 | awk '{print $1}'
}

append_line() {
  local current="$1" value="$2"
  if [[ -z "${current}" ]]; then
    printf '%s' "${value}"
  else
    printf '%s\n%s' "${current}" "${value}"
  fi
}

require_private_config "${CONFIG_FILE}"
parse_config

[[ "$("${CONFIG_DOCKER_BIN}" inspect --format '{{.State.Running}}' \
  "${CONFIG_CONTAINER}" 2>/dev/null || true)" == "true" ]] \
  || die "configured container is not running"

principal_row="$(mysql_readonly principal \
  "SELECT USER(), CURRENT_USER(), @@session.transaction_read_only;")"
IFS=$'\t' read -r authenticated_principal effective_principal session_read_only \
  <<<"${principal_row}"
[[ -n "${authenticated_principal}" && -n "${effective_principal}" ]] \
  || die "database principal is unavailable"
[[ "${session_read_only}" == "1" ]] || die "session is not read-only"
[[ "${effective_principal}" == "${CONFIG_USERNAME}@localhost" ]] \
  || die "effective principal does not match config"
if [[ -n "${REQUIRED_PRINCIPAL}" ]]; then
  [[ "${REQUIRED_PRINCIPAL}" == "${effective_principal}" ]] \
    || die "effective principal does not match required principal"
fi
[[ "${effective_principal%%@*}" != "root" ]] || die "root principal is prohibited"

required_tables=(
  core_audit_logs
  core_projects
  core_users
  data_file_resources
  data_nas_directory_records
  data_project_storage_workspaces
  flyway_schema_history
)
business_tables=(
  core_projects
  core_users
  data_file_resources
  data_nas_directory_records
  data_project_storage_workspaces
)

actual_table_grants="$(mysql_readonly table-grants "
  SELECT TABLE_SCHEMA, TABLE_NAME, PRIVILEGE_TYPE, IS_GRANTABLE
  FROM information_schema.TABLE_PRIVILEGES
  WHERE GRANTEE = CONCAT(
    CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', 1),
    CHAR(39), '@', CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', -1), CHAR(39)
  )
  ORDER BY TABLE_SCHEMA, TABLE_NAME, PRIVILEGE_TYPE;
")"
other_privileges="$(mysql_readonly other-privileges "
  SELECT CONCAT('GLOBAL:', PRIVILEGE_TYPE)
  FROM information_schema.USER_PRIVILEGES
  WHERE GRANTEE = CONCAT(
    CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', 1),
    CHAR(39), '@', CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', -1), CHAR(39)
  ) AND PRIVILEGE_TYPE <> 'USAGE'
  UNION ALL
  SELECT CONCAT('SCHEMA:', TABLE_SCHEMA, ':', PRIVILEGE_TYPE)
  FROM information_schema.SCHEMA_PRIVILEGES
  WHERE GRANTEE = CONCAT(
    CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', 1),
    CHAR(39), '@', CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', -1), CHAR(39)
  )
  UNION ALL
  SELECT CONCAT('COLUMN:', TABLE_SCHEMA, '.', TABLE_NAME, '.', COLUMN_NAME, ':', PRIVILEGE_TYPE)
  FROM information_schema.COLUMN_PRIVILEGES
  WHERE GRANTEE = CONCAT(
    CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', 1),
    CHAR(39), '@', CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', -1), CHAR(39)
  )
  ORDER BY 1;
")"
role_privileges="$(mysql_readonly role-privileges "
  SELECT CONCAT('ROLE:', ROLE_NAME)
  FROM information_schema.APPLICABLE_ROLES
  WHERE GRANTEE = CONCAT(
    CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', 1),
    CHAR(39), '@', CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', -1), CHAR(39)
  )
  ORDER BY ROLE_NAME;
")"
show_grants="$(mysql_readonly show-grants "SHOW GRANTS FOR CURRENT_USER();")"

normalized_grants=""
prohibited_privileges=""
while IFS=$'\t' read -r grant_schema grant_table grant_privilege grantable; do
  [[ -z "${grant_schema}" ]] && continue
  expected=false
  if [[ "${grant_schema}" == "${CONFIG_DATABASE}" \
    && "${grant_privilege}" == "SELECT" && "${grantable}" == "NO" ]]; then
    for table in "${required_tables[@]}"; do
      if [[ "${grant_table}" == "${table}" ]]; then
        expected=true
        normalized_grants="$(append_line "${normalized_grants}" \
          "${grant_table}:SELECT")"
        break
      fi
    done
  fi
  if [[ "${expected}" != true ]]; then
    prohibited_privileges="$(append_line "${prohibited_privileges}" \
      "TABLE:${grant_schema}.${grant_table}:${grant_privilege}")"
  fi
done <<<"${actual_table_grants}"

if [[ -n "${other_privileges}" ]]; then
  while IFS= read -r privilege; do
    [[ -z "${privilege}" ]] && continue
    prohibited_privileges="$(append_line "${prohibited_privileges}" "${privilege}")"
  done <<<"${other_privileges}"
fi
if [[ -n "${role_privileges}" ]]; then
  while IFS= read -r privilege; do
    [[ -z "${privilege}" ]] && continue
    prohibited_privileges="$(append_line "${prohibited_privileges}" "${privilege}")"
  done <<<"${role_privileges}"
fi
while IFS= read -r grant_line; do
  [[ -z "${grant_line}" ]] && continue
  allowed_line=false
  if [[ "${grant_line}" == "GRANT USAGE ON *.* TO "* ]]; then
    allowed_line=true
  else
    for table in "${required_tables[@]}"; do
      if [[ "${grant_line}" == "GRANT SELECT ON \`${CONFIG_DATABASE}\`.\`${table}\` TO "* \
        && "${grant_line}" != *" WITH GRANT OPTION"* ]]; then
        allowed_line=true
        break
      fi
    done
  fi
  if [[ "${allowed_line}" != true ]]; then
    prohibited_privileges="$(append_line "${prohibited_privileges}" \
      "SHOW_GRANTS_UNEXPECTED:$(sha256_text "${grant_line}")")"
  fi
done <<<"${show_grants}"

missing_required=""
for table in "${required_tables[@]}"; do
  if ! printf '%s\n' "${normalized_grants}" | grep -Fxq "${table}:SELECT"; then
    missing_required="$(append_line "${missing_required}" "${table}")"
  fi
done
[[ -z "${missing_required}" ]] || die "required table grant is missing"
[[ -z "${prohibited_privileges}" ]] || die "prohibited privilege is present"

flyway_state="$(mysql_readonly flyway-state "
  SELECT
    COALESCE(MAX(CASE WHEN version REGEXP '^[0-9]+$' THEN CAST(version AS UNSIGNED) END), 0),
    COALESCE(SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END), 0)
  FROM flyway_schema_history;
")"
IFS=$'\t' read -r flyway_max_version flyway_failed_count <<<"${flyway_state}"
[[ "${flyway_max_version}" =~ ^[0-9]+$ && "${flyway_failed_count}" =~ ^[0-9]+$ ]] \
  || die "Flyway state is invalid"
[[ "${flyway_failed_count}" == "0" ]] || die "Flyway contains failed migrations"

flyway_rows="$(mysql_readonly flyway-rows "
  SELECT CONCAT_WS('|', installed_rank, COALESCE(version, ''), description,
    type, script, COALESCE(checksum, ''), installed_by,
    DATE_FORMAT(installed_on, '%Y-%m-%dT%H:%i:%s.%f'), execution_time, success)
  FROM flyway_schema_history
  ORDER BY installed_rank;
")"
audit_rows="$(mysql_readonly audit-rows "
  SELECT CONCAT_WS('|', COUNT(*), COALESCE(MAX(id), 0),
    COALESCE(DATE_FORMAT(MAX(created_at), '%Y-%m-%dT%H:%i:%s.%f'), ''))
  FROM core_audit_logs;
")"
business_rows=""
for table in "${business_tables[@]}"; do
  table_row="$(mysql_readonly "business-${table}" "
    SELECT CONCAT_WS('|', '${table}', COUNT(*), COALESCE(MAX(id), 0),
      COALESCE(DATE_FORMAT(MAX(updated_at), '%Y-%m-%dT%H:%i:%s.%f'), ''))
    FROM \`${table}\`;
  ")"
  business_rows="$(append_line "${business_rows}" "${table_row}")"
done

flyway_sha256="$(sha256_text "${flyway_rows}")"
audit_sha256="$(sha256_text "${audit_rows}")"
business_sha256="$(sha256_text "${business_rows}")"
grants_sha256="$(sha256_text "${effective_principal}"$'\n'"${normalized_grants}")"

AUTHENTICATED_PRINCIPAL="${authenticated_principal}" \
EFFECTIVE_PRINCIPAL="${effective_principal}" \
NORMALIZED_GRANTS="${normalized_grants}" \
FLYWAY_MAX_VERSION="${flyway_max_version}" \
FLYWAY_FAILED_COUNT="${flyway_failed_count}" \
FLYWAY_SHA256="${flyway_sha256}" \
AUDIT_SHA256="${audit_sha256}" \
BUSINESS_SHA256="${business_sha256}" \
GRANTS_SHA256="${grants_sha256}" \
python3 -I - <<'PY'
import json
import os

def lines(name):
    value = os.environ.get(name, "")
    return [] if not value else value.splitlines()

payload = {
    "schemaVersion": "MAIN_DIRECTORY_FORMAL_READONLY_V2",
    "principalMode": "SELECT_ONLY_VERIFIED",
    "authenticatedPrincipal": os.environ["AUTHENTICATED_PRINCIPAL"],
    "effectivePrincipal": os.environ["EFFECTIVE_PRINCIPAL"],
    "principalIsRoot": False,
    "sessionReadOnly": True,
    "requiredObjectsCovered": True,
    "missingRequiredObjects": [],
    "prohibitedPrivileges": [],
    "normalizedGrants": lines("NORMALIZED_GRANTS"),
    "flywayMaxVersion": os.environ["FLYWAY_MAX_VERSION"],
    "flywayFailedCount": int(os.environ["FLYWAY_FAILED_COUNT"]),
    "flywaySha256": os.environ["FLYWAY_SHA256"],
    "auditSha256": os.environ["AUDIT_SHA256"],
    "businessSha256": os.environ["BUSINESS_SHA256"],
    "grantsSha256": os.environ["GRANTS_SHA256"],
}
print(json.dumps(payload, ensure_ascii=True, separators=(",", ":"), sort_keys=True))
PY
