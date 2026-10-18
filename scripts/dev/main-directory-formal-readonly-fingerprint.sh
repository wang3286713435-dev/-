#!/usr/bin/env bash
# Emit a fixed, SELECT-only formal database fingerprint for MAIN-DIRECTORY
# candidate gates. The helper is self-contained so it can be copied to a
# private 0700 path and executed with a sanitized environment.
set -Eeuo pipefail
set +x
umask 077

CONFIG_FILE="${FORMAL_READONLY_CONFIG_FILE:-}"
REQUIRED_PRINCIPAL="${FORMAL_READONLY_REQUIRED_PRINCIPAL:-}"
AUDIT_AFTER_ID="${FORMAL_READONLY_AUDIT_AFTER_ID:-}"
AUDIT_DELTA_LIMIT=1000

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

require_private_config "${CONFIG_FILE}"
parse_config
[[ -z "${AUDIT_AFTER_ID}" || "${AUDIT_AFTER_ID}" =~ ^[0-9]+$ ]] \
  || die "audit lower bound is invalid"

[[ "$("${CONFIG_DOCKER_BIN}" inspect --format '{{.State.Running}}' \
  "${CONFIG_CONTAINER}" 2>/dev/null || true)" == "true" ]] \
  || die "configured container is not running"

requested_boundary="NULL"
if [[ -n "${AUDIT_AFTER_ID}" ]]; then
  requested_boundary="${AUDIT_AFTER_ID}"
fi

snapshot_sql=""
IFS= read -r -d '' snapshot_sql <<'SQL' || true
SET SESSION time_zone = '+00:00';
SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ;
START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY;
SET @requested_audit_boundary = __AUDIT_BOUNDARY__;
SET @audit_max_id = (SELECT COALESCE(MAX(id), 0) FROM core_audit_logs);
SET @audit_boundary_id = COALESCE(@requested_audit_boundary, @audit_max_id);
SELECT 'PRINCIPAL', HEX(USER()), HEX(CURRENT_USER()),
  @@session.transaction_read_only;
SELECT 'TABLE_GRANT', HEX(TABLE_SCHEMA), HEX(TABLE_NAME),
  HEX(PRIVILEGE_TYPE), HEX(IS_GRANTABLE)
FROM information_schema.TABLE_PRIVILEGES
WHERE GRANTEE = CONCAT(
  CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', 1),
  CHAR(39), '@', CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', -1), CHAR(39)
)
ORDER BY TABLE_SCHEMA, TABLE_NAME, PRIVILEGE_TYPE;
SELECT 'OTHER_PRIVILEGE', HEX(CONCAT('GLOBAL:', PRIVILEGE_TYPE))
FROM information_schema.USER_PRIVILEGES
WHERE GRANTEE = CONCAT(
  CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', 1),
  CHAR(39), '@', CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', -1), CHAR(39)
) AND PRIVILEGE_TYPE <> 'USAGE'
UNION ALL
SELECT 'OTHER_PRIVILEGE',
  HEX(CONCAT('SCHEMA:', TABLE_SCHEMA, ':', PRIVILEGE_TYPE))
FROM information_schema.SCHEMA_PRIVILEGES
WHERE GRANTEE = CONCAT(
  CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', 1),
  CHAR(39), '@', CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', -1), CHAR(39)
)
UNION ALL
SELECT 'OTHER_PRIVILEGE',
  HEX(CONCAT('COLUMN:', TABLE_SCHEMA, '.', TABLE_NAME, '.', COLUMN_NAME,
    ':', PRIVILEGE_TYPE))
FROM information_schema.COLUMN_PRIVILEGES
WHERE GRANTEE = CONCAT(
  CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', 1),
  CHAR(39), '@', CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', -1), CHAR(39)
)
ORDER BY 2;
SELECT 'ROLE_PRIVILEGE', HEX(ROLE_NAME)
FROM information_schema.APPLICABLE_ROLES
WHERE GRANTEE = CONCAT(
  CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', 1),
  CHAR(39), '@', CHAR(39), SUBSTRING_INDEX(CURRENT_USER(), '@', -1), CHAR(39)
)
ORDER BY ROLE_NAME;
SHOW GRANTS FOR CURRENT_USER();
SELECT 'FLYWAY_META',
  COALESCE(MAX(CASE WHEN version REGEXP '^[0-9]+$'
    THEN CAST(version AS UNSIGNED) END), 0),
  COALESCE(SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END), 0)
