#!/usr/bin/env bash
# Feishu project statistics -> platform project business profile import smoke check.
set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"
RUN_ID="$(date +%s)-$RANDOM"
PROJECT_CODE="FEISHU-IMP-${RUN_ID}"
PROJECT_NAME="飞书导入验证项目-${RUN_ID}"
ORDINARY_USER="feishu.import.viewer.${RUN_ID}"
TEST_PASSWORD="FeishuImport@123"

PASS=0
FAIL=0
ADMIN_TOKEN=""
PROJECT_ID=""

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

mysql_exec() {
  docker exec "${DB_CONTAINER}" mysql --default-character-set=utf8mb4 -u"${DB_USER}" -p"${DB_PASSWORD}" "${DB_NAME}" -N -B -e "$1"
}

post_json() {
  local token="$1"
  local path="$2"
  local payload="$3"
  curl -sS -X POST "${BASE_URL}${path}" \
    -H "Content-Type: application/json" \
    ${token:+-H "Authorization: Bearer ${token}"} \
    -d "${payload}"
}

get_json() {
  local token="$1"
  local path="$2"
  curl -sS "${BASE_URL}${path}" \
    ${token:+-H "Authorization: Bearer ${token}"}
}

json_expr() {
  local response="$1"
  local expr="$2"
  RESPONSE="${response}" EXPR="${expr}" python3 - <<'PY'
import json
import os
data = json.loads(os.environ["RESPONSE"])
scope = {
    "__builtins__": {},
    "data": data,
    "len": len,
    "all": all,
    "any": any,
    "next": next,
    "str": str,
    "int": int,
    "float": float,
}
value = eval(os.environ["EXPR"], scope, scope)
if value is None:
    print("")
elif isinstance(value, bool):
    print("true" if value else "false")
else:
    print(value)
PY
}

assert_ok() {
  local response="$1"
  RESPONSE="${response}" python3 - <<'PY'
import json
import os
data = json.loads(os.environ["RESPONSE"])
assert data.get("code") == "OK", data
assert data.get("traceId"), data
PY
}

assert_not_ok() {
  local response="$1"
  RESPONSE="${response}" python3 - <<'PY'
import json
import os
data = json.loads(os.environ["RESPONSE"])
assert data.get("code") != "OK", data
assert data.get("traceId"), data
PY
}

assert_no_forbidden() {
  local label="$1"
  local payload="$2"
  LABEL="${label}" PAYLOAD="${payload}" python3 - <<'PY'
import os
import re
label = os.environ["LABEL"]
payload = os.environ["PAYLOAD"]
patterns = [
    r"/Volumes(?:/|$)",
    r"smb://",
    r"nas://",
    r"storage_path",
    r"storage_uri",
    r"storagePath",
    r"storageUri",
    r"object_key",
    r"objectKey",
    r'"bucket"\s*:',
    r"\bbucket\b",
    r"\bSQL\b",
    r"raw row",
    r"token",
    r"secret",
    r"password",
]
hits = [pattern for pattern in patterns if re.search(pattern, payload, re.IGNORECASE)]
assert not hits, f"{label} leaked forbidden fields: {hits}\n{payload}"
PY
}

import_payload() {
  local confirmed="$1"
  CSV_TEXT="${CSV_TEXT}" CONFIRMED="${confirmed}" python3 - <<'PY'
import json
import os
print(json.dumps({
    "sourceName": "feishu-smoke.csv",
    "csvText": os.environ["CSV_TEXT"],
    "confirmed": os.environ["CONFIRMED"].lower() == "true",
}, ensure_ascii=False))
PY
}

cleanup() {
  if [[ -n "${PROJECT_ID}" && -n "${ADMIN_TOKEN}" ]]; then
    post_json "${ADMIN_TOKEN}" "/api/data-steward/assets/projects/${PROJECT_ID}:archive" "{\"confirmed\":true,\"confirmText\":\"${PROJECT_CODE}\"}" >/dev/null || true
  fi
  mysql_exec "UPDATE core_users SET deleted=1, status='DISABLED' WHERE username='${ORDINARY_USER}';" >/dev/null 2>&1 || true
}
trap cleanup EXIT

echo "--- 1. Login super administrator and create a temporary project ---"
login_response="$(post_json "" "/api/core/auth/login" "{\"username\":\"${ADMIN_USER}\",\"password\":\"${ADMIN_PASSWORD}\"}")"
if assert_ok "${login_response}"; then
  ADMIN_TOKEN="$(json_expr "${login_response}" "data['data']['accessToken']")"
  pass "超级管理员登录成功"
else
  fail "超级管理员登录失败"
fi

