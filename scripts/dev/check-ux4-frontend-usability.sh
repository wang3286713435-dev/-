#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ROUTER_FILE="${ROOT_DIR}/frontend/src/router/index.ts"
AUTH_STORE="${ROOT_DIR}/frontend/src/stores/auth.ts"
LOGIN_PAGE="${ROOT_DIR}/frontend/src/modules/auth/pages/LoginPage.vue"
APP_LAYOUT="${ROOT_DIR}/frontend/src/modules/core/layout/AppLayout.vue"
QUALITY_PAGE="${ROOT_DIR}/frontend/src/modules/data-steward/pages/DataQualityWorklistPage.vue"
STORAGE_PAGE="${ROOT_DIR}/frontend/src/modules/data-steward/pages/ObjectStorageOverviewPage.vue"

require_file() {
  local file="$1"
  local label="$2"
  if [[ ! -f "${file}" ]]; then
    printf '[FAIL] 缺少%s：%s\n' "${label}" "${file}" >&2
    exit 1
  fi
}

require_text() {
  local file="$1"
  local text="$2"
  local label="$3"
  if ! rg -Fq "${text}" "${file}"; then
    printf '[FAIL] %s\n' "${label}" >&2
    exit 1
  fi
}

require_file "${QUALITY_PAGE}" '精简数据质量工作页'
require_file "${STORAGE_PAGE}" '精简对象存储控制台'

require_text "${ROUTER_FILE}" 'DataQualityWorklistPage.vue' '数据质量默认路由仍未切换到治理工作页。'
require_text "${ROUTER_FILE}" 'ObjectStorageOverviewPage.vue' '对象存储默认路由仍未切换到精简控制台。'
require_text "${ROUTER_FILE}" "name: 'data-steward-quality-diagnostics'" '缺少超级管理员数据质量诊断路由。'
require_text "${ROUTER_FILE}" "name: 'data-steward-storage-diagnostics'" '缺少超级管理员对象存储诊断路由。'
require_text "${ROUTER_FILE}" 'navigationPending' '路由切换尚无即时进度状态。'
require_text "${ROUTER_FILE}" 'prefetchPrimaryRouteComponents' '主要页面尚未在空闲时间预取。'

require_text "${AUTH_STORE}" 'profileBootstrapPending' '登录后的用户资料加载尚未与凭据登录拆开。'
require_text "${LOGIN_PAGE}" 'beginProfileBootstrap' '登录页尚未在进入壳层前启动后台资料校验。'
require_text "${APP_LAYOUT}" 'app-layout__bootstrap' '应用壳层缺少用户资料加载状态。'

if rg -Fq 'fetchAssetQualityOverview' "${QUALITY_PAGE}"; then
  printf '[FAIL] 默认数据质量页仍依赖会超时的旧质量总览。\n' >&2
  exit 1
fi

for forbidden in '真实NAS' '真实 NAS' '全部/真实NAS'; do
  if rg -Fq "${forbidden}" "${QUALITY_PAGE}" "${STORAGE_PAGE}"; then
    printf '[FAIL] 默认工作页仍展示无决策价值的技术筛选：%s\n' "${forbidden}" >&2
    exit 1
  fi
done

require_text "${QUALITY_PAGE}" '源文件已恢复，重新检查' '重新检查仍未与已修复语义区分。'
require_text "${QUALITY_PAGE}" 'loadState' '数据质量页尚未区分加载、空数据和失败。'
require_text "${STORAGE_PAGE}" 'cachedStorageSnapshot' '对象存储页尚未提供返回即显的成功快照。'

printf '[PASS] UX4 默认工作页、诊断隔离、登录壳层和导航反馈契约完整。\n'
