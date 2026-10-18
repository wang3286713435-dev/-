#!/usr/bin/env bash
# PLM-3D: platform business profile writeback to Feishu + payment risk placeholders.
set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
RUN_ID="$(date +%s)-$RANDOM"
ORDINARY_USER="plm3d.viewer.${RUN_ID}"
TEST_PASSWORD="Plm3d@123"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"

PASS=0
FAIL=0
ADMIN_TOKEN=""
ORDINARY_TOKEN=""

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
scope = {'__builtins__': {}, 'data': payload, 'len': len, 'sum': sum, 'str': str, 'int': int, 'next': next, 'all': all}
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
  mysql_exec "UPDATE core_users SET deleted=1, status='DISABLED' WHERE username='${ORDINARY_USER}';" >/dev/null 2>&1 || true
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
echo "--- 2. Feishu writeback preview is read-only and sanitized ---"
health_response="$(get_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/health")"
if assert_ok "${health_response}" && assert_no_forbidden "plm3d health" "${health_response}"; then
  configured="$(json_expr "${health_response}" "data['data']['configured']")"
  pass "飞书同步健康状态可读且脱敏"
else
  configured="false"
  fail "飞书同步健康状态失败"
fi

if [[ "${configured}" != "true" ]]; then
  fail "PLM-3D 需要已配置飞书 API 才能验证双向同步预览"
  exit 1
fi

preview_response="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/bindings:preview-push" '{"maxRecords":500}')"
if assert_ok "${preview_response}" && assert_no_forbidden "plm3d preview-push" "${preview_response}"; then
  total="$(json_expr "${preview_response}" "data['data']['totalCount']")"
  changed="$(json_expr "${preview_response}" "data['data']['changedCount']")"
  applied="$(json_expr "${preview_response}" "data['data']['applied']")"
  [[ "${applied}" == "false" ]] && pass "平台到飞书回填预览不会写表" || fail "回填预览 applied 不应为 true"
  [[ "${total}" -ge 0 && "${changed}" -ge 0 ]] && pass "回填预览返回已绑定项目和变化数量" || fail "回填预览统计异常"
else
  fail "平台到飞书回填预览失败"
fi

not_confirmed="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/bindings:push" '{"maxRecords":500,"confirmed":false}')"
if assert_not_ok "${not_confirmed}" && assert_no_forbidden "plm3d not-confirmed" "${not_confirmed}"; then
  pass "未确认时不能回填飞书表"
else
  fail "未确认回填未被拒绝"
fi

risk_response="$(get_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/payment-risks")"
if assert_ok "${risk_response}" && assert_no_forbidden "plm3d payment-risks" "${risk_response}"; then
  has_placeholder="$(json_expr "${risk_response}" "all(('notificationPlaceholder' in row) for row in data['data'])")"
  [[ "${has_placeholder}" == "true" ]] && pass "回款风险返回通知占位符" || fail "回款风险缺少通知占位符"
else
  fail "回款风险读取失败"
fi

echo ""
echo "--- 3. Ordinary user cannot preview or push Feishu writeback ---"
mysql_exec "INSERT INTO core_users (username, password_hash, display_name, status) VALUES ('${ORDINARY_USER}', '{noop}${TEST_PASSWORD}', 'PLM3D普通用户', 'ACTIVE') ON DUPLICATE KEY UPDATE password_hash=VALUES(password_hash), status='ACTIVE', deleted=0;" >/dev/null
ordinary_login="$(post_json "" "/api/core/auth/login" "{\"username\":\"${ORDINARY_USER}\",\"password\":\"${TEST_PASSWORD}\"}")"
if assert_ok "${ordinary_login}"; then
  ORDINARY_TOKEN="$(json_expr "${ordinary_login}" "data['data']['accessToken']")"
  pass "普通用户登录成功"
else
  fail "普通用户登录失败"
fi

ordinary_preview="$(post_json "${ORDINARY_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/bindings:preview-push" '{"maxRecords":1}')"
ordinary_push="$(post_json "${ORDINARY_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/bindings:push" '{"maxRecords":1,"confirmed":true}')"
ordinary_risks="$(get_json "${ORDINARY_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/payment-risks")"
if assert_not_ok "${ordinary_preview}" && assert_not_ok "${ordinary_push}" && assert_not_ok "${ordinary_risks}"; then
  pass "普通用户不能读取或执行平台到飞书回填"
else
  fail "普通用户飞书回填权限未收紧"
fi

echo ""
echo "--- 4. Static contract checks ---"
python3 - <<'PY'
from pathlib import Path
client = Path('backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/project/feishu/FeishuBitableClient.java').read_text()
controller = Path('backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/project/controller/ProjectBusinessProfileFeishuSyncController.java').read_text()
page = Path('frontend/src/modules/data-steward/pages/AssetCatalogPage.vue').read_text()
assert 'updateRecord(' in client and '.PUT(' in client
assert 'bindings:preview-push' in controller and 'bindings:push' in controller and 'payment-risks' in controller
assert '预览回填飞书' in page and '回填飞书表' in page and '回款风险提示' in page
PY
pass "飞书更新、预览、确认回填和风险提示契约已接入"

if [[ "${PLM3D_ALLOW_FEISHU_WRITE:-0}" == "1" ]]; then
  echo ""
  echo "--- 5. Optional live writeback ---"
  push_response="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/feishu-sync/bindings:push" '{"maxRecords":500,"confirmed":true}')"
  if assert_ok "${push_response}" && assert_no_forbidden "plm3d live push" "${push_response}"; then
    pass "可选真实回填飞书执行成功"
  else
    fail "可选真实回填飞书执行失败"
  fi
else
  pass "默认未执行真实飞书写入，避免验收误改表格"
fi

for payload in "${health_response}" "${preview_response}" "${not_confirmed}" "${risk_response}" "${ordinary_preview}" "${ordinary_push}" "${ordinary_risks}"; do
  assert_no_forbidden "plm3d payload" "${payload}"
done
pass "PLM-3D 响应未包含 token、secret、真实路径、对象 key 或 SQL"

echo ""
echo "PLM-3D Feishu writeback/risk check: PASS=${PASS} FAIL=${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