create_payload="$(PROJECT_CODE="${PROJECT_CODE}" PROJECT_NAME="${PROJECT_NAME}" python3 - <<'PY'
import json
import os
print(json.dumps({
    "code": os.environ["PROJECT_CODE"],
    "name": os.environ["PROJECT_NAME"],
    "industryType": "BUILDING_MEP",
    "projectStage": "PREPARATION",
    "projectManagerName": "Feishu Import Smoke",
    "ownerOrgName": "卓羽智能",
    "assetSource": "MANUAL"
}, ensure_ascii=False))
PY
)"
create_response="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/assets/projects:lifecycle-create" "${create_payload}")"
if assert_ok "${create_response}" && assert_no_forbidden "create project" "${create_response}"; then
  PROJECT_ID="$(json_expr "${create_response}" "data['data']['projectId']")"
  [[ -n "${PROJECT_ID}" ]] && pass "临时项目创建成功 ${PROJECT_ID}" || fail "临时项目响应缺少 projectId"
else
  fail "临时项目创建失败"
fi

if [[ -z "${PROJECT_ID}" ]]; then
  echo "Feishu business profile import check: PASS=${PASS} FAIL=${FAIL}"
  exit 1
fi

CSV_TEXT="$(PROJECT_CODE="${PROJECT_CODE}" PROJECT_NAME="${PROJECT_NAME}" python3 - <<'PY'
import os
rows = [
    ["项目编号", "项目名称", "飞书记录ID", "合同甲方", "合同总额", "币种", "项目进度", "回款进度", "已回款", "第一阶段", "第二阶段", "计划交付日期"],
    [os.environ["PROJECT_CODE"], os.environ["PROJECT_NAME"], "rec-feishu-smoke-001", "深圳测试甲方", "¥1,000,000", "CNY", "75%", "1%", "10000", "¥300,000", "¥300,000", "2026/12/31"],
    ["NO-MATCH-FEISHU-001", "飞书未匹配项目", "rec-feishu-smoke-002", "未知甲方", "200000", "CNY", "10%", "0%", "0", "0", "", "2027-01-01"],
]
def esc(value):
    value = str(value)
    if any(ch in value for ch in [",", '"', "\n"]):
        return '"' + value.replace('"', '""') + '"'
    return value
print("\n".join(",".join(esc(cell) for cell in row) for row in rows))
PY
)"

echo ""
echo "--- 2. Preview import without writing data ---"
preview_response="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/import-preview" "$(import_payload false)")"
if assert_ok "${preview_response}" && assert_no_forbidden "feishu import preview" "${preview_response}"; then
  RESPONSE="${preview_response}" PROJECT_CODE="${PROJECT_CODE}" python3 - <<'PY'
import json
import os
payload = json.loads(os.environ["RESPONSE"])["data"]
assert payload["applied"] is False, payload
assert payload["totalCount"] == 2, payload
assert payload["matchedCount"] == 1, payload
assert payload["unmatchedCount"] == 1, payload
assert payload["changedCount"] == 1, payload
matched = next(row for row in payload["rows"] if row["projectCode"] == os.environ["PROJECT_CODE"])
assert matched["matchStatus"] == "MATCHED_BY_CODE", matched
assert matched["action"] in {"CREATE", "UPDATE"}, matched
assert float(matched["contractAmount"]) == 1000000.0, matched
assert float(matched["receivedAmount"]) == 600000.0, matched
assert matched["paymentStatus"] == "PARTIAL", matched
assert matched["contractClientName"] == "深圳测试甲方", matched
assert round(float(matched["projectProgressPercent"]), 2) == 75.0, matched
assert matched["feishuRecordId"] == "rec-feishu-smoke-001", matched
assert matched["stagePaymentSummaryJson"], matched
assert "第一阶段" in matched["stagePaymentSummaryJson"], matched
unmatched = next(row for row in payload["rows"] if row["projectCode"] == "NO-MATCH-FEISHU-001")
assert unmatched["matchStatus"] == "UNMATCHED", unmatched
assert unmatched["action"] == "SKIP", unmatched
PY
  pass "导入预览能区分匹配项目、未匹配项目和待更新字段"
else
  fail "导入预览失败或响应泄露禁止字段"
fi

profile_before="$(get_json "${ADMIN_TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/business-profile")"
if assert_ok "${profile_before}"; then
  RESPONSE="${profile_before}" python3 - <<'PY'
import json
import os
data = json.loads(os.environ["RESPONSE"])["data"]
assert data.get("contractAmount") is None, data
assert data.get("receivedAmount") is None, data
PY
  pass "预览阶段没有写入项目属性"
else
  fail "预览后读取项目属性失败"
fi

echo ""
echo "--- 3. Apply requires confirmed=true and writes matched rows only ---"
not_confirmed_response="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/import-apply" "$(import_payload false)")"
if assert_not_ok "${not_confirmed_response}"; then
  pass "未确认导入被拒绝"
