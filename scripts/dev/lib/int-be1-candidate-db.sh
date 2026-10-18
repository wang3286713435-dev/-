#!/usr/bin/env bash
# Shared fail-closed binding for legacy regressions running against INT-BE-1.

int_be1_guard_error() {
  printf 'INT-BE-1 candidate database guard refused to run: %s\n' "$1" >&2
  return 1
}

int_be1_stat_mode() {
  stat -f '%Lp' "$1" 2>/dev/null || stat -c '%a' "$1" 2>/dev/null
}

int_be1_stat_uid() {
  stat -f '%u' "$1" 2>/dev/null || stat -c '%u' "$1" 2>/dev/null
}

int_be1_candidate_url() {
  [[ "${BASE_URL:-}" =~ ^https?://(127\.0\.0\.1|localhost|\[::1\]):(18184|18185)(/|$) ]]
}

int_be1_candidate_mode() {
  [[ "${INT_BE1_CANDIDATE_MODE:-0}" == "1" ]] || int_be1_candidate_url
}

int_be1_process_jar() {
  PID_VALUE="$1" python3 - <<'PY'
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
}

int_be1_load_candidate_state() {
  local state_file="$1"
  local line key value seen_keys="|"

  unset CANDIDATE_SCHEMA CANDIDATE_USER CANDIDATE_PASSWORD CANDIDATE_PORT
  unset CANDIDATE_PID CANDIDATE_DB_CONTAINER CANDIDATE_FORMAL_SCHEMA
  unset CANDIDATE_SCREEN GLANDAR_FIXTURE_SCREEN GLANDAR_FIXTURE_PID
  unset FORMAL_PID FORMAL_JAR FORMAL_JAR_SHA FORMAL_DB_SNAPSHOT FORMAL_FLYWAY_SUMMARY
  unset APP_JAR APP_JAR_SHA

  while IFS= read -r line || [[ -n "${line}" ]]; do
    if [[ "${line}" != *=* ]]; then
      int_be1_guard_error "candidate state contains an invalid record"
      return 1
    fi
    key="${line%%=*}"
    value="${line#*=}"
    case "${key}" in
      CANDIDATE_PORT|CANDIDATE_SCHEMA|CANDIDATE_USER|CANDIDATE_PASSWORD|\
      CANDIDATE_DB_CONTAINER|CANDIDATE_FORMAL_SCHEMA|CANDIDATE_SCREEN|\
      GLANDAR_FIXTURE_SCREEN|GLANDAR_FIXTURE_PID|CANDIDATE_PID|FORMAL_PID|\
      FORMAL_JAR|FORMAL_JAR_SHA|FORMAL_DB_SNAPSHOT|FORMAL_FLYWAY_SUMMARY|\
      APP_JAR|APP_JAR_SHA)
        ;;
      *)
        int_be1_guard_error "candidate state contains an unknown key"
        return 1
        ;;
    esac
    if [[ "${seen_keys}" == *"|${key}|"* ]]; then
      int_be1_guard_error "candidate state contains a duplicate key"
      return 1
    fi
    seen_keys+="${key}|"
    case "${key}" in
      CANDIDATE_PORT|CANDIDATE_SCHEMA|CANDIDATE_USER|CANDIDATE_PASSWORD|\
      CANDIDATE_DB_CONTAINER|CANDIDATE_FORMAL_SCHEMA|CANDIDATE_SCREEN|\
      CANDIDATE_PID|FORMAL_PID|FORMAL_JAR|FORMAL_JAR_SHA|\
      FORMAL_DB_SNAPSHOT|FORMAL_FLYWAY_SUMMARY|APP_JAR_SHA)
        case "${value}" in
          *'$'*|*'`'*|*';'*|*'&'*|*'|'*|*'<'*|*'>'*|*$'\r'*)
            int_be1_guard_error "candidate state contains an unsafe value"
            return 1
            ;;
        esac
        ;;
    esac
    case "${key}" in
      CANDIDATE_PORT) CANDIDATE_PORT="${value}" ;;
      CANDIDATE_SCHEMA) CANDIDATE_SCHEMA="${value}" ;;
      CANDIDATE_USER) CANDIDATE_USER="${value}" ;;
      CANDIDATE_PASSWORD) CANDIDATE_PASSWORD="${value}" ;;
      CANDIDATE_PID) CANDIDATE_PID="${value}" ;;
      CANDIDATE_DB_CONTAINER) CANDIDATE_DB_CONTAINER="${value}" ;;
      CANDIDATE_FORMAL_SCHEMA) CANDIDATE_FORMAL_SCHEMA="${value}" ;;
      CANDIDATE_SCREEN) CANDIDATE_SCREEN="${value}" ;;
      GLANDAR_FIXTURE_SCREEN) GLANDAR_FIXTURE_SCREEN="${value}" ;;
      GLANDAR_FIXTURE_PID) GLANDAR_FIXTURE_PID="${value}" ;;
      FORMAL_PID) FORMAL_PID="${value}" ;;
      FORMAL_JAR) FORMAL_JAR="${value}" ;;
      FORMAL_JAR_SHA) FORMAL_JAR_SHA="${value}" ;;
      FORMAL_DB_SNAPSHOT) FORMAL_DB_SNAPSHOT="${value}" ;;
      FORMAL_FLYWAY_SUMMARY) FORMAL_FLYWAY_SUMMARY="${value}" ;;
      APP_JAR_SHA) APP_JAR_SHA="${value}" ;;
    esac
  done <"${state_file}"
}

