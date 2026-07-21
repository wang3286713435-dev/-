#!/usr/bin/env bash
# COLLAB-BIM-V1A shared foundation gate. Requires a retained INT-BE-1 candidate.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
INT_BE1_BASE_URL_EXPLICIT="${BASE_URL+x}"
INT_BE1_DB_NAME_EXPLICIT="${DB_NAME+x}"
INT_BE1_DB_USER_EXPLICIT="${DB_USER+x}"
INT_BE1_DB_PASSWORD_EXPLICIT="${DB_PASSWORD+x}"
INT_BE1_DB_CONTAINER_EXPLICIT="${DB_CONTAINER+x}"
BASE_URL="${BASE_URL:-http://127.0.0.1:18184}"
INT_BE1_STATE_FILE="${INT_BE1_STATE_FILE:-/tmp/delivery-int-be1-runtime/state.env}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-}"
DB_USER="${DB_USER:-}"
DB_PASSWORD="${DB_PASSWORD:-}"

# shellcheck source=scripts/dev/lib/int-be1-candidate-db.sh
source "${ROOT_DIR}/scripts/dev/lib/int-be1-candidate-db.sh"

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

candidate_exec() {
  local sql="$1"
  docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
    mysql --default-character-set=utf8mb4 -u"${DB_USER}" -N -B "${DB_NAME}" -e "${sql}"
}

assert_zero() {
  local label="$1"
  local sql="$2"
  local actual
  actual="$(candidate_exec "${sql}")"
  if [[ "${actual}" == "0" ]]; then
    pass "${label}"
  else
    fail "${label}: ${actual}"
  fi
}

printf 'COLLAB-BIM-V1A shared foundation isolated gate\n'

if ! int_be1_bind_candidate_db; then
  exit 1
fi

if curl -fsS --connect-timeout 2 --max-time 10 "${BASE_URL}/actuator/health" \
  | grep -q '"status":"UP"'; then
  pass "18184 candidate is healthy and bound to the retained isolated schema"
else
  fail "18184 candidate is not healthy"
  exit 1
fi

MIGRATIONS="$(candidate_exec "
  SELECT GROUP_CONCAT(version ORDER BY CAST(version AS UNSIGNED))
  FROM flyway_schema_history
  WHERE success=1 AND version IN ('55','56','57','58');
")"
if [[ "${MIGRATIONS}" == "55,56,57,58" ]]; then
  pass "V55-V58 are applied in order in the isolated candidate"
else
  fail "isolated candidate migration chain is incomplete: ${MIGRATIONS}"
fi

SCHEMA_CONTRACT="$(candidate_exec "
  SELECT CONCAT(
    (SELECT COUNT(*) FROM information_schema.tables
      WHERE table_schema=DATABASE() AND table_name IN (
        'data_file_revisions','data_file_revision_objects',
        'collab_model_upload_sessions','collab_asset_access_sessions')),
    ':',
    (SELECT COUNT(*) FROM information_schema.columns
      WHERE table_schema=DATABASE() AND (
        (table_name='data_file_resources' AND column_name='current_revision_id') OR
        (table_name='data_model_integrations' AND column_name='published_revision_id') OR
        (table_name='visualization_lightweight_jobs' AND column_name='source_revision_id') OR
        (table_name='visualization_conversion_jobs' AND column_name='source_revision_id') OR
        (table_name='core_project_business_profiles' AND column_name='row_version'))),
    ':',
    (SELECT COUNT(*) FROM information_schema.referential_constraints
      WHERE constraint_schema=DATABASE() AND constraint_name IN (
        'fk_data_model_project_file','fk_data_model_project_section',
        'fk_data_model_published_revision','fk_data_file_current_revision',
        'fk_vlj_source_revision','fk_conversion_source_revision',
        'fk_collab_viewer_job_revision','fk_collab_workspace_principal'))
  );
")"
if [[ "${SCHEMA_CONTRACT}" == "4:5:8" ]]; then
  pass "revision, upload, access, business and project-scoped schema contracts exist"
else
  fail "shared schema contract mismatch: ${SCHEMA_CONTRACT}"
fi

assert_zero "revision number is unique per logical file" "
  SELECT COUNT(*) FROM (
    SELECT project_id,file_id,revision_no,COUNT(*) c
    FROM data_file_revisions
    GROUP BY project_id,file_id,revision_no HAVING c>1
  ) x;
"
assert_zero "one physical object version cannot belong to two revisions" "
  SELECT COUNT(*) FROM (
    SELECT object_version_id,COUNT(*) c
    FROM data_file_revision_objects
    GROUP BY object_version_id HAVING c>1
  ) x;
"
assert_zero "one revision has at most one current readable copy" "
  SELECT COUNT(*) FROM (
    SELECT revision_id,COUNT(*) c
    FROM data_file_revision_objects
    WHERE current_read=1 AND retired_at IS NULL
    GROUP BY revision_id HAVING c>1
  ) x;
"
assert_zero "file current pointer only targets a READY revision of the same file" "
  SELECT COUNT(*)
  FROM data_file_resources f
  LEFT JOIN data_file_revisions r
    ON r.project_id=f.project_id AND r.file_id=f.id AND r.id=f.current_revision_id
  WHERE f.current_revision_id IS NOT NULL
    AND (r.id IS NULL OR r.status<>'READY');
"
assert_zero "legacy backfill does not infer model business revisions" "
  SELECT COUNT(*)
  FROM data_file_revisions r
  JOIN data_model_integrations m
    ON m.project_id=r.project_id AND m.model_file_id=r.file_id AND m.deleted=0
  WHERE r.source_upload_session_id LIKE 'LEGACY:PROVEN-V1:%';