FROM flyway_schema_history;
SELECT 'FLYWAY_ROW', SHA2(CONCAT_WS('|', installed_rank,
  COALESCE(version, ''), HEX(description), HEX(type), HEX(script),
  COALESCE(checksum, ''), HEX(installed_by),
  DATE_FORMAT(installed_on, '%Y-%m-%dT%H:%i:%s.%f'), execution_time, success), 256)
FROM flyway_schema_history
ORDER BY installed_rank;
SET SESSION group_concat_max_len = 1048576;
SELECT GROUP_CONCAT(CONCAT(
  'IF(`', REPLACE(COLUMN_NAME, '`', '``'), '` IS NULL,',
  CHAR(39), 'N', CHAR(39), ',CONCAT(', CHAR(39), 'H', CHAR(39),
  ',HEX(CAST(`', REPLACE(COLUMN_NAME, '`', '``'), '` AS CHAR))))')
  ORDER BY ORDINAL_POSITION SEPARATOR ',') INTO @business_columns
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'core_projects';
SET @business_sql = CONCAT(
  'SELECT ', CHAR(39), 'BUSINESS_ROW', CHAR(39),
  ',SHA2(CONCAT_WS(', CHAR(39), '|', CHAR(39),
  ',', CHAR(39), 'core_projects', CHAR(39), ',', @business_columns,
  '),256) FROM `core_projects` ORDER BY `id`');
PREPARE business_statement FROM @business_sql;
EXECUTE business_statement;
DEALLOCATE PREPARE business_statement;
SELECT GROUP_CONCAT(CONCAT(
  'IF(`', REPLACE(COLUMN_NAME, '`', '``'), '` IS NULL,',
  CHAR(39), 'N', CHAR(39), ',CONCAT(', CHAR(39), 'H', CHAR(39),
  ',HEX(CAST(`', REPLACE(COLUMN_NAME, '`', '``'), '` AS CHAR))))')
  ORDER BY ORDINAL_POSITION SEPARATOR ',') INTO @business_columns
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'core_users';
SET @business_sql = CONCAT(
  'SELECT ', CHAR(39), 'BUSINESS_ROW', CHAR(39),
  ',SHA2(CONCAT_WS(', CHAR(39), '|', CHAR(39),
  ',', CHAR(39), 'core_users', CHAR(39), ',', @business_columns,
  '),256) FROM `core_users` ORDER BY `id`');
PREPARE business_statement FROM @business_sql;
EXECUTE business_statement;
DEALLOCATE PREPARE business_statement;
SELECT GROUP_CONCAT(CONCAT(
  'IF(`', REPLACE(COLUMN_NAME, '`', '``'), '` IS NULL,',
  CHAR(39), 'N', CHAR(39), ',CONCAT(', CHAR(39), 'H', CHAR(39),
  ',HEX(CAST(`', REPLACE(COLUMN_NAME, '`', '``'), '` AS CHAR))))')
  ORDER BY ORDINAL_POSITION SEPARATOR ',') INTO @business_columns
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'data_file_resources';
SET @business_sql = CONCAT(
  'SELECT ', CHAR(39), 'BUSINESS_ROW', CHAR(39),
  ',SHA2(CONCAT_WS(', CHAR(39), '|', CHAR(39),
  ',', CHAR(39), 'data_file_resources', CHAR(39), ',', @business_columns,
  '),256) FROM `data_file_resources` ORDER BY `id`');
