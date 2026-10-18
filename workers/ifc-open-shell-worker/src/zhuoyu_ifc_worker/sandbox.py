from pathlib import Path
import stat


def resolve_attempt_root(attempt_root: Path) -> Path:
    try:
        root_lstat = attempt_root.lstat()
    except OSError as error:
        raise ValueError("sandbox root does not exist") from error
    if attempt_root.is_symlink() or not stat.S_ISDIR(root_lstat.st_mode):
        raise ValueError("sandbox root must be a real directory")
    return attempt_root.resolve(strict=True)


def resolve_input_file(attempt_root: Path, relative_path: str | Path) -> Path:
    root = resolve_attempt_root(attempt_root)
    relative = _validate_relative_path(relative_path)
    current = root
    for index, part in enumerate(relative.parts):
        current = current / part
        try:
            current_lstat = current.lstat()
        except OSError as error:
            raise ValueError("sandbox input does not exist") from error
        if current.is_symlink():
            raise ValueError("sandbox input path must not contain symlinks")
        is_last = index == len(relative.parts) - 1
        expected_type = stat.S_ISREG if is_last else stat.S_ISDIR
        if not expected_type(current_lstat.st_mode):
            raise ValueError("sandbox input path has an invalid type")
    resolved = current.resolve(strict=True)
    _require_within(root, resolved)
    return resolved


def resolve_output_path(
    attempt_root: Path,
    relative_path: str | Path,
) -> Path:
    root = resolve_attempt_root(attempt_root)
    relative = _validate_relative_path(relative_path)
    current = root
    for part in relative.parts[:-1]:
        current = current / part
        try:
            current_lstat = current.lstat()
        except OSError as error:
            raise ValueError(
                "sandbox output parent must already exist"
            ) from error
        if current.is_symlink() or not stat.S_ISDIR(current_lstat.st_mode):
            raise ValueError(
                "sandbox output path must not contain symlinks"
            )
    output = current / relative.name
    if output.is_symlink():
        raise ValueError("sandbox output must not be a symlink")
    _require_within(root, output.parent.resolve(strict=True))
    return output


def _validate_relative_path(value: str | Path) -> Path:
    relative = Path(value)
    if relative.is_absolute():
        raise ValueError("job paths must be relative to the sandbox")
    if not relative.parts or relative == Path("."):
        raise ValueError("job paths must be non-empty relative paths")
    if any(part in {"", ".", ".."} for part in relative.parts):
        raise ValueError("job paths must stay within the sandbox")
    return relative


def _require_within(root: Path, candidate: Path) -> None:
    try:
        candidate.relative_to(root)
    except ValueError as error:
        raise ValueError("job path escapes the sandbox") from error
