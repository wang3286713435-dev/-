#!/usr/bin/env bash
# Fail closed unless the final integration tree proves a safe V101/V102 order.
set -euo pipefail

MIGRATION_DIR="${1:-}"

die() {
  printf 'V102 migration release-order gate: FAIL - %s\n' "$1" >&2
  exit 1
}

[[ -n "${MIGRATION_DIR}" && -d "${MIGRATION_DIR}" ]] \
  || die 'a migration directory is required'

shopt -s nullglob
migrations=("${MIGRATION_DIR}"/V*__*.sql)
[[ "${#migrations[@]}" -gt 0 ]] || die 'no Flyway migrations found'

duplicate_versions="$({
  for migration in "${migrations[@]}"; do
    basename "${migration}" | sed -E 's/^V([0-9]+)__.*/\1/'
  done
} | sort | uniq -d)"
[[ -z "${duplicate_versions}" ]] \
  || die "duplicate Flyway versions found: ${duplicate_versions}"

v102=("${MIGRATION_DIR}"/V102__datahub_file_platform_asset_codes.sql)
[[ "${#v102[@]}" -eq 1 && -f "${v102[0]}" ]] \
  || die 'the exact V102 platform-code migration is missing'

v101=("${MIGRATION_DIR}"/V101__*.sql)
if [[ "${#v101[@]}" -gt 0 ]]; then
  [[ "${#v101[@]}" -eq 1 ]] || die 'V101 is ambiguous'
  [[ "$(basename "${v101[0]}")" == 'V101__file_share_async_preparation_lifecycle.sql' ]] \
    || die 'V101 is not the approved async-share migration'
  printf 'V102 migration release-order gate: PASS - V100 -> V101 -> V102\n'
  exit 0
fi

renumbered_share=''
for migration in "${MIGRATION_DIR}"/V*__file_share_async_preparation_lifecycle.sql; do
  name="$(basename "${migration}")"
  if [[ "${name}" =~ ^V([0-9]+)__file_share_async_preparation_lifecycle\.sql$ ]] \
    && [[ "${BASH_REMATCH[1]}" -ge 103 ]]; then
    [[ -z "${renumbered_share}" ]] || die 'renumbered async-share migration is ambiguous'
    renumbered_share="${name}"
  fi
done
[[ -n "${renumbered_share}" ]] \
  || die 'V101 is absent and async-share has not been renumbered to V103 or later'

printf 'V102 migration release-order gate: PASS - V102 with %s\n' "${renumbered_share}"