PREPARE business_statement FROM @business_sql;
EXECUTE business_statement;
DEALLOCATE PREPARE business_statement;
SELECT GROUP_CONCAT(CONCAT(
  'IF(`', REPLACE(COLUMN_NAME, '`', '``'), '` IS NULL,',
  CHAR(39), 'N', CHAR(39), ',CONCAT(', CHAR(39), 'H', CHAR(39),
  ',HEX(CAST(`', REPLACE(COLUMN_NAME, '`', '``'), '` AS CHAR))))')
  ORDER BY ORDINAL_POSITION SEPARATOR ',') INTO @business_columns
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'data_nas_directory_records';
SET @business_sql = CONCAT(
  'SELECT ', CHAR(39), 'BUSINESS_ROW', CHAR(39),
  ',SHA2(CONCAT_WS(', CHAR(39), '|', CHAR(39),
  ',', CHAR(39), 'data_nas_directory_records', CHAR(39), ',', @business_columns,
  '),256) FROM `data_nas_directory_records` ORDER BY `id`');
PREPARE business_statement FROM @business_sql;
EXECUTE business_statement;
DEALLOCATE PREPARE business_statement;
SELECT GROUP_CONCAT(CONCAT(
  'IF(`', REPLACE(COLUMN_NAME, '`', '``'), '` IS NULL,',
  CHAR(39), 'N', CHAR(39), ',CONCAT(', CHAR(39), 'H', CHAR(39),
  ',HEX(CAST(`', REPLACE(COLUMN_NAME, '`', '``'), '` AS CHAR))))')
  ORDER BY ORDINAL_POSITION SEPARATOR ',') INTO @business_columns
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'data_project_storage_workspaces';
SET @business_sql = CONCAT(
  'SELECT ', CHAR(39), 'BUSINESS_ROW', CHAR(39),
  ',SHA2(CONCAT_WS(', CHAR(39), '|', CHAR(39),
  ',', CHAR(39), 'data_project_storage_workspaces', CHAR(39),
  ',', @business_columns,
  '),256) FROM `data_project_storage_workspaces` ORDER BY `id`');
PREPARE business_statement FROM @business_sql;
EXECUTE business_statement;
DEALLOCATE PREPARE business_statement;
SELECT COALESCE(AUTO_INCREMENT, 1) INTO @audit_auto_increment
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'core_audit_logs';
SELECT 'AUDIT_META', @audit_boundary_id, @audit_max_id,
  @audit_auto_increment,
  COALESCE(SUM(id <= @audit_boundary_id), 0),
  COALESCE(SUM(id > @audit_boundary_id AND id <= @audit_max_id), 0),
  COALESCE(SUM(id > @audit_boundary_id AND id <= @audit_max_id AND
    BINARY module_code = BINARY 'mobile'
    AND BINARY action_code = BINARY 'mobile.security.refresh'
    AND BINARY target_type = BINARY 'MOBILE_AUTH_ATTEMPT'
    AND project_id IS NULL AND operator_id IS NULL
    AND REGEXP_LIKE(target_id, '^[A-Za-z0-9_-]{16}$', 'c')
    AND REGEXP_LIKE(trace_id, '^[0-9a-f]{32}$', 'c')
    AND JSON_TYPE(details_json) = 'OBJECT'
    AND JSON_LENGTH(details_json) = 1
    AND JSON_CONTAINS_PATH(details_json, 'one', '$.outcome') = 1
    AND BINARY JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.outcome'))
      = BINARY 'SUCCESS'), 0),
  COALESCE(SUM(id > @audit_boundary_id AND id <= @audit_max_id AND NOT (
    BINARY module_code = BINARY 'mobile'
    AND BINARY action_code = BINARY 'mobile.security.refresh'
    AND BINARY target_type = BINARY 'MOBILE_AUTH_ATTEMPT'
    AND project_id IS NULL AND operator_id IS NULL
    AND REGEXP_LIKE(target_id, '^[A-Za-z0-9_-]{16}$', 'c')
    AND REGEXP_LIKE(trace_id, '^[0-9a-f]{32}$', 'c')
    AND JSON_TYPE(details_json) = 'OBJECT'
    AND JSON_LENGTH(details_json) = 1
    AND JSON_CONTAINS_PATH(details_json, 'one', '$.outcome') = 1
    AND BINARY JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.outcome'))
      = BINARY 'SUCCESS')), 0)
