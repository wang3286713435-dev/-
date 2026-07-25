#!/usr/bin/env bash
# AUTH-2: project permission matrix and business profile visibility smoke check.
set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
RUN_ID="$(date +%s)-$RANDOM"
EMPLOYEE_USER="auth2.user.${RUN_ID}"
EMPLOYEE_PHONE="139$(printf "%08d" "$((RANDOM * RANDOM % 100000000))")"
EMPLOYEE_PASSWORD="Auth2@123"

PASS=0
FAIL=0
ADMIN_TOKEN=""
EMPLOYEE_TOKEN=""
PROJECT_ID=""
EMPLOYEE_ID=""

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

request_json() {
  local method="$1"
  local token="$2"
  local path="$3"
  local payload="${4:-}"
  if [[ -n "${payload}" ]]; then
    curl -sS -X "${method}" "${BASE_URL}${path}" \
      -H "Content-Type: application/json" \
      ${token:+-H "Authorization: Bearer ${token}"} \
      -d "${payload}"
  else
    curl -sS -X "${method}" "${BASE_URL}${path}" \
      ${token:+-H "Authorization: Bearer ${token}"}
  fi
}

get_json() {
  request_json GET "$1" "$2"
}

post_json() {
  request_json POST "$1" "$2" "$3"
}

put_json() {
  request_json PUT "$1" "$2" "$3"
}

delete_json() {
  request_json DELETE "$1" "$2"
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

login_employee() {
  local response
  response="$(post_json "" "/api/core/auth/login" "{\"username\":\"${EMPLOYEE_USER}\",\"password\":\"${EMPLOYEE_PASSWORD}\"}")"
  assert_ok "${response}"
  EMPLOYEE_TOKEN="$(json_expr "${response}" "data['data']['accessToken']")"
}

set_employee_role() {
  local role_code="$1"
  local payload
  if [[ "${role_code}" == "NONE" ]]; then
    payload='{"assignments":[],"confirmed":true}'
  else
    payload="{\"assignments\":[{\"projectId\":${PROJECT_ID},\"roleCodes\":[\"${role_code}\"]}],\"confirmed\":true}"
  fi
  local response
  response="$(put_json "${ADMIN_TOKEN}" "/api/core/users/${EMPLOYEE_ID}/project-roles" "${payload}")"
  assert_ok "${response}"
}

cleanup() {
  if [[ -n "${ADMIN_TOKEN}" && -n "${EMPLOYEE_ID}" ]]; then
    delete_json "${ADMIN_TOKEN}" "/api/core/users/${EMPLOYEE_ID}" >/dev/null || true
  fi
}
trap cleanup EXIT

echo "--- 1. Admin login and role option check ---"
login_response="$(post_json "" "/api/core/auth/login" "{\"username\":\"${ADMIN_USER}\",\"password\":\"${ADMIN_PASSWORD}\"}")"
if assert_ok "${login_response}"; then
  ADMIN_TOKEN="$(json_expr "${login_response}" "data['data']['accessToken']")"
  pass "超级管理员登录成功"
else
  fail "超级管理员登录失败"
  exit 1
fi

roles_response="$(get_json "${ADMIN_TOKEN}" "/api/core/roles/project-assignable")"
if assert_ok "${roles_response}" && RESPONSE="${roles_response}" python3 - <<'PY'; then
import json
import os
rows = json.loads(os.environ["RESPONSE"])["data"]
labels = {row["code"]: row["name"] for row in rows}
assert labels == {
    "PROJECT_OWNER": "项目负责人",
    "BIM_LEAD": "BIM 负责人",
    "DELIVERY_MEMBER": "交付人员",
    "PARTICIPANT": "参与者",
    "OBSERVER": "观察者",
}, labels
PY
  pass "项目角色模板已返回五个默认角色包"
else
  fail "项目权限级别返回异常"
fi

projects_response="$(get_json "${ADMIN_TOKEN}" "/api/data-steward/assets/projects")"
if assert_ok "${projects_response}"; then
  PROJECT_ID="$(json_expr "${projects_response}" "next((row['projectId'] for row in data['data'] if row.get('businessProfile') is not None), data['data'][0]['projectId'] if data['data'] else '')")"
  [[ -n "${PROJECT_ID}" ]] && pass "选中权限测试项目 ${PROJECT_ID}" || fail "没有可测试项目"
else
  fail "项目列表读取失败"
fi

echo ""
echo "--- 2. Create temporary employee ---"
create_payload="$(python3 - <<PY
import json
print(json.dumps({
    "username": "${EMPLOYEE_USER}",
    "phoneNumber": "${EMPLOYEE_PHONE}",
    "displayName": "AUTH2 权限矩阵临时账号",
    "departmentName": "权限验证",
    "password": "${EMPLOYEE_PASSWORD}"
}, ensure_ascii=False))
PY
)"
create_response="$(post_json "${ADMIN_TOKEN}" "/api/core/users" "${create_payload}")"
if assert_ok "${create_response}"; then
  EMPLOYEE_ID="$(json_expr "${create_response}" "data['data']['userId']")"
  pass "临时员工账号创建成功"
