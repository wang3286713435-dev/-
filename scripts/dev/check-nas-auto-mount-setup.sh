#!/usr/bin/env bash
# Contract check for the interactive macOS NAS setup script. Uses no real Keychain or NAS.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SETUP_SCRIPT="${ROOT_DIR}/scripts/deploy/configure-nas-auto-mount.sh"
TMP_DIR="$(mktemp -d /tmp/zhuoyu-nas-setup.XXXXXX)"
INSTALL_ROOT="${TMP_DIR}/private"
OUTPUT_FILE="${TMP_DIR}/setup.out"
APPLESCRIPT_FILE="${TMP_DIR}/mount.applescript"
COMPILED_APPLESCRIPT="${TMP_DIR}/mount.scpt"
PASS=0
FAIL=0

cleanup() {
  rm -rf "${TMP_DIR}"
}
trap cleanup EXIT

pass() {
  PASS=$((PASS + 1))
  printf '  [PASS] %s\n' "$1"
}

fail() {
  FAIL=$((FAIL + 1))
  printf '  [FAIL] %s\n' "$1" >&2
}

bash -n "${SETUP_SCRIPT}" && pass "配置脚本 Bash 语法有效" || fail "配置脚本 Bash 语法失败"

printf '\nTeam Files\nDOMAIN\\employee\n\n' \
  | ZHUOYU_NAS_SETUP_TEST_MODE=1 \
      ZHUOYU_NAS_SETUP_ROOT="${INSTALL_ROOT}" \
      bash "${SETUP_SCRIPT}" >"${OUTPUT_FILE}"

CONFIG_FILE="${INSTALL_ROOT}/nas-mount.conf"
HELPER_FILE="${INSTALL_ROOT}/mount-nas.sh"
PROPERTIES_FILE="${INSTALL_ROOT}/application-nas-auto-mount.properties"

[[ -f "${CONFIG_FILE}" && -f "${HELPER_FILE}" && -f "${PROPERTIES_FILE}" ]] \
  && pass "生成私有配置、挂载助手和 Spring 配置" \
  || fail "生成文件不完整"

[[ "$(stat -f '%Lp' "${CONFIG_FILE}")" == "600" \
  && "$(stat -f '%Lp' "${PROPERTIES_FILE}")" == "600" \
  && "$(stat -f '%Lp' "${HELPER_FILE}")" == "700" ]] \
  && pass "生成文件权限为 0600/0700" \
  || fail "生成文件权限不符合要求"

grep -q "NAS_SERVER='192.168.1.181'" "${CONFIG_FILE}" \
  && grep -q "NAS_SHARE='Team Files'" "${CONFIG_FILE}" \
  && grep -q "NAS_ACCOUNT='DOMAIN\\\\employee'" "${CONFIG_FILE}" \
  && pass "交互输入被准确保存为非敏感配置" \
  || fail "交互输入保存不准确"

QUOTE_ROOT="${TMP_DIR}/quoted"
printf '\nTeam'"'"'s Files\nDOMAIN\\O'"'"'Neil\n/Volumes/Team'"'"'s Files\n' \
  | ZHUOYU_NAS_SETUP_TEST_MODE=1 \
      ZHUOYU_NAS_SETUP_ROOT="${QUOTE_ROOT}" \
      bash "${SETUP_SCRIPT}" >/dev/null
if bash -c '
  set -u
  source "$1/nas-mount.conf"
  [[ "$NAS_SHARE" == "Team'"'"'s Files" && "$NAS_ACCOUNT" == "DOMAIN\\O'"'"'Neil" ]]
' _ "${QUOTE_ROOT}"; then
  pass "空格、反斜杠和单引号输入保持安全可读"
else
  fail "特殊字符输入未被安全保存"
fi

grep -q '^delivery.asset.nas-auto-mount.enabled=true$' "${PROPERTIES_FILE}" \
  && grep -q '^delivery.asset.nas-auto-mount.helper-path=' "${PROPERTIES_FILE}" \
  && pass "Spring 自动挂载配置完整" \
  || fail "Spring 自动挂载配置缺失"

if rg -n -i 'password=|secret=|passwd=' "${CONFIG_FILE}" "${HELPER_FILE}" "${PROPERTIES_FILE}" >/dev/null; then
  fail "生成文件疑似包含磁盘密码字段"
else
  pass "生成文件不含密码字段"
fi

awk '
  /^\/usr\/bin\/osascript .*<<'"'"'APPLESCRIPT'"'"'$/ {capture=1; next}
  capture && /^APPLESCRIPT$/ {exit}
  capture {print}
' "${HELPER_FILE}" >"${APPLESCRIPT_FILE}"

if [[ -s "${APPLESCRIPT_FILE}" ]] \
  && /usr/bin/osacompile -o "${COMPILED_APPLESCRIPT}" "${APPLESCRIPT_FILE}" >/dev/null 2>&1; then
  pass "钥匙串读取与 SMB 挂载 AppleScript 可编译"
else
  fail "钥匙串读取与 SMB 挂载 AppleScript 无法编译"
fi

grep -q '/usr/bin/security add-internet-password' "${SETUP_SCRIPT}" \
  && grep -q 'find-internet-password' "${HELPER_FILE}" \
  && pass "配置阶段写钥匙串、运行阶段只读钥匙串" \
  || fail "钥匙串契约不完整"

if grep -q '/sbin/mount.*awk' "${HELPER_FILE}" \
  && grep -q 'index(\$0, "(smbfs,")' "${HELPER_FILE}" \
  && ! grep -q "stat -f '%T'.*smbfs" "${HELPER_FILE}"; then
  pass "挂载状态使用 mount 表精确识别 smbfs"
else
  fail "挂载状态检测可能误判已挂载卷"
fi

printf '\nNAS setup contract result: PASS=%s FAIL=%s\n' "${PASS}" "${FAIL}"
[[ "${FAIL}" -eq 0 ]]