"

assert_zero "PARTICIPANT has no missing required project permissions" "
  SELECT COUNT(*)
  FROM collab_roles r
  CROSS JOIN (
    SELECT 'FILE' module_code,'VIEW' action_code UNION ALL
    SELECT 'FILE','PREVIEW' UNION ALL SELECT 'FILE','DOWNLOAD' UNION ALL
    SELECT 'BIM','VIEW' UNION ALL SELECT 'BIM','CREATE' UNION ALL
    SELECT 'BIM','DOWNLOAD' UNION ALL SELECT 'BIM','UPLOAD_VERSION'
  ) required
  LEFT JOIN collab_role_permissions rp
    ON rp.project_id=r.project_id AND rp.role_id=r.id
   AND rp.module_code=required.module_code AND rp.action_code=required.action_code
   AND rp.data_scope='PROJECT'
  WHERE r.role_type='SYSTEM' AND r.code='PARTICIPANT' AND rp.id IS NULL;
"
assert_zero "PARTICIPANT has no excessive FILE or BIM permissions" "
  SELECT COUNT(*)
  FROM collab_role_permissions rp
  JOIN collab_roles r ON r.project_id=rp.project_id AND r.id=rp.role_id
  WHERE r.role_type='SYSTEM' AND r.code='PARTICIPANT'
    AND rp.module_code IN ('FILE','BIM')
    AND NOT (
      (rp.module_code='FILE' AND rp.action_code IN ('VIEW','PREVIEW','DOWNLOAD')) OR
      (rp.module_code='BIM' AND rp.action_code IN ('VIEW','CREATE','DOWNLOAD','UPLOAD_VERSION'))
    );
"
assert_zero "external participants have no default FILE or BIM permission" "
  SELECT COUNT(*)
  FROM collab_role_permissions rp
  JOIN collab_roles r ON r.project_id=rp.project_id AND r.id=rp.role_id
  WHERE r.role_type='SYSTEM' AND r.code='EXTERNAL_PARTICIPANT'
    AND rp.module_code IN ('FILE','BIM');
"

PROJECT_FILE_PAIR="$(candidate_exec "
  SELECT CONCAT(p.id,':',f.id)
  FROM core_projects p
  JOIN data_file_resources f ON f.project_id<>p.id AND f.deleted=0
  WHERE p.deleted=0
  ORDER BY p.id,f.id LIMIT 1;
")"
if [[ -n "${PROJECT_FILE_PAIR}" ]]; then
  CROSS_PROJECT_ID="${PROJECT_FILE_PAIR%%:*}"
  CROSS_FILE_ID="${PROJECT_FILE_PAIR##*:}"
  NEGATIVE_NAME="__foundation_cross_project_$$"
  if candidate_exec "
    INSERT INTO data_model_integrations(project_id,name,model_file_id,version_no,status)
    VALUES (${CROSS_PROJECT_ID},'${NEGATIVE_NAME}',${CROSS_FILE_ID},'V1','DRAFT');
  " >/dev/null 2>&1; then
    candidate_exec "DELETE FROM data_model_integrations WHERE name='${NEGATIVE_NAME}';" >/dev/null
    fail "cross-project model/file dirty relation was accepted"
  else
    pass "cross-project model/file dirty relation fails closed"
  fi
else
  fail "isolated snapshot has no cross-project file fixture"
fi

PROJECT_NODE_PAIR="$(candidate_exec "
  SELECT CONCAT(f.project_id,':',f.id,':',n.id)
  FROM data_file_resources f
  JOIN masterdata_section_nodes n ON n.project_id<>f.project_id AND n.deleted=0
  WHERE f.deleted=0
  ORDER BY f.project_id,f.id,n.id LIMIT 1;
")"
if [[ -n "${PROJECT_NODE_PAIR}" ]]; then
  NODE_PROJECT_ID="${PROJECT_NODE_PAIR%%:*}"
  PAIR_REST="${PROJECT_NODE_PAIR#*:}"
  NODE_FILE_ID="${PAIR_REST%%:*}"
  CROSS_NODE_ID="${PAIR_REST##*:}"
  NEGATIVE_NAME="__foundation_cross_node_$$"
  if candidate_exec "
    INSERT INTO data_model_integrations(
      project_id,name,model_file_id,version_no,status,section_node_id
    ) VALUES (
      ${NODE_PROJECT_ID},'${NEGATIVE_NAME}',${NODE_FILE_ID},'V1','DRAFT',${CROSS_NODE_ID}
    );
  " >/dev/null 2>&1; then
    candidate_exec "DELETE FROM data_model_integrations WHERE name='${NEGATIVE_NAME}';" >/dev/null
    fail "cross-project model/section dirty relation was accepted"
  else
    pass "cross-project model/section dirty relation fails closed"
  fi
else
  fail "isolated snapshot has no cross-project section fixture"
fi

if docker exec -e MYSQL_PWD="${DB_PASSWORD}" "${DB_CONTAINER}" \
  mysql -u"${DB_USER}" -N -B "${CANDIDATE_FORMAL_SCHEMA:-delivery_platform}" \
  -e 'SELECT 1;' >/dev/null 2>&1; then
  fail "candidate account can read the formal schema"
else
  pass "candidate account cannot read or write the formal schema"
fi

printf '\nCOLLAB-BIM-V1A shared foundation result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