FROM core_audit_logs;
SELECT 'AUDIT_PREFIX_ROW', SHA2(CONCAT_WS('|', id,
  IF(project_id IS NULL, 'N', CONCAT('V', project_id)), HEX(module_code),
  HEX(action_code), HEX(target_type),
  IF(target_id IS NULL, 'N', CONCAT('H', HEX(target_id))),
  IF(operator_id IS NULL, 'N', CONCAT('V', operator_id)),
  IF(trace_id IS NULL, 'N', CONCAT('H', HEX(trace_id))),
  IF(details_json IS NULL, 'N', CONCAT('H', HEX(CAST(details_json AS CHAR)))),
  DATE_FORMAT(created_at, '%Y-%m-%dT%H:%i:%s.%f')), 256)
FROM core_audit_logs
WHERE id <= @audit_boundary_id
ORDER BY id;
SELECT 'AUDIT_DELTA_ROW', id, SHA2(CONCAT_WS('|', id,
  IF(project_id IS NULL, 'N', CONCAT('V', project_id)), HEX(module_code),
  HEX(action_code), HEX(target_type),
  IF(target_id IS NULL, 'N', CONCAT('H', HEX(target_id))),
  IF(operator_id IS NULL, 'N', CONCAT('V', operator_id)),
  IF(trace_id IS NULL, 'N', CONCAT('H', HEX(trace_id))),
  IF(details_json IS NULL, 'N', CONCAT('H', HEX(CAST(details_json AS CHAR)))),
  DATE_FORMAT(created_at, '%Y-%m-%dT%H:%i:%s.%f')), 256),
  BINARY module_code = BINARY 'mobile'
    AND BINARY action_code = BINARY 'mobile.security.refresh'
    AND BINARY target_type = BINARY 'MOBILE_AUTH_ATTEMPT'
    AND project_id IS NULL AND operator_id IS NULL
    AND REGEXP_LIKE(target_id, '^[A-Za-z0-9_-]{16}$', 'c')
    AND REGEXP_LIKE(trace_id, '^[0-9a-f]{32}$', 'c')
    AND JSON_TYPE(details_json) = 'OBJECT'
    AND JSON_LENGTH(details_json) = 1
    AND JSON_CONTAINS_PATH(details_json, 'one', '$.outcome') = 1
    AND BINARY JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.outcome'))
      = BINARY 'SUCCESS'
FROM core_audit_logs
WHERE id > @audit_boundary_id AND id <= @audit_max_id
ORDER BY id;
COMMIT;
SQL
snapshot_sql="${snapshot_sql/__AUDIT_BOUNDARY__/${requested_boundary}}"
if [[ "${MAIN_DIRECTORY_READONLY_DEBUG:-false}" == "true" ]]; then
  printf 'fingerprint snapshot lines=%s last=%q\n' \
    "$(printf '%s\n' "${snapshot_sql}" | wc -l | tr -d ' ')" \
    "${snapshot_sql##*$'\n'}" >&2
fi

error_file="$(mktemp /tmp/main-directory-ro-helper.XXXXXX)"
if ! fingerprint="$(
  printf '%s\n' "${snapshot_sql}" \
    | MYSQL_PWD="${CONFIG_PASSWORD}" \
      "${CONFIG_DOCKER_BIN}" exec -i -e MYSQL_PWD "${CONFIG_CONTAINER}" \
      mysql --protocol=SOCKET --connect-timeout=5 \
      --default-character-set=utf8mb4 --batch --raw --skip-column-names \
      --init-command='SET SESSION TRANSACTION READ ONLY' \
      -u"${CONFIG_USERNAME}" "${CONFIG_DATABASE}" 2>"${error_file}" \
    | EXPECTED_DATABASE="${CONFIG_DATABASE}" \
      EXPECTED_PRINCIPAL="${REQUIRED_PRINCIPAL:-${CONFIG_USERNAME}@localhost}" \
      HELPER_DEBUG="${MAIN_DIRECTORY_READONLY_DEBUG:-false}" \
      AUDIT_DELTA_LIMIT="${AUDIT_DELTA_LIMIT}" python3 -I -c '
