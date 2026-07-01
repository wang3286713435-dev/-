#!/usr/bin/env bash
# PLM-3C Feishu project-to-platform project binding check.
set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"
RUN_ID="$(date +%s)-$RANDOM"
SMOKE_RECORD="plm3c-smoke-${RUN_ID}"
SMOKE_PROJECT_CODE="PLM3C-BIND-${RUN_ID}"
SMOKE_PROJECT_NAME="PLM-3C 飞书绑定验证项目"
TARGET_PROJECT_ID=""
ORDINARY_USER="plm3c.viewer.${RUN_ID}"
TEST_PASSWORD="Plm3c@123"

PASS=0
FAIL=0
ADMIN_TOKEN=""
ORDINARY_TOKEN=""
SMOKE_PROJECT_ID=""

pass() { PASS=$((PASS + 1)); printf '  [PASS] %s\n' "$1"; }
fail() { FAIL=$((FAIL + 1)); printf '  [FAIL] %s\n' "$1" >&2; }

mysql_exec() {
  docker exec "${DB_CONTAINER}" mysql --default-character-set=utf8mb4 -u"${DB_USER}" -p"${DB_PASSWORD}" "${DB_NAME}" -N -B -e "$1"
}

post_json() {
  local token="$1" path="$2" payload="$3"
  curl -sS -X POST "${BASE_URL}${path}" \
    -H "Content-Type: application/json" \
    ${token:+-H "Authorization: Bearer ${token}"} \
    -d "${payload}"
}

get_json() {
  local token="$1" path="$2"
  curl -sS "${BASE_URL}${path}" ${token:+-H "Authorization: Bearer ${token}"}
}

json_expr() {
  local response="$1" expr="$2"
  RESPONSE="${response}" EXPR="${expr}" python3 - <<'PY'
import json, os
payload = json.loads(os.environ['RESPONSE'])
scope = {'__builtins__': {}, 'data': payload, 'len': len, 'any': any, 'all': all, 'next': next, 'str': str, 'int': int}
value = eval(os.environ['EXPR'], scope, scope)
if value is None:
    print('')
elif isinstance(value, bool):
    print('true' if value else 'false')
else:
    print(value)
PY
}

assert_ok() {
  local response="$1"
  RESPONSE="${response}" python3 - <<'PY'
import json, os
payload = json.loads(os.environ['RESPONSE'])
assert payload.get('code') == 'OK', payload
assert payload.get('traceId'), payload
PY
}

assert_not_ok() {
  local response="$1"
  RESPONSE="${response}" python3 - <<'PY'
import json, os
payload = json.loads(os.environ['RESPONSE'])
assert payload.get('code') != 'OK', payload
assert payload.get('traceId'), payload
PY
}

assert_no_forbidden() {
  local label="$1" payload="$2"
  LABEL="${label}" PAYLOAD="${payload}" python3 - <<'PY'
import os, re
label = os.environ['LABEL']
payload = os.environ['PAYLOAD']
patterns = [
    r'/Volumes(?:/|$)', r'smb://', r'nas://', r'storage_path', r'storage_uri',
    r'storagePath', r'storageUri', r'object_key', r'objectKey', r'"bucket"\s*:',
    r'\bSQL\b', r'raw row', r'tenant_access_token', r'app_secret', r'access_token',
    r'Authorization', r'Bearer ', r'token', r'secret', r'password'
]
hits = [p for p in patterns if re.search(p, payload, re.IGNORECASE)]
assert not hits, f'{label} leaked forbidden fields: {hits}\n{payload}'
PY
}

cleanup() {
  if [[ -n "${SMOKE_PROJECT_ID}" && -n "${ADMIN_TOKEN}" ]]; then
    post_json "${ADMIN_TOKEN}" "/api/data-steward/assets/projects/${SMOKE_PROJECT_ID}:archive" "{\"confirmed\":true,\"confirmText\":\"${SMOKE_PROJECT_CODE}\"}" >/dev/null 2>&1 || true
  fi
  if [[ -n "${SMOKE_PROJECT_ID}" ]]; then
    mysql_exec "UPDATE core_projects SET deleted=1, asset_status='ARCHIVED', status='ARCHIVED' WHERE id=${SMOKE_PROJECT_ID} AND code='${SMOKE_PROJECT_CODE}';" >/dev/null 2>&1 || true
  fi
  mysql_exec "UPDATE core_users SET deleted=1, status='DISABLED' WHERE username='${ORDINARY_USER}';" >/dev/null 2>&1 || true
  mysql_exec "UPDATE core_project_feishu_sync_bindings SET deleted=1, sync_status='TEST_CLEANED' WHERE feishu_record_id='${SMOKE_RECORD}';" >/dev/null 2>&1 || true
}
trap cleanup EXIT

