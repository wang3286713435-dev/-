#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
DATA_STEWARD_MAIN="${BACKEND_DIR}/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward"
DATA_STEWARD_TEST="${BACKEND_DIR}/delivery-data-steward/src/test/java/com/zhuoyu/delivery/datasteward"
MIGRATION_DIR="${BACKEND_DIR}/delivery-app/src/main/resources/db/migration"
V60="${MIGRATION_DIR}/V60__m3y5a2_dynamic_nas_source_binding.sql"
V61="${MIGRATION_DIR}/V61__m3y5a2_d1_high_confidence_governance.sql"
EXPECTED_V60_SHA256="f14a5fd569e8abeac7fa07cf2df7939974d2b7769643c05342b327683b373bda"

DYNAMIC_SERVICE="${DATA_STEWARD_MAIN}/asset/application/DynamicNasSourceBindingService.java"
FAILURE_SERVICE="${DATA_STEWARD_MAIN}/storage/StorageObjectificationFailureReclassificationService.java"
FAILURE_POLICY="${DATA_STEWARD_MAIN}/storage/StorageObjectificationFailureReclassificationPolicy.java"
AUTOPILOT="${DATA_STEWARD_MAIN}/storage/StorageObjectificationAutopilotScheduler.java"
STORAGE_SERVICE="${DATA_STEWARD_MAIN}/storage/StorageService.java"
MIGRATION_SERVICE="${DATA_STEWARD_MAIN}/storage/StorageMigrationApplicationService.java"
CONTROLLER="${DATA_STEWARD_MAIN}/storage/reconciliation/StorageReconciliationGovernanceController.java"
GOVERNANCE_SERVICE="${DATA_STEWARD_MAIN}/storage/reconciliation/StorageFileSourceGovernanceApplicationService.java"
GOVERNANCE_DTOS="${DATA_STEWARD_MAIN}/storage/reconciliation/StorageFileSourceGovernanceDtos.java"
HIGH_CONFIDENCE_SERVICE="${DATA_STEWARD_MAIN}/storage/reconciliation/StorageHighConfidenceSourceGovernanceApplicationService.java"
SCAN_LISTENER="${DATA_STEWARD_MAIN}/storage/reconciliation/StorageRelocationAmbiguityScanListener.java"
NOTIFICATION_SERVICE="${DATA_STEWARD_MAIN}/notification/DataStewardNotificationApplicationService.java"

pass() {
  printf '[PASS] %s\n' "$1"
}

fail() {
  printf '[FAIL] %s\n' "$1" >&2
  exit 1
}

require_contains() {
  local file="$1"
  local text="$2"
  local label="$3"
  rg -Fq -- "${text}" "${file}" || fail "${label}"
}

require_not_contains() {
  local file="$1"
  local text="$2"
  local label="$3"
  if rg -Fq -- "${text}" "${file}"; then
    fail "${label}"
  fi
}

command -v rg >/dev/null 2>&1 || fail "缺少 rg，无法执行静态门禁"

[[ -f "${V60}" && -f "${V61}" ]] || fail "V60/V61 迁移文件不完整"
actual_v60_sha256="$(shasum -a 256 "${V60}" | awk '{print $1}')"
[[ "${actual_v60_sha256}" == "${EXPECTED_V60_SHA256}" ]] \
  || fail "V60 已被修改，必须保持逐字节不变"
require_contains "${V61}" "candidate_identity_hash CHAR(64)" "V61 缺候选身份哈希"
require_contains "${V61}" "rule_version VARCHAR(32)" "V61 缺规则版本"
require_contains "${V61}" "data_file_source_governance_observations" "V61 缺稳定观察表"
require_contains "${V61}" "data_file_source_governance_executions" "V61 缺执行证据表"
require_contains "${V61}" "observed_path_digest" "V61 历史分组回填未纳入路径身份"
"${ROOT_DIR}/scripts/dev/check-miniapp-migrations.sh"
pass "V60 保持不变，V61 为当前最高迁移且具备稳定观察/执行证据"

require_contains "${CONTROLLER}" '@GetMapping("/file-source-governance/groups")' \
  "缺 groups 列表路由"
require_contains "${CONTROLLER}" '@GetMapping("/file-source-governance/groups/{groupId}")' \
  "缺 groups detail 路由"
require_contains "${CONTROLLER}" '@PostMapping("/file-source-governance/groups/{groupId}:resolve")' \
  "缺 groups resolve 路由"
