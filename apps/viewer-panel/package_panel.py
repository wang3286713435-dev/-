"""Build or verify the standalone Viewer panel distribution using an explicit source allowlist."""
import argparse
import hashlib
import os
from pathlib import Path
import stat
import tempfile
import zipfile

from build_viewer import ARCHIVE_SHA, BUILD

PANEL = Path(__file__).resolve().parent
ROOT = PANEL.parents[1]
APP_FILES = (
    '.gitignore', 'README.md', 'COS.md', 'DATAHUB.md', 'requirements.txt',
    'app.py', 'build_viewer.py', 'catalog.py', 'converter.py', 'cos_lifecycle.py',
    'datahub.py', 'public_share.py', 'storage.py', 'package_panel.py', 'start-panel.command',
    'web/index.html', 'web/brand.png', 'web/panel.css', 'web/panel.js',
    'viewer/index.html', 'viewer/panel-viewer.mjs', f'vendor/{BUILD}.zip',
    'tests/test_converter.py', 'tests/test_cos_lifecycle.py', 'tests/test_datahub.py',
    'tests/test_panel.py', 'tests/test_public_share.py', 'tests/test_storage.py',
    'tests/panel-ui.mjs', 'tests/viewer-preview.mjs',
)
CONVERTER_FILES = (
    'convert-mac-native-preview.py', 'convert-sample.py', 'mac-native-semantic-inventory.py',
    'mac-native-preview.mjs', 'mac-native-preview-core.mjs', 'mac-native-unit-probe.mjs',
    'fixtures/mac-native-preview-smoke.ifc',
)
FILES = tuple(sorted([f'apps/viewer-panel/{p}' for p in APP_FILES] +
                     [f'scripts/dev/mobile-ifc-preview/{p}' for p in CONVERTER_FILES]))


def source_bytes(name):
    path = ROOT / name
    if not path.is_file() or path.resolve() != path:
        raise ValueError(f'打包文件缺失或经过符号链接：{name}')
    data = path.read_bytes()
    if name.endswith('/' + BUILD + '.zip') and hashlib.sha256(data).hexdigest() != ARCHIVE_SHA:
        raise ValueError('Viewer 固定版本归档校验失败')
    return data


def archive_mode(name):
    executable = (ROOT / name).stat().st_mode & stat.S_IXUSR
    if name.endswith('/start-panel.command') and not executable:
        raise ValueError('双击启动脚本缺少执行权限')
    return stat.S_IFREG | (0o755 if executable else 0o644)


def verify_panel(path):
    with zipfile.ZipFile(path) as bundle:
        if sorted(bundle.namelist()) != list(FILES):
            raise ValueError('交付包内容与面板文件白名单不一致')
        for name in FILES:
            if bundle.read(name) != source_bytes(name) or bundle.getinfo(name).external_attr >> 16 != archive_mode(name):
                raise ValueError(f'交付包文件校验失败：{name}')


def package_panel(output):
    output = Path(output).expanduser().absolute()
    if output.exists() or output.is_symlink():
        raise FileExistsError(f'目标文件已存在：{output}')
    with tempfile.NamedTemporaryFile(prefix='.viewer-panel-', dir=output.parent) as temporary:
        with zipfile.ZipFile(temporary, 'w') as bundle:
            for name in FILES:
                data = source_bytes(name)
                entry = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
                entry.create_system = 3
                entry.external_attr = archive_mode(name) << 16
                bundle.writestr(entry, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=6)
        temporary.flush()
        verify_panel(temporary.name)
        # Publish a complete ZIP atomically without replacing any earlier delivery.
        os.link(temporary.name, output)
    return output


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path, help='ZIP 路径（新建时须尚未存在）')
    parser.add_argument('--verify', action='store_true', help='只读检查 ZIP 与当前源码和白名单')
    args = parser.parse_args()
    output = args.output.expanduser()
    if args.verify:
        verify_panel(output)
    else:
        package_panel(output)
    print(f'{len(FILES)} files  sha256={hashlib.sha256(output.read_bytes()).hexdigest()}  {output}')
