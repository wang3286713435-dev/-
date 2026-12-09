#!/bin/zsh
# macOS Finder entry point. The extracted directory may contain spaces.
set -eu
umask 077
cd -- "${0:A:h}"
export PATH="$HOME/.local/bin:/opt/homebrew/bin:/usr/local/bin:$PATH"

die() { print -u2 -r -- "$1"; exit 1; }
config="${VIEWER_PANEL_CONFIG:-$HOME/Library/Application Support/Zhuoyu/viewer-panel/panel.env}"
if [[ -e "$config" || -n "${VIEWER_PANEL_CONFIG:-}" ]]; then
  [[ -f "$config" && ! -L "$config" && "$(stat -f '%u:%OLp' "$config")" == "$(id -u):600" ]] ||
    die '面板配置应为当前员工拥有的 0600 普通文件。可用 chmod 600 设置权限。'
  # Parse literal KEY=value entries, including spaces inside paths. Never execute config as shell code.
  while IFS= read -r line || [[ -n "$line" ]]; do
    line="${line%$'\r'}"
    [[ -z "$line" || "$line" == \#* ]] && continue
    [[ "$line" == *=* ]] || die '面板配置应每行填写一个 KEY=value。'
    key="${line%%=*}"
    case "$key" in
      VIEWER_PANEL_ORIGIN|VIEWER_PANEL_PREFIX|VIEWER_PANEL_PORT|VIEWER_PANEL_STATE|VIEWER_DATAHUB_URL|VIEWER_DATAHUB_PROJECT_ID|VIEWER_MAX_IFC_BYTES|VIEWER_SHARE_ORIGIN|VIEWER_SHARE_KEY_FILE|VIEWER_COS_CREDENTIALS_FILE|VIEWER_COS_BUCKET|VIEWER_COS_REGION|TENCENTCLOUD_SECRET_ID|TENCENTCLOUD_SECRET_KEY|TENCENTCLOUD_SESSION_TOKEN)
        export "$key=${line#*=}" ;;
      *) die '面板配置包含未识别的配置项，请核对变量名称。' ;;
    esac
  done < "$config"
fi

port="${VIEWER_PANEL_PORT:-18783}"
[[ "$port" == <1-65535> ]] || die 'VIEWER_PANEL_PORT 应为 1 到 65535。'
url="http://127.0.0.1:$port${VIEWER_PANEL_PREFIX:-}/"
if lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; then
  die "端口 $port 正在使用。如已运行面板，可直接打开 $url"
fi
command -v docker >/dev/null && docker info --format '{{.ServerVersion}}' >/dev/null 2>&1 ||
  die '请先打开 Docker Desktop 或本机转换使用的 Docker 引擎，等待其就绪后再双击。'

python="$PWD/.venv/bin/python"
if [[ ! -x "$python" ]]; then
  [[ ! -e .venv ]] || die '.venv 已存在且不完整，请重新解压到新目录后启动。'
  if command -v uv >/dev/null; then
    uv venv --python 3.12 .venv
  elif command -v python3.12 >/dev/null; then
    python3.12 -m venv .venv
  else
    die '请安装 Python 3.12 或 uv 后重新双击。'
  fi
fi
"$python" -c 'import sys; sys.exit(sys.version_info[:2] != (3,12))' ||
  die '此目录已有的 Python 虚拟环境不是 3.12，请重新解压到新目录后启动。'
if ! "$python" - <<'PY'
from importlib.metadata import PackageNotFoundError, version
from pathlib import Path
import sys
try:
    for spec in Path('requirements.txt').read_text().splitlines():
        name, pinned = spec.split('==')
        if version(name) != pinned:
            sys.exit(1)
except PackageNotFoundError:
    sys.exit(1)
PY
then
  print '正在安装面板固定版本的 Python 依赖……'
  if command -v uv >/dev/null; then
    uv pip install --python "$python" -r requirements.txt
  else
    "$python" -m ensurepip --upgrade
    "$python" -m pip install -r requirements.txt
  fi
fi

"$python" -B - <<'PY'
from pathlib import Path
import runpy, subprocess
packager = Path('../../scripts/dev/mobile-ifc-preview/convert-mac-native-preview.py')
if not packager.is_file():
    raise SystemExit('缺少 Mac 转换脚本。请保留压缩包中的 apps 和 scripts 目录结构。')
constants = runpy.run_path(str(packager))
for stage, name in [('语义', 'IFC_IMAGE'), ('几何', 'FRAGMENTS_IMAGE')]:
    digest = constants[name]
    result = subprocess.run(['docker','image','inspect','--format','{{.Id}} {{.Architecture}}',digest],
                            capture_output=True, text=True)
    if result.returncode or result.stdout.strip() != digest + ' arm64':
        raise SystemExit(f'本机缺少固定的 {stage} 转换镜像 {digest} (arm64)。请先载入已有 Mac 转换镜像。')
PY
"$python" -B build_viewer.py
if [[ -z "${VIEWER_COS_CREDENTIALS_FILE:-}" && ( -z "${VIEWER_COS_BUCKET:-}" || -z "${VIEWER_COS_REGION:-}" || -z "${TENCENTCLOUD_SECRET_ID:-}" || -z "${TENCENTCLOUD_SECRET_KEY:-}" ) ]]; then
  print -u2 '当前未配置 COS。面板可以打开，上传模型需要填好 COS.md 中的存储配置后重启。'
fi
print -r -- "面板本机入口 $url"
print '请保持此终端打开。按 Control-C 可停止。'
export VIEWER_PANEL_BIND=127.0.0.1
exec "$python" -B app.py
