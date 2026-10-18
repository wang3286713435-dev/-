#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-123456}"
PROJECT_ID="${PROJECT_ID:-503}"
DB_CONTAINER="${DB_CONTAINER:-delivery-mysql}"
DB_NAME="${DB_NAME:-delivery_platform}"
DB_USER="${DB_USER:-root}"
DB_PASSWORD="${DB_PASSWORD:-root123}"

PASS=0
FAIL=0

pass() { printf '  [PASS] %s\n' "$1"; PASS=$((PASS + 1)); }
fail() { printf '  [FAIL] %s\n' "$1"; FAIL=$((FAIL + 1)); }

mysql_exec() {
  docker exec "${DB_CONTAINER}" mysql -u"${DB_USER}" -p"${DB_PASSWORD}" \
    "${DB_NAME}" -N -B -e "$1"
}

assert_safe_payload() {
  local name="$1" payload="$2"
  if PAYLOAD="${payload}" python3 - <<'PY'
import os

payload = os.environ["PAYLOAD"].lower()
forbidden = (
    "/volumes", "smb://", "nas://", "storage_path", "storageuri",
    "storage_uri", '"bucket"', "object_key", "objectkey", "http://glandar",
    "https://glandar", '"token"', '"secret"', '"password"', "raw row", '"sql"'
)
hits = [item for item in forbidden if item in payload]
assert not hits, hits
PY
  then
    pass "${name} 禁出字段扫描通过"
  else
    fail "${name} 存在底层路径、凭据或原始存储字段"
  fi
}

echo "=== BIM-LW0 multi-provider contract ==="

echo "-- unauthenticated capability guard --"
UNAUTH_BODY="$(mktemp)"
UNAUTH_STATUS="$(curl -sS -o "${UNAUTH_BODY}" -w '%{http_code}' \
  "${BASE_URL}/api/visualization-adapter/providers/capabilities")"
if [[ "${UNAUTH_STATUS}" == "401" || "${UNAUTH_STATUS}" == "403" ]]; then
  pass "未登录 capability API 被拒绝 (${UNAUTH_STATUS})"
else
  fail "未登录 capability API 未被拒绝 (${UNAUTH_STATUS})"
fi
rm -f "${UNAUTH_BODY}"

echo "-- login and switch to real project --"
LOGIN_RESPONSE="$(curl -sS -X POST "${BASE_URL}/api/core/auth/login" \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"${ADMIN_USER}\",\"password\":\"${ADMIN_PASSWORD}\"}")"
TOKEN="$(LOGIN_RESPONSE="${LOGIN_RESPONSE}" python3 - <<'PY'
import json, os
payload = json.loads(os.environ["LOGIN_RESPONSE"])
assert payload["code"] == "OK", payload
print(payload["data"]["accessToken"])
PY
)"
CURRENT_PROJECT_ID="$(LOGIN_RESPONSE="${LOGIN_RESPONSE}" python3 - <<'PY'
import json, os
value = json.loads(os.environ["LOGIN_RESPONSE"])["data"].get("currentProjectId")
print("" if value is None else value)
PY
)"
if [[ "${CURRENT_PROJECT_ID}" != "${PROJECT_ID}" ]]; then
  SWITCH_RESPONSE="$(curl -sS -X POST "${BASE_URL}/api/core/projects/${PROJECT_ID}:switch" \
    -H "Authorization: Bearer ${TOKEN}")"
  TOKEN="$(SWITCH_RESPONSE="${SWITCH_RESPONSE}" python3 - <<'PY'
import json, os
payload = json.loads(os.environ["SWITCH_RESPONSE"])
assert payload["code"] == "OK", payload
print(payload["data"]["accessToken"])
PY
)"
fi
pass "管理员登录并切换到项目 ${PROJECT_ID}"

RVT_FILE_ID="$(mysql_exec "
  SELECT id FROM data_file_resources
  WHERE project_id=${PROJECT_ID} AND deleted=0 AND LOWER(original_name) LIKE '%.rvt'
  ORDER BY id LIMIT 1;")"
CROSS_PROJECT_FILE_ID="$(mysql_exec "
  SELECT id FROM data_file_resources
  WHERE project_id<>${PROJECT_ID} AND deleted=0
  ORDER BY id LIMIT 1;")"
if [[ -z "${RVT_FILE_ID}" || -z "${CROSS_PROJECT_FILE_ID}" ]]; then
  echo "缺少真实 RVT 或跨项目文件样本，无法执行只读契约检查。" >&2
  exit 1
fi

JOB_COUNT_BEFORE="$(mysql_exec "SELECT COUNT(1) FROM visualization_lightweight_jobs;")"

echo "-- provider registry --"
CAPABILITIES_RESPONSE="$(curl -sS \
  "${BASE_URL}/api/visualization-adapter/providers/capabilities" \
  -H "Authorization: Bearer ${TOKEN}")"
if CAPABILITIES_RESPONSE="${CAPABILITIES_RESPONSE}" python3 - <<'PY'
import json, os