import hashlib
import json
import os
import re
import sys

required_tables = {
    "core_audit_logs", "core_projects", "core_users",
    "data_file_resources", "data_nas_directory_records",
    "data_project_storage_workspaces", "flyway_schema_history",
}
expected_database = os.environ["EXPECTED_DATABASE"]
expected_principal = os.environ["EXPECTED_PRINCIPAL"]
delta_limit = int(os.environ["AUDIT_DELTA_LIMIT"])
principal = None
table_grants = []
other_privileges = []
roles = []
show_grants = []
flyway_meta = None
flyway_rows = []
business_rows = []
audit_meta = None
prefix_rows = []
delta_rows = []

def decode_hex(value):
    try:
        return bytes.fromhex(value).decode("utf-8")
    except (ValueError, UnicodeDecodeError):
        raise SystemExit(1) from None

def digest_lines(values):
    digest = hashlib.sha256()
    for value in values:
        digest.update(value.encode("ascii"))
        digest.update(b"\n")
    return digest.hexdigest()

for raw in sys.stdin:
    line = raw.rstrip("\n")
    if not line:
        continue
    parts = line.split("\t")
    tag = parts[0]
    if tag == "PRINCIPAL" and len(parts) == 4 and principal is None:
        principal = (decode_hex(parts[1]), decode_hex(parts[2]), parts[3])
    elif tag == "TABLE_GRANT" and len(parts) == 5:
        table_grants.append(tuple(decode_hex(value) for value in parts[1:]))
    elif tag == "OTHER_PRIVILEGE" and len(parts) == 2:
        other_privileges.append(decode_hex(parts[1]))
    elif tag == "ROLE_PRIVILEGE" and len(parts) == 2:
        roles.append(decode_hex(parts[1]))
    elif line.startswith("GRANT "):
        show_grants.append(line)
    elif tag == "FLYWAY_META" and len(parts) == 3 and flyway_meta is None:
        flyway_meta = (parts[1], parts[2])
    elif tag == "FLYWAY_ROW" and len(parts) == 2:
        flyway_rows.append(parts[1])
    elif tag == "BUSINESS_ROW" and len(parts) == 2:
        business_rows.append(parts[1])
    elif tag == "AUDIT_META" and len(parts) == 8 and audit_meta is None:
        audit_meta = tuple(parts[1:])
    elif tag == "AUDIT_PREFIX_ROW" and len(parts) == 2:
        prefix_rows.append(parts[1])
    elif tag == "AUDIT_DELTA_ROW" and len(parts) == 4:
        delta_rows.append((parts[1], parts[2], parts[3]))
    else:
        if os.environ.get("HELPER_DEBUG") == "true":
            print(f"unexpected fingerprint row shape: {tag}:{len(parts)}", file=sys.stderr)
        raise SystemExit(1)

if principal is None or flyway_meta is None or audit_meta is None:
    raise SystemExit(1)
authenticated, effective, read_only = principal
if read_only != "1" or effective != expected_principal:
    raise SystemExit(1)
if authenticated.split("@", 1)[0] != expected_principal.split("@", 1)[0]:
    raise SystemExit(1)
if effective.split("@", 1)[0] == "root":
    raise SystemExit(1)
expected_grants = sorted(f"{table}:SELECT" for table in required_tables)
normalized_grants = []
for schema, table, privilege, grantable in table_grants:
    if schema != expected_database or table not in required_tables \
            or privilege != "SELECT" or grantable != "NO":
        raise SystemExit(1)
    normalized_grants.append(f"{table}:SELECT")
if sorted(normalized_grants) != expected_grants or other_privileges or roles:
    raise SystemExit(1)
for grant in show_grants:
    if grant.startswith("GRANT USAGE ON *.* TO "):
        continue
    if " WITH GRANT OPTION" in grant:
        raise SystemExit(1)
    if not any(grant.startswith(
        f"GRANT SELECT ON `{expected_database}`.`{table}` TO "
    ) for table in required_tables):
        raise SystemExit(1)
