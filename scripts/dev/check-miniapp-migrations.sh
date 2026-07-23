#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
MIGRATION_DIR="${ROOT_DIR}/backend/delivery-app/src/main/resources/db/migration"
FIXED_BASE_REF="375a5651ab1d1ed5b0994f042931768170ba7811"
BASE_REF="${MINIAPP_BASE_REF:-${FIXED_BASE_REF}}"
EXPECTED_NEW_MIGRATION="V59__miniapp_minimum_launch_hardening.sql"

pass() {
  printf '[PASS] %s\n' "$1"
}

fail() {
  printf '[FAIL] %s\n' "$1" >&2
  exit 1
}

[[ "${BASE_REF}" == "${FIXED_BASE_REF}" ]] \
  || fail "DB-0 必须使用固定 BASE-0 SHA ${FIXED_BASE_REF}"
git -C "${ROOT_DIR}" cat-file -e "${BASE_REF}^{commit}" 2>/dev/null \
  || fail "无法解析固定 BASE-0 SHA"
git -C "${ROOT_DIR}" merge-base --is-ancestor "${BASE_REF}" HEAD \
  || fail "当前 HEAD 不包含固定 BASE-0"

TMP_DIR="$(mktemp -d /tmp/miniapp-db0-migrations.XXXXXX)"
trap 'rm -rf "${TMP_DIR}"' EXIT

git -C "${ROOT_DIR}" ls-tree -r --name-only "${BASE_REF}" \
  backend/delivery-app/src/main/resources/db/migration \
  | sed 's#^.*/##' | sort >"${TMP_DIR}/base.txt"
find "${MIGRATION_DIR}" -maxdepth 1 -type f -name 'V*__*.sql' \
  -exec basename {} \; | sort >"${TMP_DIR}/current.txt"

duplicates="$(
  sed -nE 's/^V([0-9]+)__.*/\1/p' "${TMP_DIR}/current.txt" \
    | sort -n | uniq -d | paste -sd ',' -
)"
[[ -z "${duplicates}" ]] || fail "Flyway 版本重复：${duplicates}"

comm -23 "${TMP_DIR}/base.txt" "${TMP_DIR}/current.txt" >"${TMP_DIR}/deleted.txt"
[[ ! -s "${TMP_DIR}/deleted.txt" ]] \
  || fail "BASE-0 迁移被删除：$(paste -sd ',' "${TMP_DIR}/deleted.txt")"

comm -13 "${TMP_DIR}/base.txt" "${TMP_DIR}/current.txt" >"${TMP_DIR}/added.txt"
[[ "$(wc -l <"${TMP_DIR}/added.txt" | tr -d ' ')" == "1" ]] \
  || fail "DB-0 相对 BASE-0 必须且只能新增 1 个迁移"
[[ "$(cat "${TMP_DIR}/added.txt")" == "${EXPECTED_NEW_MIGRATION}" ]] \
  || fail "唯一新增迁移必须是 ${EXPECTED_NEW_MIGRATION}"

while IFS= read -r migration_name; do
  git -C "${ROOT_DIR}" show \
    "${BASE_REF}:backend/delivery-app/src/main/resources/db/migration/${migration_name}" \
    >"${TMP_DIR}/base-migration.sql"
  cmp -s "${TMP_DIR}/base-migration.sql" "${MIGRATION_DIR}/${migration_name}" \
    || fail "已执行迁移被修改：${migration_name}"
done <"${TMP_DIR}/base.txt"

for version in 52 53 54 55 56 57 58; do
  count="$(find "${MIGRATION_DIR}" -maxdepth 1 -type f -name "V${version}__*.sql" | wc -l | tr -d ' ')"
  [[ "${count}" == "1" ]] || fail "V${version} 必须且只能存在一份"
done

base_max="$(
  sed -nE 's/^V([0-9]+)__.*/\1/p' "${TMP_DIR}/base.txt" | sort -n | tail -1
)"
current_max="$(
  sed -nE 's/^V([0-9]+)__.*/\1/p' "${TMP_DIR}/current.txt" | sort -n | tail -1
)"
[[ "${base_max}" == "58" && "${current_max}" == "59" ]] \
  || fail "迁移序列异常：BASE-0=V${base_max}，当前=V${current_max}"

pass "固定 BASE-0 SHA 为 ${FIXED_BASE_REF}"
pass "V52-V58 均逐字节保持不变"
pass "相对 BASE-0 仅新增 ${EXPECTED_NEW_MIGRATION}"
pass "Flyway 版本唯一且当前最高为 V59"
