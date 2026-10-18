import argparse
import json
from pathlib import Path
import secrets
from typing import Sequence

from zhuoyu_ifc_worker.runtime import (
    ContainerAttemptSpec,
    SandboxLimits,
    SandboxPolicyError,
    run_container_attempt,
)


def main(arguments: Sequence[str] | None = None) -> int:
    parser = _parser()
    try:
        options = parser.parse_args(arguments)
        spec = ContainerAttemptSpec(
            attempt_root=Path(options.attempt_root),
            source_relative_path=options.source,
            output_relative_directory=options.output,
            worker_image=options.worker_image,
            worker_build_id=options.worker_build_id,
            preset=options.preset,
            threads=options.threads,
        )
        limits = SandboxLimits(
            cpu_cores=options.cpu_cores,
            memory_bytes=_mebibytes(options.memory_mib),
            pids=options.pids,
            wall_seconds=options.wall_seconds,
            temp_bytes=_mebibytes(options.temp_mib),
            max_input_bytes=_mebibytes(options.max_input_mib),
            max_output_bytes=_mebibytes(options.max_output_mib),
            max_log_bytes=_mebibytes(options.max_log_mib),
        )
        container_name = options.container_name or (
            f"bim-lw-ifc-{secrets.token_hex(12)}"
        )
        result = run_container_attempt(
            spec,
            limits,
            runtime=options.runtime,
            container_name=container_name,
        )
    except (argparse.ArgumentError, SandboxPolicyError, ValueError) as error:
        error_code = getattr(error, "code", "WORKER_INPUT_REJECTED")
        _emit_failure(error_code)
        return 2
    except Exception:
        _emit_failure("WORKER_SANDBOX_FAILED")
        return 1

    if result.status != "SUCCEEDED":
        _emit_failure(result.error_code or "WORKER_SANDBOX_FAILED")
        return 2
    print(
        json.dumps(
            {
                "status": "SUCCEEDED",
                "profile": "QUICK_3D",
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
        prog="zhuoyu-ifc-worker-sandbox",
        exit_on_error=False,
    )
    parser.add_argument("--attempt-root", required=True)
    parser.add_argument("--source", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--worker-image", required=True)
    parser.add_argument("--worker-build-id", required=True)
    parser.add_argument("--runtime", choices=("docker", "podman"), default="docker")
    parser.add_argument("--container-name")
    parser.add_argument(
        "--preset",
        choices=("fast", "balanced"),
        default="balanced",
    )
    parser.add_argument("--threads", type=int, default=1)
    parser.add_argument("--cpu-cores", type=float, default=2.0)
    parser.add_argument("--memory-mib", type=int, default=2048)
    parser.add_argument("--pids", type=int, default=128)
    parser.add_argument("--wall-seconds", type=float, default=1800)
    parser.add_argument("--temp-mib", type=int, default=2048)
    parser.add_argument("--max-input-mib", type=int, default=1024)
    parser.add_argument("--max-output-mib", type=int, default=4096)
    parser.add_argument("--max-log-mib", type=int, default=1)
    return parser


def _mebibytes(value: int) -> int:
    return value * 1024 * 1024


def _emit_failure(error_code: str) -> None:
    print(
        json.dumps(
            {
                "status": "FAILED",
                "errorCode": error_code,
                "message": "IFC Worker 隔离执行未通过",
            },
            ensure_ascii=False,
            sort_keys=True,
        )
    )


if __name__ == "__main__":
    entrypoint()