require_contains "${GOVERNANCE_DTOS}" "long totalGroups" "列表契约必须返回 totalGroups"
require_contains "${GOVERNANCE_DTOS}" "int manualGroupTarget" "列表契约缺 manualGroupTarget"
require_contains "${GOVERNANCE_DTOS}" "List<GovernanceCandidateResponse> candidates" \
  "detail 顶层缺 candidates"
require_contains "${GOVERNANCE_DTOS}" "List<GovernanceGroupMemberResponse> members" \
  "detail 顶层缺 members"
require_contains "${GOVERNANCE_SERVICE}" 'normalized.matches("\\d+")' \
  "运行时未拒绝 numeric opaque id"
require_contains "${GOVERNANCE_SERVICE}" "GROUP BY grouped.project_id" \
  "人工组目标未按项目统计"
require_contains "${GOVERNANCE_SERVICE}" "'PENDING', 'DEFERRED', 'WAITING_RESCAN'" \
  "人工组目标未限定活动治理状态"
pass "groups/detail/resolve、totalGroups、flat detail 与每项目 100 组口径已冻结"

require_not_contains "${DYNAMIC_SERVICE}" "sha256File" \
  "扫描 observe 热路径不得执行完整文件 SHA"
require_contains "${DYNAMIC_SERVICE}" "GOVERNANCE_REQUIRED" \
  "扫描候选未先进入不可执行治理证据"
require_contains "${DYNAMIC_SERVICE}" "candidateIdentityHash" \
  "改绑分组未包含 observed path 候选身份"
require_contains "${HIGH_CONFIDENCE_SERVICE}" "listener-hash-budget-bytes" \
  "扫描 listener 缺总字节预算"
require_contains "${HIGH_CONFIDENCE_SERVICE}" "autopilot-hash-max-file-bytes" \
  "Autopilot 缺单文件阈值"
require_contains "${HIGH_CONFIDENCE_SERVICE}" "WAIT_FULL_CHECKSUM" \
  "超预算文件未保持 WAIT_FULL_CHECKSUM"
require_contains "${HIGH_CONFIDENCE_SERVICE}" "LinkOption.NOFOLLOW_LINKS" \
  "完整 SHA 未使用 NOFOLLOW"
require_contains "${HIGH_CONFIDENCE_SERVICE}" "candidate.startsWith(root)" \
  "完整 SHA 未限制在项目 mapping 根目录"
pass "scan hot path 无完整 SHA，完整校验仅在带文件/总量预算的小批治理中执行"

require_contains "${AUTOPILOT}" "runAutomaticBatch()" "既有 tick 未接失败池自动收敛"
require_contains "${AUTOPILOT}" "enrichPendingChecksumBatch()" "既有 tick 未推进历史等待 SHA"
require_contains "${AUTOPILOT}" "applyEligibleAutopilotBatch()" "既有 tick 未应用高置信小批"
require_contains "${AUTOPILOT}" "refreshPendingProjectNotifications(10)" \
  "既有 tick 未刷新治理通知"
require_contains "${SCAN_LISTENER}" "recordCompletedScanEvidence(event)" \
  "既有扫描 listener 未登记完整扫描证据"
require_not_contains "${HIGH_CONFIDENCE_SERVICE}" "@Scheduled" \
  "高置信治理不得新建第二定时 Worker"
require_contains "${NOTIFICATION_SERVICE}" "refreshPendingProjectNotifications(" \
  "小时系统通知刷新链未接治理通知"
pass "自动治理复用现有 Autopilot/扫描 listener，小时通知不依赖 Autopilot RUNNING"

for disposition in \
  AUTO_RETRY RECLASSIFY_AND_RETRY WAIT_SOURCE_STABILITY GOVERNANCE_REQUIRED \
  OBJECT_REPAIR_REQUIRED PROJECT_CIRCUIT_OPEN GLOBAL_PAUSED; do
  require_contains "${FAILURE_POLICY}" "\"${disposition}\"" \
    "失败重分类缺少 ${disposition}"
done
require_not_contains "${FAILURE_SERVICE}" "current_binding.row_version" \
  "安全重试不得把普通 re-observation rowVersion 变化当内容变化"
require_contains "${FAILURE_SERVICE}" "current_binding.size_bytes = :snapshotSizeBytes" \
  "安全重试缺 size 快照"
require_contains "${FAILURE_SERVICE}" "current_binding.source_mtime_millis = :snapshotMtimeMillis" \
  "安全重试缺 mtime 快照"