if len(show_grants) != len(required_tables) + 1:
    raise SystemExit(1)
if not re.fullmatch(r"[0-9]+", flyway_meta[0]) or flyway_meta[1] != "0":
    raise SystemExit(1)
for digest in flyway_rows + business_rows + prefix_rows:
    if not re.fullmatch(r"[0-9a-f]{64}", digest):
        raise SystemExit(1)
boundary, audit_max, audit_auto_increment, prefix_count, delta_count, allowed_count, unexpected_count = (
    int(value) for value in audit_meta
)
if boundary > audit_max or audit_auto_increment <= audit_max \
        or prefix_count != len(prefix_rows):
    raise SystemExit(1)
if delta_count != len(delta_rows) or delta_count > delta_limit:
    raise SystemExit(1)
if allowed_count + unexpected_count != delta_count:
    raise SystemExit(1)
if allowed_count != sum(flag == "1" for _, _, flag in delta_rows):
    raise SystemExit(1)
if unexpected_count != sum(flag != "1" for _, _, flag in delta_rows):
    raise SystemExit(1)
delta_ids = []
for row_id, digest, flag in delta_rows:
    if not re.fullmatch(r"[0-9]+", row_id) \
            or not re.fullmatch(r"[0-9a-f]{64}", digest) \
            or flag not in {"0", "1"}:
        raise SystemExit(1)
    delta_ids.append(int(row_id))
if delta_ids != sorted(delta_ids) or len(delta_ids) != len(set(delta_ids)):
    raise SystemExit(1)
delta_gap_count = 0
for previous, current in zip(delta_ids, delta_ids[1:]):
    delta_gap_count += current - previous - 1
attribution = (
    "UNEXPECTED_AUDIT_DELTA" if unexpected_count
    else "ALLOWED_MOBILE_REFRESH_ONLY" if delta_count
    else "NO_AUDIT_DELTA"
)
payload = {
    "schemaVersion": "MAIN_DIRECTORY_FORMAL_READONLY_V3",
    "principalMode": "SELECT_ONLY_VERIFIED",
    "authenticatedPrincipal": authenticated,
    "effectivePrincipal": effective,
    "principalIsRoot": False,
    "sessionReadOnly": True,
    "requiredObjectsCovered": True,
    "missingRequiredObjects": [],
    "prohibitedPrivileges": [],
    "normalizedGrants": expected_grants,
    "flywayMaxVersion": flyway_meta[0],
    "flywayFailedCount": 0,
    "flywaySha256": digest_lines(flyway_rows),
    "businessSha256": digest_lines(business_rows),
    "grantsSha256": digest_lines([effective, *expected_grants]),
    "auditBoundaryId": boundary,
    "auditMaxId": audit_max,
    "auditAutoIncrement": audit_auto_increment,
    "auditPrefixCount": prefix_count,
    "auditPrefixSha256": digest_lines(prefix_rows),
    "auditDeltaCount": delta_count,
    "auditDeltaAllowedCount": allowed_count,
    "auditDeltaUnexpectedCount": unexpected_count,
    "auditDeltaMinId": delta_ids[0] if delta_ids else None,
    "auditDeltaMaxId": delta_ids[-1] if delta_ids else None,
    "auditDeltaGapCount": delta_gap_count,
    "auditDeltaSha256": digest_lines([digest for _, digest, _ in delta_rows]),
    "auditAttribution": attribution,
}
print(json.dumps(payload, ensure_ascii=True, separators=(",", ":"), sort_keys=True))
' \
)"; then
  if [[ "${MAIN_DIRECTORY_READONLY_DEBUG:-false}" == "true" ]]; then
    sed -E 's/(password|token|secret|code|phone)[^ ]*/[redacted]/Ig' \
      "${error_file}" >&2 || true
  fi
  rm -f -- "${error_file}"
  die "database snapshot or fingerprint validation failed"
fi
rm -f -- "${error_file}"
printf '%s\n' "${fingerprint}"