else
  fail "未确认导入未被拒绝"
fi

apply_response="$(post_json "${ADMIN_TOKEN}" "/api/data-steward/projects/business-profiles/import-apply" "$(import_payload true)")"
if assert_ok "${apply_response}" && assert_no_forbidden "feishu import apply" "${apply_response}"; then
  RESPONSE="${apply_response}" python3 - <<'PY'
import json
import os
payload = json.loads(os.environ["RESPONSE"])["data"]
assert payload["applied"] is True, payload
assert payload["matchedCount"] == 1, payload
assert payload["unmatchedCount"] == 1, payload
assert payload["appliedCount"] == 1, payload
PY
  pass "确认后仅写入匹配项目，未匹配项目不会自动创建"
else
  fail "确认导入失败或响应泄露禁止字段"
fi

profile_after="$(get_json "${ADMIN_TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/business-profile")"
if assert_ok "${profile_after}" && assert_no_forbidden "profile after import" "${profile_after}"; then
  RESPONSE="${profile_after}" python3 - <<'PY'
import json
import os
data = json.loads(os.environ["RESPONSE"])["data"]
assert float(data["contractAmount"]) == 1000000.0, data
assert float(data["receivedAmount"]) == 600000.0, data
assert round(float(data["paymentProgressPercent"]), 2) == 60.0, data
assert data["paymentStatus"] == "PARTIAL", data
assert data["plannedDeliveryDate"] == "2026-12-31", data
assert data["contractClientName"] == "深圳测试甲方", data
assert round(float(data["projectProgressPercent"]), 2) == 75.0, data
assert round(float(data["sourcePaymentProgressPercent"]), 2) == 60.0, data
assert data["feishuRecordId"] == "rec-feishu-smoke-001", data
assert data["profileSource"] == "FEISHU", data
assert data["lastSyncDirection"] == "FEISHU_TO_PLATFORM", data
assert data["lastSyncedAt"], data
assert data["stagePaymentSummaryJson"], data
assert "合同甲方" in data["businessRemark"], data
assert "项目进度：75%" in data["businessRemark"], data
PY
  pass "项目属性已写入飞书记录、甲方、项目/回款进度、阶段回款、计划交付和同步来源"
else
  fail "导入后项目属性读取失败"
fi

echo ""
echo "--- 4. Non-super-admin cannot import ---"
mysql_exec "INSERT INTO core_users (username, password_hash, display_name, status)
VALUES ('${ORDINARY_USER}', '{noop}${TEST_PASSWORD}', '飞书导入普通用户', 'ACTIVE')
ON DUPLICATE KEY UPDATE password_hash=VALUES(password_hash), status='ACTIVE', deleted=0;" >/dev/null
ordinary_login="$(post_json "" "/api/core/auth/login" "{\"username\":\"${ORDINARY_USER}\",\"password\":\"${TEST_PASSWORD}\"}")"
assert_ok "${ordinary_login}"
ORDINARY_TOKEN="$(json_expr "${ordinary_login}" "data['data']['accessToken']")"
ordinary_preview="$(post_json "${ORDINARY_TOKEN}" "/api/data-steward/projects/business-profiles/import-preview" "$(import_payload false)")"
ordinary_apply="$(post_json "${ORDINARY_TOKEN}" "/api/data-steward/projects/business-profiles/import-apply" "$(import_payload true)")"
if assert_not_ok "${ordinary_preview}" && assert_not_ok "${ordinary_apply}"; then
  pass "普通用户导入预览和确认写入均被拒绝"
else
  fail "普通用户导入权限未收紧"
fi

echo ""
echo "--- 5. Audit and forbidden field scan ---"
audit_count="$(mysql_exec "SELECT COUNT(1) FROM core_audit_logs WHERE action_code='project.business-profile.import' AND target_id='feishu-smoke.csv';")"
if [[ "${audit_count}" -ge 1 ]]; then
  pass "确认导入已写审计日志"
else
  fail "确认导入审计日志缺失"
fi

for payload in "${preview_response}" "${not_confirmed_response}" "${apply_response}" "${profile_after}" "${ordinary_preview}"; do
  assert_no_forbidden "feishu import payload" "${payload}"
done
pass "飞书导入响应未包含真实路径、对象 key、SQL、token、secret 等禁出字段"

echo ""
echo "Feishu business profile import check: PASS=${PASS} FAIL=${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
