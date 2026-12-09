"""Convert one staged IFC with the Mac preview packager and publish verified artifacts only."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile


PACKAGER = Path(__file__).resolve().parents[2] / "scripts/dev/mobile-ifc-preview/convert-mac-native-preview.py"


def convert_ifc(source: Path, output: Path) -> None:
    """Publish into a new or empty directory. The caller owns the source and final output."""
    if output.is_symlink() or output.exists() and (not output.is_dir() or any(output.iterdir())):
        raise FileExistsError("转换输出目录已有文件")
    if not source.is_file() or source.is_symlink():
        raise ValueError("待转换的 IFC 文件不存在或无效")
    output.parent.mkdir(parents=True, exist_ok=True)
    source_hash = hashlib.sha256()
    with source.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            source_hash.update(chunk)

    # The packager verifies all artifacts before the atomic rename. Keep its private
    # analysis, diagnostics and Docker mount points out of the COS publication tree.
    with tempfile.TemporaryDirectory(prefix=".mac-ifc-", dir=output.parent) as scratch:
        work = Path(scratch).resolve()
        try:
            process = subprocess.run([
                sys.executable, "-B", str(PACKAGER), "--source", str(source.resolve()),
                "--expected-sha256", source_hash.hexdigest(), "--output-root", str(work),
            ], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            attempts = list(work.glob("fresh-attempt-*"))
            if not attempts:
                raise RuntimeError("Mac 转换环境未就绪，请检查 Docker 和固定版本转换镜像")
            attempt, = attempts
            if process.returncode:
                for stage, label in (("SEMANTIC", "IFC 语义读取"), ("FRAGMENTS", "几何和属性转换")):
                    receipt = attempt / (stage + "-result.json")
                    if receipt.is_file():
                        status = json.loads(receipt.read_bytes())
                        if status["timedOut"]:
                            raise RuntimeError(label + "超时")
                        if status["oomKilled"]:
                            raise RuntimeError(label + "的内存不足")
                        if status["exitCode"] != 0:
                            raise RuntimeError(label + "失败")
                raise RuntimeError("Mac 转换或产物校验失败")
        finally:
            # Each receipt is written by the host CLI in this private attempt.
            # Delete only our two containers; other Mac conversions may be running.
            ids = [p.read_text().strip() for p in work.glob("fresh-attempt-*/*-container-id")]
            if ids:
                subprocess.run(["docker", "rm", "-f", *ids], check=True,
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        (attempt / "artifacts").rename(output)