payload = json.loads(os.environ["CAPABILITIES_RESPONSE"])
assert payload["code"] == "OK", payload
providers = payload["data"]
assert len(providers) == 5, providers
by_id = {item["providerId"]: item for item in providers}
assert set(by_id) == {
    "NATIVE_GLTF", "OPEN_IFC", "BLENDER", "REVIT_BRIDGE", "GLANDAR_LEGACY"
}, by_id
assert by_id["GLANDAR_LEGACY"]["defaultForNewJobs"] is False
assert by_id["NATIVE_GLTF"]["implementationState"] == "AVAILABLE", by_id["NATIVE_GLTF"]
for provider_id in ("OPEN_IFC", "REVIT_BRIDGE"):
    state = by_id[provider_id]["implementationState"]
    assert state == "PLANNED", (provider_id, state)
    assert state not in ("AVAILABLE", "READY"), (provider_id, state)
blender_state = by_id["BLENDER"]["implementationState"]
assert blender_state in ("AVAILABLE", "NOT_CONFIGURED"), blender_state
PY
then
  pass "五个 provider、NATIVE_GLTF/BLENDER 运行态及规划/legacy 边界正确"
else
  fail "provider capability 契约不符合 LW0"
fi
assert_safe_payload "capability API" "${CAPABILITIES_RESPONSE}"

echo "-- real RVT preview route --"
OPTIONS_RESPONSE="$(curl -sS \
  "${BASE_URL}/api/visualization-adapter/projects/${PROJECT_ID}/files/${RVT_FILE_ID}/preview-options" \
  -H "Authorization: Bearer ${TOKEN}")"
if OPTIONS_RESPONSE="${OPTIONS_RESPONSE}" python3 - <<'PY'
import json, os

payload = json.loads(os.environ["OPTIONS_RESPONSE"])
assert payload["code"] == "OK", payload
data = payload["data"]
assert data["sourceExtension"] == "RVT", data
options = data["options"]
primary = next(item for item in options if item["profile"] == "IFC_BIM")
legacy = next(item for item in options if item["profile"] == "LEGACY_BIM")
assert primary["availability"] == "PLANNED", primary
assert primary["recommended"] is True, primary
assert primary["pipelineProviders"] == ["REVIT_BRIDGE", "OPEN_IFC"], primary
assert primary["fallbackProfile"] == "LEGACY_BIM", primary
assert primary["componentDataExpected"] is True, primary
assert legacy["pipelineProviders"] == ["GLANDAR_LEGACY"], legacy
assert legacy["availability"] in ("LEGACY_AVAILABLE", "LEGACY_UNAVAILABLE"), legacy
assert legacy["recommended"] is False, legacy
PY
then
  pass "503 真实 RVT 返回桥接主路线和独立 legacy option"
else
  fail "503 真实 RVT preview options 契约错误"
fi
assert_safe_payload "preview options API" "${OPTIONS_RESPONSE}"

echo "-- cross-project ownership guard --"
CROSS_RESPONSE="$(curl -sS \
  "${BASE_URL}/api/visualization-adapter/projects/${PROJECT_ID}/files/${CROSS_PROJECT_FILE_ID}/preview-options" \
  -H "Authorization: Bearer ${TOKEN}")"
if CROSS_RESPONSE="${CROSS_RESPONSE}" python3 - <<'PY'
import json, os
payload = json.loads(os.environ["CROSS_RESPONSE"])
assert payload.get("code") != "OK", payload
PY
then
  pass "跨项目 fileId 被文件归属校验拒绝"
else
  fail "跨项目 fileId 意外通过"
fi

JOB_COUNT_AFTER="$(mysql_exec "SELECT COUNT(1) FROM visualization_lightweight_jobs;")"
if [[ "${JOB_COUNT_BEFORE}" == "${JOB_COUNT_AFTER}" ]]; then
  pass "只读查询前后 lightweight job 数量不变 (${JOB_COUNT_AFTER})"
else
  fail "只读查询意外创建任务 (${JOB_COUNT_BEFORE} -> ${JOB_COUNT_AFTER})"
fi

echo "-- OpenAPI --"
OPENAPI_RESPONSE="$(curl -sS "${BASE_URL}/v3/api-docs")"
if OPENAPI_RESPONSE="${OPENAPI_RESPONSE}" python3 - <<'PY'
import json, os
paths = json.loads(os.environ["OPENAPI_RESPONSE"])["paths"]
assert "/api/visualization-adapter/providers/capabilities" in paths
assert "/api/visualization-adapter/projects/{projectId}/files/{fileId}/preview-options" in paths
PY
then
  pass "OpenAPI 包含两个 BIM-LW0 只读接口"
else
  fail "OpenAPI 缺少 BIM-LW0 接口"
fi

echo "=== RESULT: PASS=${PASS} FAIL=${FAIL} ==="
[[ "${FAIL}" -eq 0 ]]