require_contains "${FAILURE_SERVICE}" "current_binding.source_path_digest = :snapshotPathDigest" \
  "安全重试缺 path digest 快照"
require_contains "${FAILURE_SERVICE}" "LOWER(current_binding.checksum) = LOWER(:snapshotChecksum)" \
  "安全重试缺完整 SHA 快照"
pass "失败池七类状态完整，重试依据不可变内容快照而非观察 rowVersion"

require_contains "${GOVERNANCE_SERVICE}" "Boolean.TRUE.equals(request.confirmed())" \
  "人工整改缺 confirmed=true"
require_contains "${GOVERNANCE_SERVICE}" "GROUP_VERSION_CONFLICT" \
  "人工整改缺组行版本 CAS"
require_contains "${GOVERNANCE_SERVICE}" "requireProjectAdmin(userId, group.projectId())" \
  "人工整改缺实时项目管理员权限"
require_contains "${GOVERNANCE_SERVICE}" "auditLogApplicationService.record(" \
  "人工整改缺审计"
require_contains "${GOVERNANCE_SERVICE}" "notifyProjectRoleUsers(" \
  "治理通知未发送项目管理员"
require_contains "${GOVERNANCE_SERVICE}" "notifySuperAdmins(" \
  "无项目管理员时未回退超级管理员"
require_contains "${GOVERNANCE_SERVICE}" '"/data-steward/quality?projectId="' \
  "通知跳转参数不是前端 projectId"
pass "人工整改具备 confirmed、rowVersion、实时权限、审计及管理员通知回退"

require_contains "${HIGH_CONFIDENCE_SERVICE}" "applyIndependentCopy(" \
  "MARK_INDEPENDENT_COPY 缺真实业务闭环"
require_contains "${HIGH_CONFIDENCE_SERVICE}" "insertIndependentFileAssetIfAbsent(" \
  "独立副本未创建独立业务台账"
require_contains "${HIGH_CONFIDENCE_SERVICE}" "recordObjectificationScanObservation(" \
  "独立副本未接入现有对象化证据"
require_contains "${STORAGE_SERVICE}" "reusableProjectObject(" \
  "对象化未查找同项目可复用字节"
require_contains "${STORAGE_SERVICE}" "foreign_file.project_id <> :projectId" \
  "对象字节复用缺跨项目排除"
require_contains "${MIGRATION_SERVICE}" "upsertFileObjectVersion(" \
  "对象字节复用未建立独立文件版本"
pass "同 SHA 仅复用同项目对象字节，业务文件/版本台账保持独立"

if [[ "${M3Y5A2_D1_SKIP_TESTS:-0}" != "1" ]]; then
  data_steward_tests="$(
    printf '%s' \
      "DynamicNasSourceBindingServiceSafetyTest," \
      "DataStewardNotificationApplicationServiceTest," \
      "StorageObjectificationAutopilotSchedulerTest," \
      "StorageObjectificationFailureReclassificationPolicyTest," \
      "StorageObjectificationFailureReclassificationServiceTest," \
      "StorageServiceProjectObjectReuseTest," \
      "StorageFileSourceGovernanceContractTest," \
      "StorageHighConfidenceSourceGovernanceApplicationServiceTest," \
      "StorageHighConfidenceSourceGovernanceBudgetTest," \
      "StorageHighConfidenceSourceGovernancePolicyTest," \
      "StorageRelocationAmbiguityScanListenerTest"
  )"
  (
    cd "${BACKEND_DIR}"
    ./mvnw -pl delivery-data-steward -am \
      -Dtest="${data_steward_tests}" \
      -Dsurefire.failIfNoSpecifiedTests=false test
  )

  unset M3Y5A2_V60_FRESH_URL
  unset M3Y5A2_V60_UPGRADE_URL
  unset M3Y5A2_V60_MULTI_ACTIVE_URL
  unset M3Y5A2_V60_NON_SHA_URL
  unset M3Y5A2_MIGRATION_TEST_USERNAME
  unset M3Y5A2_MIGRATION_TEST_PASSWORD
  (
    cd "${BACKEND_DIR}"
    ./mvnw -pl delivery-app -am \
      -Dtest=M3y5a2MigrationSafetyTest \
      -Dsurefire.failIfNoSpecifiedTests=false test
  )
  pass "D1 隔离专项与 V60/V61 静态迁移测试通过"
else
  pass "按 M3Y5A2_D1_SKIP_TESTS=1 跳过 Maven 专项"
fi

pass "M3Y-5A2-D1 高置信治理候选门禁通过"
