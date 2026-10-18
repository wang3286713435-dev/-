import argparse
import json
import os
from pathlib import Path
import sys
from typing import Sequence

from zhuoyu_ifc_worker.analysis import IfcValidationError
from zhuoyu_ifc_worker.evidence_pipeline import build_analysis_evidence_set
from zhuoyu_ifc_worker.runtime import (
    SandboxPolicyError,
    WorkerCredentialError,
    reject_storage_credentials,
    require_matching_worker_build_id,
)
from zhuoyu_ifc_worker.snapshot import SourceSnapshotError


def main(arguments: Sequence[str] | None = None) -> int:
    parser = _parser()
    try:
        options = parser.parse_args(arguments)
        reject_storage_credentials(os.environ)
        worker_build_id = require_matching_worker_build_id(
            options.worker_build_id,
            os.environ,
        )
        build_analysis_evidence_set(
            Path(options.attempt_root),
            source_relative_path=options.source,
            output_relative_directory=options.output,
            worker_build_id=worker_build_id,
        )
    except IfcValidationError as error:
        _emit_failure(error.code, "IFC 模型校验未通过")
        return 2
    except SourceSnapshotError as error:
        _emit_failure(error.code, "IFC 源文件快照校验未通过")
        return 2
    except FileExistsError:
        _emit_failure(
            "ARTIFACT_SET_EXISTS",
            "本次任务的分析证据已经存在",
        )
        return 2
    except WorkerCredentialError as error:
        _emit_failure(error.code, "Worker 运行环境包含禁止的存储凭据")
        return 2
    except SandboxPolicyError as error:
        _emit_failure(error.code, "Worker 镜像身份校验未通过")
        return 2
    except (argparse.ArgumentError, ValueError):
        _emit_failure(
            "WORKER_INPUT_REJECTED",
            "任务输入不符合 Worker 安全约束",
        )
        return 2
    except Exception:
        _emit_failure("WORKER_FAILED", "IFC 分析证据生成失败")
        return 1

    print(
        json.dumps(
            {
                "status": "SUCCEEDED",
                "profile": "IFC_OPEN_SHELL_ANALYSIS_V1",
                "manifest": (
                    Path(options.output) / "manifest.json"
                ).as_posix(),
            },
            ensure_ascii=False,
            sort_keys=True,
        )
    )
    return 0


def entrypoint() -> None:
    raise SystemExit(main())


def _parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="zhuoyu-ifc-evidence",
        exit_on_error=False,
    )
    parser.add_argument("--attempt-root", required=True)
    parser.add_argument("--source", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--worker-build-id", default=None)
    return parser


def _emit_failure(error_code: str, message: str) -> None:
    print(
        json.dumps(
            {
                "status": "FAILED",
                "errorCode": error_code,
                "message": message,
            },
            ensure_ascii=False,
            sort_keys=True,
        )
    )


if __name__ == "__main__":
    entrypoint()