echo "--- 1. Login super administrator ---"
login_response="$(post_json "" "/api/core/auth/login" "{\"username\":\"${ADMIN_USER}\",\"password\":\"${ADMIN_PASSWORD}\"}")"
if assert_ok "${login_response}"; then
  ADMIN_TOKEN="$(json_expr "${login_response}" "data['data']['accessToken']")"
  pass "超级管理员登录成功"
else
  fail "超级管理员登录失败"
fi

echo ""
echo "--- 2. Create isolated project for binding smoke ---"
create_payload="$(python3 - <<PY
import json
print(json.dumps({
    "code": "${SMOKE_PROJECT_CODE}",
    "name": "${SMOKE_PROJECT_NAME}",
    "industryType": "BUILDING_MEP",
    "projectStage": "PREPARATION",
    "projectManagerName": "PLM-3C Smoke",
    "ownerOrgName": "卓羽智能数据中台",
    "assetSource": "MANUAL"
}, ensure_ascii=False))
PY
)"
create_response="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/assets/projects:lifecycle-create" "${create_payload}")"
if assert_ok "${create_response}" && assert_no_forbidden "plm3c create smoke project" "${create_response}"; then
  SMOKE_PROJECT_ID="$(json_expr "${create_response}" "data['data']['projectId']")"
  TARGET_PROJECT_ID="${SMOKE_PROJECT_ID}"
  [[ -n "${TARGET_PROJECT_ID}" ]] && pass "已创建临时项目用于飞书绑定验证：${TARGET_PROJECT_ID}" || fail "临时项目响应缺少 projectId"
else
  fail "临时项目创建失败"
fi

if [[ -z "${TARGET_PROJECT_ID}" ]]; then
  echo "PLM-3C Feishu project binding check: PASS=${PASS} FAIL=${FAIL}"
  exit 1
fi

echo ""
echo "--- 3. Feishu binding health and list are safe ---"
health_response="$(get_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/health")"
if assert_ok "${health_response}" && assert_no_forbidden "plm3c health" "${health_response}"; then
  configured="$(json_expr "${health_response}" "data['data']['configured']")"
  status="$(json_expr "${health_response}" "data['data']['status']")"
  pass "飞书同步健康状态已脱敏：${status}"
else
  configured="false"
  fail "飞书同步健康状态失败"
fi

if [[ "${configured}" == "true" ]]; then
  bindings_response="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/bindings" '{"maxRecords":3}')"
  if assert_ok "${bindings_response}" && assert_no_forbidden "plm3c bindings" "${bindings_response}"; then
    count="$(json_expr "${bindings_response}" "len(data['data']['rows'])")"
    [[ "${count}" -gt 0 ]] && pass "飞书绑定列表可读取：${count} 条" || fail "飞书绑定列表为空"
  else
    fail "飞书绑定列表读取失败"
  fi
else
  pass "飞书未配置时跳过 live 绑定列表读取"
fi

echo ""
echo "--- 4. Binding requires confirmation ---"
not_confirmed="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/bindings:bind" "{\"feishuRecordId\":\"${SMOKE_RECORD}\",\"projectId\":${TARGET_PROJECT_ID},\"confirmed\":false}")"
if assert_not_ok "${not_confirmed}" && assert_no_forbidden "plm3c not confirmed" "${not_confirmed}"; then
  pass "未确认时不能建立飞书项目映射"
else
  fail "未确认绑定未被拒绝"
fi

echo ""
echo "--- 5. Manual binding has priority over code/name matching ---"
bind_response="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/bindings:bind" "{\"feishuRecordId\":\"${SMOKE_RECORD}\",\"projectId\":${TARGET_PROJECT_ID},\"confirmed\":true}")"
if assert_ok "${bind_response}" && assert_no_forbidden "plm3c bind" "${bind_response}"; then
  status="$(json_expr "${bind_response}" "data['data']['bindingStatus']")"
  [[ "${status}" == "BOUND" ]] && pass "测试飞书记录已绑定到平台项目" || fail "绑定状态不正确：${status}"