int_be1_bind_candidate_db() {
  if ! int_be1_candidate_mode; then
    return 0
  fi

  local state_dir state_file state_mode state_uid listener_pids formal_schema retained_app_jar_sha
  state_dir="${INT_BE1_STATE_DIR:-/tmp/delivery-int-be1-runtime}"
  state_file="${INT_BE1_STATE_FILE:-${state_dir}/state.env}"

  if [[ ! -f "${state_file}" || -L "${state_file}" || ! -r "${state_file}" ]]; then
    int_be1_guard_error "candidate state file is missing or unreadable"
    return 1
  fi
  state_mode="$(int_be1_stat_mode "${state_file}")" || {
    int_be1_guard_error "candidate state permissions cannot be verified"
    return 1
  }
  state_uid="$(int_be1_stat_uid "${state_file}")" || {
    int_be1_guard_error "candidate state owner cannot be verified"
    return 1
  }
  if [[ "${state_mode}" != "600" || "${state_uid}" != "$(id -u)" ]]; then
    int_be1_guard_error "candidate state file must be owned by the current user with mode 0600"
    return 1
  fi

  int_be1_load_candidate_state "${state_file}" || return 1

  if [[ -z "${CANDIDATE_SCHEMA:-}" || "${CANDIDATE_SCHEMA}" != delivery_int_be1_* ]]; then
    int_be1_guard_error "candidate schema name is invalid"
    return 1
  fi
  if [[ -z "${CANDIDATE_USER:-}" || "${CANDIDATE_USER}" != intbe1_* ]]; then
    int_be1_guard_error "candidate database account is invalid"
    return 1
  fi
  if [[ -z "${CANDIDATE_PASSWORD:-}" ]]; then
    int_be1_guard_error "candidate database credential is absent"
    return 1
  fi
  if [[ ! "${CANDIDATE_PORT:-}" =~ ^[0-9]+$ || "${CANDIDATE_PORT}" -lt 1024 || "${CANDIDATE_PORT}" -gt 65535 ]]; then
    int_be1_guard_error "candidate port is invalid"
    return 1
  fi
  if [[ -z "${CANDIDATE_PID:-}" || ! "${CANDIDATE_PID}" =~ ^[0-9]+$ ]] \
    || ! kill -0 "${CANDIDATE_PID}" >/dev/null 2>&1; then
    int_be1_guard_error "candidate process is not running"
    return 1
  fi
  listener_pids="$(lsof -nP -tiTCP:"${CANDIDATE_PORT}" -sTCP:LISTEN 2>/dev/null || true)"
  if ! grep -Fxq "${CANDIDATE_PID}" <<<"${listener_pids}"; then
    int_be1_guard_error "candidate PID does not own the retained listener port"
    return 1
  fi
  retained_app_jar_sha="${APP_JAR_SHA:-}"
  if [[ -z "${retained_app_jar_sha}" || ! "${retained_app_jar_sha}" =~ ^[0-9a-f]{64}$ ]]; then
    int_be1_guard_error "candidate application checksum is invalid"
    return 1
  fi
  APP_JAR="$(int_be1_process_jar "${CANDIDATE_PID}")" || {
    int_be1_guard_error "candidate application path cannot be inspected"
    return 1
  }
  if [[ -z "${APP_JAR}" || ! -f "${APP_JAR}" ]]; then
    int_be1_guard_error "candidate application jar is missing"
    return 1
  fi
  APP_JAR_SHA="$(shasum -a 256 "${APP_JAR}" | awk '{print $1}')"
  if [[ "${APP_JAR_SHA}" != "${retained_app_jar_sha}" ]]; then
    int_be1_guard_error "candidate application checksum does not match retained state"
    return 1
  fi

  if [[ "${INT_BE1_BASE_URL_EXPLICIT:-}" == "x" ]]; then
    if [[ ! "${BASE_URL}" =~ ^https?://(127\.0\.0\.1|localhost|\[::1\]):${CANDIDATE_PORT}(/|$) ]]; then
      int_be1_guard_error "explicit BASE_URL does not match the retained candidate port"
      return 1
    fi
  else
    BASE_URL="http://127.0.0.1:${CANDIDATE_PORT}"
  fi

  formal_schema="${CANDIDATE_FORMAL_SCHEMA:-delivery_platform}"
  if [[ "${INT_BE1_DB_NAME_EXPLICIT:-}" == "x" ]]; then
    if [[ "${DB_NAME}" == "${formal_schema}" ]]; then
      int_be1_guard_error "explicit DB_NAME targets the formal schema"
      return 1
    fi
    if [[ "${DB_NAME}" != "${CANDIDATE_SCHEMA}" ]]; then
      int_be1_guard_error "explicit DB_NAME does not match the retained candidate schema"
      return 1
    fi
  fi
  if [[ "${INT_BE1_DB_USER_EXPLICIT:-}" == "x" && "${DB_USER}" != "${CANDIDATE_USER}" ]]; then
    int_be1_guard_error "explicit DB_USER is not the retained restricted account"
    return 1
  fi
  if [[ "${INT_BE1_DB_PASSWORD_EXPLICIT:-}" == "x" && "${DB_PASSWORD}" != "${CANDIDATE_PASSWORD}" ]]; then
    int_be1_guard_error "explicit candidate database credential does not match retained state"
    return 1
  fi
  if [[ "${INT_BE1_DB_CONTAINER_EXPLICIT:-}" == "x" \
    && -n "${CANDIDATE_DB_CONTAINER:-}" \
    && "${DB_CONTAINER}" != "${CANDIDATE_DB_CONTAINER}" ]]; then
    int_be1_guard_error "explicit DB_CONTAINER does not match retained state"
    return 1
  fi

  DB_CONTAINER="${CANDIDATE_DB_CONTAINER:-${DB_CONTAINER:-delivery-mysql}}"
  if ! docker exec -e MYSQL_PWD="${CANDIDATE_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${CANDIDATE_USER}" -N -B \
      "${CANDIDATE_SCHEMA}" -e 'SELECT DATABASE();' >/dev/null 2>&1; then
    int_be1_guard_error "restricted account cannot access the candidate schema"
    return 1
  fi
  if docker exec -e MYSQL_PWD="${CANDIDATE_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${CANDIDATE_USER}" -N -B \
      "${formal_schema}" -e 'SELECT 1;' >/dev/null 2>&1; then
    int_be1_guard_error "restricted account can access the formal schema"
    return 1
  fi

  DB_NAME="${CANDIDATE_SCHEMA}"
  DB_USER="${CANDIDATE_USER}"
  DB_PASSWORD="${CANDIDATE_PASSWORD}"
  INT_BE1_BOUND_CANDIDATE_DB=1
}