else
  fail "临时员工账号创建失败"
  exit 1
fi

echo ""
echo "--- 3. Participant cannot see financial fields ---"
set_employee_role "DELIVERY_MEMBER"
login_employee
participant_profile="$(get_json "${EMPLOYEE_TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/business-profile")"
participant_projects="$(get_json "${EMPLOYEE_TOKEN}" "/api/data-steward/assets/projects")"
participant_update="$(put_json "${EMPLOYEE_TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/business-profile" '{"contractAmount":1,"receivedAmount":1,"paymentStatus":"PARTIAL"}')"
if assert_ok "${participant_profile}" \
  && assert_ok "${participant_projects}" \
  && assert_not_ok "${participant_update}" \
  && RESPONSE="${participant_profile}" python3 - <<'PY' \
  && RESPONSE="${participant_projects}" PROJECT_ID="${PROJECT_ID}" python3 - <<'PY'; then
import json
import os
row = json.loads(os.environ["RESPONSE"])["data"]
assert set(row) == {"projectId", "projectCode", "projectName", "membersSummary"}, row
for forbidden in (
    "financialVisible", "editable", "budgetAmount", "contractAmount",
    "receivedAmount", "paymentProgressPercent", "businessRemark",
):
    assert forbidden not in row, row
PY
import json
import os
project_id = int(os.environ["PROJECT_ID"])
rows = json.loads(os.environ["RESPONSE"])["data"]
row = next(item for item in rows if item["projectId"] == project_id)
profile = row["businessProfile"]
assert profile["financialVisible"] is False, profile
assert profile["contractAmount"] is None, profile
assert profile["receivedAmount"] is None, profile
assert profile["paymentProgressPercent"] is None, profile
PY
  pass "参与角色只看到脱敏经营信息，且不能修改"
else
  fail "参与角色经营信息脱敏或写入门禁异常"
fi

echo ""
echo "--- 4. Project manager can see financial fields ---"
set_employee_role "PROJECT_OWNER"
login_employee
manager_profile="$(get_json "${EMPLOYEE_TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/business-profile")"
if assert_ok "${manager_profile}" && RESPONSE="${manager_profile}" python3 - <<'PY'; then
import json
import os
row = json.loads(os.environ["RESPONSE"])["data"]
assert row["financialVisible"] is True, row
assert row["editable"] is True, row
assert "contractAmount" in row, row
assert "paymentProgressPercent" in row, row
PY
  pass "管理角色可查看并维护项目经营信息"
else
  fail "管理角色经营信息可见性异常"
fi

echo ""
echo "--- 5. No project permission is denied ---"
set_employee_role "NONE"
login_employee
no_access_profile="$(get_json "${EMPLOYEE_TOKEN}" "/api/data-steward/projects/${PROJECT_ID}/business-profile")"
if assert_not_ok "${no_access_profile}"; then
  pass "无权限项目不能读取经营信息"
else
  fail "无权限项目仍可读取经营信息"
fi

for payload in "${roles_response}" "${participant_profile}" "${participant_projects}" "${participant_update}" "${manager_profile}" "${no_access_profile}"; do
  assert_no_forbidden "AUTH-2 payload" "${payload}"
done
pass "响应未泄露真实路径、对象 key、token 或 secret"

echo ""
echo "AUTH-2 project permission matrix check: PASS=${PASS} FAIL=${FAIL}"
if [[ "${FAIL}" -ne 0 ]]; then
  exit 1
fi