else
  fail "绑定接口失败"
fi

csv_payload="$(SMOKE_RECORD="${SMOKE_RECORD}" python3 - <<'PY'
import json, os
csv = '飞书记录ID,项目编号,项目名称,合同总额\n' + os.environ['SMOKE_RECORD'] + ',NO-MATCH-CODE,不存在的合同项目,12345'
print(json.dumps({'sourceName':'plm3c-smoke.csv','csvText':csv,'confirmed':False}, ensure_ascii=False))
PY
)"
preview_response="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/import-preview" "${csv_payload}")"
if assert_ok "${preview_response}" && assert_no_forbidden "plm3c import preview" "${preview_response}"; then
  match_status="$(json_expr "${preview_response}" "data['data']['rows'][0]['matchStatus']")"
  matched_id="$(json_expr "${preview_response}" "data['data']['rows'][0]['matchedProjectId']")"
  [[ "${match_status}" == "MATCHED_BY_FEISHU_BINDING" && "${matched_id}" == "${TARGET_PROJECT_ID}" ]] \
    && pass "导入预览优先按人工绑定匹配项目" \
    || fail "导入预览未按绑定匹配：${match_status}/${matched_id}"
else
  fail "导入预览绑定优先级验证失败"
fi

unbind_response="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/bindings:unbind" "{\"feishuRecordId\":\"${SMOKE_RECORD}\",\"confirmed\":true}")"
if assert_ok "${unbind_response}" && assert_no_forbidden "plm3c unbind" "${unbind_response}"; then
  unbind_status="$(json_expr "${unbind_response}" "data['data']['bindingStatus']")"
  [[ "${unbind_status}" == "UNBOUND" ]] && pass "测试飞书记录已解绑" || fail "解绑状态不正确：${unbind_status}"
else
  fail "解绑接口失败"
fi

echo ""
echo "--- 6. Ordinary user cannot inspect or manage bindings ---"
mysql_exec "INSERT INTO core_users (username, password_hash, display_name, status) VALUES ('${ORDINARY_USER}', '{noop}${TEST_PASSWORD}', 'PLM3C普通用户', 'ACTIVE') ON DUPLICATE KEY UPDATE password_hash=VALUES(password_hash), status='ACTIVE', deleted=0;" >/dev/null
ordinary_login="$(post_json "" "/api/core/auth/login" "{\"username\":\"${ORDINARY_USER}\",\"password\":\"${TEST_PASSWORD}\"}")"
if assert_ok "${ordinary_login}"; then
  ORDINARY_TOKEN="$(json_expr "${ordinary_login}" "data['data']['accessToken']")"
  pass "普通用户登录成功"
else
  fail "普通用户登录失败"
fi
ordinary_bindings="$(post_json "${ORDINARY_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/bindings" '{"maxRecords":1}')"
ordinary_bind="$(post_json "${ORDINARY_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/bindings:bind" "{\"feishuRecordId\":\"${SMOKE_RECORD}\",\"projectId\":${TARGET_PROJECT_ID},\"confirmed\":true}")"
ordinary_unbind="$(post_json "${ORDINARY_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/bindings:unbind" "{\"feishuRecordId\":\"${SMOKE_RECORD}\",\"confirmed\":true}")"
if assert_not_ok "${ordinary_bindings}" && assert_not_ok "${ordinary_bind}" && assert_not_ok "${ordinary_unbind}"; then
  pass "普通用户不能查看或管理飞书项目映射"
else
  fail "普通用户飞书映射权限未收紧"
fi

for payload in "${health_response}" "${not_confirmed}" "${bind_response}" "${preview_response}" "${unbind_response}" "${ordinary_bindings}" "${ordinary_bind}" "${ordinary_unbind}"; do
  assert_no_forbidden "plm3c payload" "${payload}"
done
pass "PLM-3C 响应未包含 token、secret、真实路径、对象 key 或 SQL"

echo ""
echo "PLM-3C Feishu project binding check: PASS=${PASS} FAIL=${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
