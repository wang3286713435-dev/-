#!/usr/bin/env bash
# Build and bind one exact MAIN-DIRECTORY V82 candidate JAR to its clean Git
# revision, backend source tree and append-only migration. This creates evidence
# only; it does not start a service, connect to a database or authorize release.
set -Eeuo pipefail
set +x
umask 077

MODE="${1:-}"
ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
BACKEND_DIR="${ROOT_DIR}/backend"
APP_JAR="${BACKEND_DIR}/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar"
MIGRATION="${BACKEND_DIR}/delivery-app/src/main/resources/db/migration/V82__legacy_directory_projection.sql"
MAVEN_WRAPPER="${BACKEND_DIR}/mvnw"
MAVEN_WRAPPER_PROPERTIES="${BACKEND_DIR}/.mvn/wrapper/maven-wrapper.properties"
GENERATOR_FILE="${ROOT_DIR}/scripts/dev/create-main-directory-v82-build-manifest.sh"
GENERATOR_CONTRACT_FILE="${BACKEND_DIR}/delivery-app/src/test/java/com/zhuoyu/delivery/app/MainDirectoryV82BuildManifestScriptContractTest.java"
OUTPUT="${MAIN_DIRECTORY_V82_BUILD_MANIFEST_OUTPUT:-}"
SAFE_BUILD_PATH="/usr/bin:/bin:/usr/sbin:/sbin:/usr/local/bin:/opt/homebrew/bin"
REQUIRED_JAVA_MAJOR="21"
REQUIRED_MAVEN_VERSION="3.9.9"
REQUIRED_MAVEN_DISTRIBUTION_SHA256="4ec3f26fb1a692473aea0235c300bd20f0f9fe741947c82c1234cefd76ac3a3c"
EPHEMERAL_BUILD_HOME=""

usage() {
  cat <<'USAGE'
Usage:
  scripts/dev/create-main-directory-v82-build-manifest.sh --self-test
  scripts/dev/create-main-directory-v82-build-manifest.sh --run

--run requires a clean Git worktree, executes the complete backend
`./mvnw clean package`, then atomically creates one private 0600
MAIN_DIRECTORY_V82_BUILD_V2 manifest. It never overwrites an existing output.
MAIN_DIRECTORY_V82_BUILD_MANIFEST_OUTPUT must explicitly name a new file in one
empty, current-user-owned 0700 (or stricter) directory outside this repository.
USAGE
}

die() {
  printf '[FAIL] %s\n' "$1" >&2
  exit 1
}

cleanup_build_home() {
  if [[ -n "${EPHEMERAL_BUILD_HOME}" \
    && "${EPHEMERAL_BUILD_HOME}" == /tmp/main-directory-v82-build.* \
    && -d "${EPHEMERAL_BUILD_HOME}" && ! -L "${EPHEMERAL_BUILD_HOME}" ]]; then
    chmod -R u+w -- "${EPHEMERAL_BUILD_HOME}" 2>/dev/null || true
    rm -rf -- "${EPHEMERAL_BUILD_HOME}"
  fi
  EPHEMERAL_BUILD_HOME=""
}

source_tree_sha256() {
  SOURCE_ROOT="${ROOT_DIR}" python3 -I - <<'PY'
import hashlib
import os
from pathlib import Path

root = Path(os.environ["SOURCE_ROOT"]).resolve()
backend = root / "backend"
paths = []
for path in backend.rglob("*"):
    if not path.is_file() or path.is_symlink():
        continue
    relative = path.relative_to(root)
    if "target" in relative.parts:
        continue
    if path.name == "pom.xml" or "src" in relative.parts:
        paths.append(path)
digest = hashlib.sha256()
for path in sorted(paths, key=lambda item: item.relative_to(root).as_posix()):
    relative = path.relative_to(root).as_posix().encode()
    file_hash = hashlib.sha256(path.read_bytes()).hexdigest().encode()
    digest.update(relative + b"\0" + file_hash + b"\0")
print(digest.hexdigest())
PY
}

file_sha256() {
  [[ "$1" == /* && -f "$1" && ! -L "$1" ]] || return 1
  shasum -a 256 "$1" | awk '{print $1}'
}

validate_output_destination() {
  local output="$1"
  OUTPUT_TO_VALIDATE="${output}" REPOSITORY_ROOT="${ROOT_DIR}" \
    python3 -I - <<'PY'
import os
import stat
from pathlib import Path

raw = os.environ["OUTPUT_TO_VALIDATE"]
if not raw or not os.path.isabs(raw):
    raise SystemExit("output must be explicit and absolute")
output = Path(raw)
if output.exists() or output.is_symlink():
    raise SystemExit("output must be new")
parent = output.parent
if not parent.is_dir() or parent.is_symlink():
    raise SystemExit("output parent must be a real directory")
resolved_parent = parent.resolve(strict=True)
repository = Path(os.environ["REPOSITORY_ROOT"]).resolve(strict=True)
try:
    resolved_parent.relative_to(repository)
except ValueError:
    pass
else:
    raise SystemExit("output parent must be outside the repository")
info = os.lstat(resolved_parent)
if not stat.S_ISDIR(info.st_mode) or info.st_uid != os.getuid():
    raise SystemExit("output parent must belong to the current user")
if stat.S_IMODE(info.st_mode) & 0o077:
    raise SystemExit("output parent must have no group/world permissions")
if any(resolved_parent.iterdir()):
    raise SystemExit("output parent must be empty")
if output.name in ("", ".", ".."):
    raise SystemExit("invalid output filename")
print(f"{info.st_dev}:{info.st_ino}:{info.st_uid}:{stat.S_IMODE(info.st_mode)}")
PY
}

write_manifest() {
  local output="$1" git_head="$2" source_sha="$3" jar_sha="$4"
  local migration_sha="$5" jar_migration_sha="$6" jar_path="$7"
  local tests="$8" passed="$9" failures="${10}" errors="${11}"
  local skipped="${12}" report_files="${13}" reports_sha="${14}"
  local gate_suites="${15}" java_realpath="${16}" java_sha="${17}"
  local java_version="${18}" mvnw_sha="${19}" wrapper_properties_sha="${20}"
  local maven_version="${21}" maven_java_version="${22}"
  local repository_policy="${23}" generator_sha="${24}"
  local generator_contract_sha="${25}" expected_parent_fingerprint="${26}"
  OUTPUT_TO_WRITE="${output}" GIT_HEAD_VALUE="${git_head}" \
  SOURCE_SHA_VALUE="${source_sha}" JAR_SHA_VALUE="${jar_sha}" \
  MIGRATION_SHA_VALUE="${migration_sha}" \
  JAR_MIGRATION_SHA_VALUE="${jar_migration_sha}" \
  JAR_PATH_VALUE="${jar_path}" \
  TESTS_VALUE="${tests}" PASSED_VALUE="${passed}" FAILURES_VALUE="${failures}" \
  ERRORS_VALUE="${errors}" SKIPPED_VALUE="${skipped}" \
  REPORT_FILES_VALUE="${report_files}" REPORTS_SHA_VALUE="${reports_sha}" \
  GATE_SUITES_VALUE="${gate_suites}" JAVA_REALPATH_VALUE="${java_realpath}" \
  JAVA_SHA_VALUE="${java_sha}" JAVA_VERSION_VALUE="${java_version}" \
  MVNW_SHA_VALUE="${mvnw_sha}" \
  WRAPPER_PROPERTIES_SHA_VALUE="${wrapper_properties_sha}" \
  MAVEN_VERSION_VALUE="${maven_version}" \
  MAVEN_JAVA_VERSION_VALUE="${maven_java_version}" \
  REPOSITORY_POLICY_VALUE="${repository_policy}" \
  GENERATOR_SHA_VALUE="${generator_sha}" \
  GENERATOR_CONTRACT_SHA_VALUE="${generator_contract_sha}" \
  EXPECTED_PARENT_FINGERPRINT_VALUE="${expected_parent_fingerprint}" \
  python3 -I - <<'PY'
import json
import os
import secrets
import stat
from pathlib import Path

output = Path(os.environ["OUTPUT_TO_WRITE"])
if not output.is_absolute() or output.name in ("", ".", ".."):
    raise SystemExit(1)
parent = output.parent
if not hasattr(os, "O_DIRECTORY") or not hasattr(os, "O_NOFOLLOW"):
    raise SystemExit(1)
required_names = (
    "com.zhuoyu.delivery.app.MainDirectoryV82BuildManifestScriptContractTest",
    "com.zhuoyu.delivery.app.MainDirectoryV82HttpScriptContractTest",
    "com.zhuoyu.delivery.app.MainDirectoryV82IsolatedScriptContractTest",
    "com.zhuoyu.delivery.app.MainDirectoryV82CandidateWorkerIsolationConfigurationTest",
    "com.zhuoyu.delivery.datasteward.CandidateDirectoryWorkerProfileTest",
    "com.zhuoyu.delivery.collaboration.messaging.MessageNotificationDeliveryWorkerProfileTest",
    "com.zhuoyu.delivery.visualization.orchestration.BlenderConversionWorkerProfileTest",
    "com.zhuoyu.delivery.datasteward.asset.application.AssetNasScanPatrolWorkerTest",
)
decoded_suites = {}
for encoded in os.environ["GATE_SUITES_VALUE"].split(","):
    parts = encoded.rsplit(":", 3)
    if len(parts) != 4:
        raise SystemExit(1)
    name, tests, passed, skipped = parts
    if name in decoded_suites:
        raise SystemExit(1)
    values = tuple(int(value) for value in (tests, passed, skipped))
    if values[0] <= 0 or values[1] <= 0 or values[2] < 0 \
            or values[1] + values[2] != values[0]:
        raise SystemExit(1)
    decoded_suites[name] = values
if set(decoded_suites) != set(required_names):
    raise SystemExit(1)
gate_suites = [
    {
        "name": name,
        "tests": decoded_suites[name][0],
        "passed": decoded_suites[name][1],
        "skipped": decoded_suites[name][2],
    }
    for name in required_names
]
payload = {
    "schemaVersion": "MAIN_DIRECTORY_V82_BUILD_V2",
    "gitHead": os.environ["GIT_HEAD_VALUE"],
    "sourceSha256": os.environ["SOURCE_SHA_VALUE"],
    "jarPath": os.environ["JAR_PATH_VALUE"],
    "jarSha256": os.environ["JAR_SHA_VALUE"],
    "migrationSha256": os.environ["MIGRATION_SHA_VALUE"],
    "jarMigrationSha256": os.environ["JAR_MIGRATION_SHA_VALUE"],
    "mavenResult": "PASS",
    "repositoryPolicy": os.environ["REPOSITORY_POLICY_VALUE"],
    "generatorSha256": os.environ["GENERATOR_SHA_VALUE"],
    "generatorContractSha256": os.environ["GENERATOR_CONTRACT_SHA_VALUE"],
    "toolchain": {
        "javaBinRealpath": os.environ["JAVA_REALPATH_VALUE"],
        "javaBinSha256": os.environ["JAVA_SHA_VALUE"],
        "javaVersion": os.environ["JAVA_VERSION_VALUE"],
        "mavenWrapperSha256": os.environ["MVNW_SHA_VALUE"],
        "mavenWrapperPropertiesSha256": os.environ["WRAPPER_PROPERTIES_SHA_VALUE"],
        "mavenVersion": os.environ["MAVEN_VERSION_VALUE"],
        "mavenJavaVersion": os.environ["MAVEN_JAVA_VERSION_VALUE"],
    },
    "testReportsSha256": os.environ["REPORTS_SHA_VALUE"],
    "requiredGateSuites": gate_suites,
    "testSummary": {
        "tests": int(os.environ["TESTS_VALUE"]),
        "passed": int(os.environ["PASSED_VALUE"]),
        "failures": int(os.environ["FAILURES_VALUE"]),
        "errors": int(os.environ["ERRORS_VALUE"]),
        "skipped": int(os.environ["SKIPPED_VALUE"]),
        "reportFiles": int(os.environ["REPORT_FILES_VALUE"]),
    },
}

parent_flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
parent_descriptor = os.open(parent, parent_flags)
frozen_parent = os.fstat(parent_descriptor)
expected_parent = tuple(
    int(value)
    for value in os.environ["EXPECTED_PARENT_FINGERPRINT_VALUE"].split(":")
)
if len(expected_parent) != 4 or expected_parent != (
    frozen_parent.st_dev,
    frozen_parent.st_ino,
    frozen_parent.st_uid,
    stat.S_IMODE(frozen_parent.st_mode),
):
    os.close(parent_descriptor)
    raise SystemExit(1)
descriptor = None
temp_info = None
published = False
target_name = output.name
temp_name = f".{target_name}.tmp.{os.getpid()}.{secrets.token_hex(12)}"

def verify_frozen_parent():
    current = os.fstat(parent_descriptor)
    if not stat.S_ISDIR(current.st_mode) or current.st_uid != os.getuid():
        raise SystemExit(1)
    if stat.S_IMODE(current.st_mode) & 0o077:
        raise SystemExit(1)
    frozen_identity = (frozen_parent.st_dev, frozen_parent.st_ino)
    if (current.st_dev, current.st_ino) != frozen_identity:
        raise SystemExit(1)
    path_info = os.stat(parent, follow_symlinks=False)
    if not stat.S_ISDIR(path_info.st_mode) \
            or (path_info.st_dev, path_info.st_ino) != frozen_identity:
        raise SystemExit(1)

try:
    verify_frozen_parent()
    try:
        os.stat(target_name, dir_fd=parent_descriptor, follow_symlinks=False)
    except FileNotFoundError:
        pass
    else:
        raise SystemExit(1)
    flags = os.O_RDWR | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW
    descriptor = os.open(
        temp_name,
        flags,
        0o600,
        dir_fd=parent_descriptor,
    )
    encoded = (
        json.dumps(payload, ensure_ascii=False, indent=2, sort_keys=True) + "\n"
    ).encode("utf-8")
    written = 0
    while written < len(encoded):
        written += os.write(descriptor, encoded[written:])
    os.fchmod(descriptor, 0o600)
    os.fsync(descriptor)
    temp_info = os.fstat(descriptor)
    if not stat.S_ISREG(temp_info.st_mode) or temp_info.st_uid != os.getuid() \
            or stat.S_IMODE(temp_info.st_mode) != 0o600:
        raise SystemExit(1)
    os.lseek(descriptor, 0, os.SEEK_SET)
    chunks = []
    while True:
        chunk = os.read(descriptor, 1024 * 1024)
        if not chunk:
            break
        chunks.append(chunk)
    verified_bytes = b"".join(chunks)
    if verified_bytes != encoded:
        raise SystemExit(1)
    decoded = json.loads(verified_bytes.decode("utf-8"))
    if decoded != payload:
        raise SystemExit(1)
    verify_frozen_parent()
    os.link(
        temp_name,
        target_name,
        src_dir_fd=parent_descriptor,
        dst_dir_fd=parent_descriptor,
        follow_symlinks=False,
    )
    published = True
    output_info = os.stat(
        target_name,
        dir_fd=parent_descriptor,
        follow_symlinks=False,
    )
    if not stat.S_ISREG(output_info.st_mode) \
            or output_info.st_uid != os.getuid() \
            or stat.S_IMODE(output_info.st_mode) != 0o600 \
            or (output_info.st_dev, output_info.st_ino) != \
            (temp_info.st_dev, temp_info.st_ino):
        raise SystemExit(1)
    verify_frozen_parent()
    os.fsync(parent_descriptor)
except BaseException:
    if published and temp_info is not None:
        try:
            output_info = os.stat(
                target_name,
                dir_fd=parent_descriptor,
                follow_symlinks=False,
            )
            if (output_info.st_dev, output_info.st_ino) == \
                    (temp_info.st_dev, temp_info.st_ino):
                os.unlink(target_name, dir_fd=parent_descriptor)
                os.fsync(parent_descriptor)
        except OSError:
            pass
    raise
finally:
    try:
        os.unlink(temp_name, dir_fd=parent_descriptor)
    except FileNotFoundError:
        pass
    finally:
        try:
            os.fsync(parent_descriptor)
        finally:
            if descriptor is not None:
                os.close(descriptor)
            os.close(parent_descriptor)
PY
}

test_report_summary() {
  local report_root="${1:-${BACKEND_DIR}}"
  [[ "${report_root}" == /* && -d "${report_root}" && ! -L "${report_root}" ]] \
    || return 1
  REPORT_ROOT="${report_root}" python3 -I - <<'PY'
import hashlib
import os
import stat
import xml.etree.ElementTree as ET
from pathlib import Path

root = Path(os.environ["REPORT_ROOT"]).resolve()
required_gate_suites = (
    "com.zhuoyu.delivery.app.MainDirectoryV82BuildManifestScriptContractTest",
    "com.zhuoyu.delivery.app.MainDirectoryV82HttpScriptContractTest",
    "com.zhuoyu.delivery.app.MainDirectoryV82IsolatedScriptContractTest",
    "com.zhuoyu.delivery.app.MainDirectoryV82CandidateWorkerIsolationConfigurationTest",
    "com.zhuoyu.delivery.datasteward.CandidateDirectoryWorkerProfileTest",
    "com.zhuoyu.delivery.collaboration.messaging.MessageNotificationDeliveryWorkerProfileTest",
    "com.zhuoyu.delivery.visualization.orchestration.BlenderConversionWorkerProfileTest",
    "com.zhuoyu.delivery.datasteward.asset.application.AssetNasScanPatrolWorkerTest",
)
reports = sorted({
    *root.glob("*/target/surefire-reports/TEST-*.xml"),
    *root.glob("*/target/failsafe-reports/TEST-*.xml"),
}, key=lambda path: path.relative_to(root).as_posix())
if not reports:
    raise SystemExit(1)
tests = failures = errors = skipped = 0
digest = hashlib.sha256()
suites = {}
for report in reports:
    relative = report.relative_to(root).as_posix()
    if not hasattr(os, "O_NOFOLLOW"):
        raise SystemExit(1)
    descriptor = os.open(report, os.O_RDONLY | os.O_NOFOLLOW)
    try:
        before = os.fstat(descriptor)
        if not stat.S_ISREG(before.st_mode) or before.st_uid != os.getuid():
            raise SystemExit(1)
        if stat.S_IMODE(before.st_mode) & 0o077:
            raise SystemExit(1)
        chunks = []
        while True:
            chunk = os.read(descriptor, 1024 * 1024)
            if not chunk:
                break
            chunks.append(chunk)
        after = os.fstat(descriptor)
        if (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns) != \
                (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns):
            raise SystemExit(1)
        content = b"".join(chunks)
        if len(content) != before.st_size:
            raise SystemExit(1)
    finally:
        os.close(descriptor)
    suite = ET.fromstring(content)
    suite_tests = int(suite.attrib.get("tests", "0"))
    suite_failures = int(suite.attrib.get("failures", "0"))
    suite_errors = int(suite.attrib.get("errors", "0"))
    suite_skipped = int(suite.attrib.get("skipped", "0"))
    tests += suite_tests
    failures += suite_failures
    errors += suite_errors
    skipped += suite_skipped
    name = suite.attrib.get("name", "")
    if name in required_gate_suites:
        if name in suites:
            raise SystemExit(1)
        suites[name] = (
            suite_tests, suite_failures, suite_errors, suite_skipped,
        )
    digest.update(relative.encode() + b"\0" + hashlib.sha256(content).digest() + b"\0")
passed = tests - failures - errors - skipped
if tests <= 0 or passed < 0 or failures != 0 or errors != 0:
    raise SystemExit(1)
gate_summary = []
for name in required_gate_suites:
    if name not in suites:
        raise SystemExit(1)
    gate_tests, gate_failures, gate_errors, gate_skipped = suites[name]
    if gate_tests <= 0 or gate_failures != 0 or gate_errors != 0:
        raise SystemExit(1)
    gate_passed = gate_tests - gate_failures - gate_errors - gate_skipped
    if gate_passed <= 0 or gate_skipped >= gate_tests:
        raise SystemExit(1)
    gate_summary.append(f"{name}:{gate_tests}:{gate_passed}:{gate_skipped}")
print("|".join(map(str, (
    tests, passed, failures, errors, skipped, len(reports), digest.hexdigest(),
    ",".join(gate_summary),
))))
PY
}

self_test() {
  local test_root output victim link race_output source_sha report_root summary
  local hash_a hash_b hash_c hash_d race_one race_two
  local gate_fixture public_parent report_directory report_path real_report
  local output_parent_fingerprint
  local replacement_parent replacement_output replacement_fingerprint
  source_sha="$(source_tree_sha256)" || die "self-test: source SHA failed"
  [[ "${source_sha}" =~ ^[0-9a-f]{64}$ ]] \
    || die "self-test: source SHA invalid"
  test_root="$(mktemp -d /tmp/main-directory-v82-build-manifest.XXXXXX)"
  chmod 700 "${test_root}"
  output="${test_root}/manifest.json"
  victim="${test_root}/victim"
  link="${test_root}/linked.json"
  hash_a="$(printf 'a%.0s' {1..40})"
  hash_b="$(printf 'b%.0s' {1..64})"
  hash_c="$(printf 'c%.0s' {1..64})"
  hash_d="$(printf 'd%.0s' {1..64})"
  gate_fixture="com.zhuoyu.delivery.app.MainDirectoryV82BuildManifestScriptContractTest:1:1:0,com.zhuoyu.delivery.app.MainDirectoryV82HttpScriptContractTest:1:1:0,com.zhuoyu.delivery.app.MainDirectoryV82IsolatedScriptContractTest:1:1:0,com.zhuoyu.delivery.app.MainDirectoryV82CandidateWorkerIsolationConfigurationTest:1:1:0,com.zhuoyu.delivery.datasteward.CandidateDirectoryWorkerProfileTest:1:1:0,com.zhuoyu.delivery.collaboration.messaging.MessageNotificationDeliveryWorkerProfileTest:1:1:0,com.zhuoyu.delivery.visualization.orchestration.BlenderConversionWorkerProfileTest:1:1:0,com.zhuoyu.delivery.datasteward.asset.application.AssetNasScanPatrolWorkerTest:1:1:0"
  output_parent_fingerprint="$(validate_output_destination "${output}")" \
    || die "self-test: valid private output destination was rejected"
  public_parent="${test_root}/public-parent"
  mkdir -m 755 -- "${public_parent}"
  if validate_output_destination "${public_parent}/manifest.json" >/dev/null 2>&1; then
    die "self-test: private output parent rejection failed"
  fi
  rmdir -- "${public_parent}"
  write_manifest "${output}" "${hash_a}" "${hash_b}" "${hash_c}" \
    "${hash_d}" "${hash_d}" "/private/candidate.jar" 12 10 0 0 2 3 \
    "${hash_d}" "${gate_fixture}" "/private/java" "${hash_b}" \
    'openjdk version "21.0.11" 2026-04-21 LTS' "${hash_c}" "${hash_d}" \
    "3.9.9" "21.0.11" "PRIVATE_EPHEMERAL" "${hash_b}" "${hash_c}" \
    "${output_parent_fingerprint}" \
    || die "self-test: valid manifest write failed"
  [[ "$(stat -f '%Lp' "${output}" 2>/dev/null || stat -c '%a' "${output}")" == "600" ]] \
    || die "self-test: manifest mode is not 0600"
  python3 -I - "${output}" <<'PY'
import json
import sys

payload = json.load(open(sys.argv[1], encoding="utf-8"))
if set(payload) != {
    "schemaVersion", "gitHead", "sourceSha256", "jarPath", "jarSha256",
    "migrationSha256", "jarMigrationSha256", "mavenResult",
    "repositoryPolicy", "generatorSha256", "generatorContractSha256",
    "toolchain", "testReportsSha256", "testSummary", "requiredGateSuites"
}:
    raise SystemExit(1)
if payload["schemaVersion"] != "MAIN_DIRECTORY_V82_BUILD_V2":
    raise SystemExit(1)
if payload["mavenResult"] != "PASS":
    raise SystemExit(1)
if payload["repositoryPolicy"] != "PRIVATE_EPHEMERAL":
    raise SystemExit(1)
if set(payload["toolchain"]) != {
    "javaBinRealpath", "javaBinSha256", "javaVersion",
    "mavenWrapperSha256", "mavenWrapperPropertiesSha256",
    "mavenVersion", "mavenJavaVersion"
}:
    raise SystemExit(1)
if payload["testSummary"] != {
    "tests": 12, "passed": 10, "failures": 0, "errors": 0,
    "skipped": 2, "reportFiles": 3
}:
    raise SystemExit(1)
if len(payload["requiredGateSuites"]) != 8 \
        or any(item["passed"] <= 0 for item in payload["requiredGateSuites"]):
    raise SystemExit(1)
PY
  replacement_parent="${test_root}/replacement-parent"
  replacement_output="${replacement_parent}/manifest.json"
  mkdir -m 700 -- "${replacement_parent}"
  replacement_fingerprint="$(validate_output_destination "${replacement_output}")" \
    || die "self-test: replacement fixture destination was rejected"
  mv -- "${replacement_parent}" "${replacement_parent}.original"
  mkdir -m 700 -- "${replacement_parent}"
  if write_manifest "${replacement_output}" "${hash_a}" "${hash_b}" "${hash_c}" \
    "${hash_d}" "${hash_d}" "/private/candidate.jar" 12 10 0 0 2 3 \
    "${hash_d}" "${gate_fixture}" "/private/java" "${hash_b}" \
    'openjdk version "21.0.11" 2026-04-21 LTS' "${hash_c}" "${hash_d}" \
    "3.9.9" "21.0.11" "PRIVATE_EPHEMERAL" "${hash_b}" "${hash_c}" \
    "${replacement_fingerprint}"; then
    die "self-test: replaced output parent was not rejected"
  fi
  [[ ! -e "${replacement_output}" && ! -L "${replacement_output}" ]] \
    || die "self-test: replaced output parent received a manifest"
  rmdir -- "${replacement_parent}" "${replacement_parent}.original"
  report_root="${test_root}/reports"
  REPORT_FIXTURE_ROOT="${report_root}" python3 -I - <<'PY'
import os
from pathlib import Path

root = Path(os.environ["REPORT_FIXTURE_ROOT"])
directory = root / "delivery-app" / "target" / "surefire-reports"
directory.mkdir(parents=True, mode=0o700)
names = (
    "MainDirectoryV82BuildManifestScriptContractTest",
    "MainDirectoryV82HttpScriptContractTest",
    "MainDirectoryV82IsolatedScriptContractTest",
    "MainDirectoryV82CandidateWorkerIsolationConfigurationTest",
)
qualified_names = (
    *(f"com.zhuoyu.delivery.app.{name}" for name in names),
    "com.zhuoyu.delivery.datasteward.CandidateDirectoryWorkerProfileTest",
    "com.zhuoyu.delivery.collaboration.messaging.MessageNotificationDeliveryWorkerProfileTest",
    "com.zhuoyu.delivery.visualization.orchestration.BlenderConversionWorkerProfileTest",
    "com.zhuoyu.delivery.datasteward.asset.application.AssetNasScanPatrolWorkerTest",
)
for qualified in qualified_names:
    report = directory / f"TEST-{qualified}.xml"
    report.write_text(
        f'<testsuite name="{qualified}" tests="1" failures="0" '
        'errors="0" skipped="0"><testcase name="passes" /></testsuite>\n',
        encoding="utf-8",
    )
PY
  summary="$(test_report_summary "${report_root}")" \
    || die "self-test: required gate suite reports were not accepted"
  [[ "${summary}" == *"MainDirectoryV82BuildManifestScriptContractTest:1:1:0"* \
    && "${summary}" == *"MainDirectoryV82HttpScriptContractTest:1:1:0"* \
    && "${summary}" == *"MainDirectoryV82IsolatedScriptContractTest:1:1:0"* \
    && "${summary}" == *"MainDirectoryV82CandidateWorkerIsolationConfigurationTest:1:1:0"* \
    && "${summary}" == *"CandidateDirectoryWorkerProfileTest:1:1:0"* \
    && "${summary}" == *"MessageNotificationDeliveryWorkerProfileTest:1:1:0"* \
    && "${summary}" == *"BlenderConversionWorkerProfileTest:1:1:0"* \
    && "${summary}" == *"AssetNasScanPatrolWorkerTest:1:1:0"* ]] \
    || die "self-test: required gate suite summary is incomplete"
  report_directory="${report_root}/delivery-app/target/surefire-reports"
  report_path="${report_directory}/TEST-com.zhuoyu.delivery.datasteward.asset.application.AssetNasScanPatrolWorkerTest.xml"
  real_report="${test_root}/real-surefire-report.xml"
  mv -- "${report_path}" "${real_report}"
  ln -s -- "${real_report}" "${report_path}"
  if test_report_summary "${report_root}" >/dev/null 2>&1; then
    die "self-test: symlink report was not rejected"
  fi
  rm -- "${report_path}"
  mv -- "${real_report}" "${report_path}"
  chmod 0644 "${report_path}"
  if test_report_summary "${report_root}" >/dev/null 2>&1; then
    die "self-test: insecure report mode was not rejected"
  fi
  chmod 0600 "${report_path}"
  rm -- "${report_root}/delivery-app/target/surefire-reports/"*HttpScriptContractTest.xml
  if test_report_summary "${report_root}" >/dev/null 2>&1; then
    die "self-test: required gate suite omission was not rejected"
  fi
  if write_manifest "${output}" "${hash_a}" "${hash_b}" "${hash_c}" \
    "${hash_d}" "${hash_d}" "/private/candidate.jar" 12 10 0 0 2 3 \
    "${hash_d}" "${gate_fixture}" "/private/java" "${hash_b}" \
    'openjdk version "21.0.11" 2026-04-21 LTS' "${hash_c}" "${hash_d}" \
    "3.9.9" "21.0.11" "PRIVATE_EPHEMERAL" "${hash_b}" "${hash_c}" \
    "${output_parent_fingerprint}"; then
    die "self-test: output overwrite was not rejected"
  fi
  printf 'do-not-overwrite\n' >"${victim}"
  ln -s "${victim}" "${link}"
  if write_manifest "${link}" "${hash_a}" "${hash_b}" "${hash_c}" \
    "${hash_d}" "${hash_d}" "/private/candidate.jar" 12 10 0 0 2 3 \
    "${hash_d}" "${gate_fixture}" "/private/java" "${hash_b}" \
    'openjdk version "21.0.11" 2026-04-21 LTS' "${hash_c}" "${hash_d}" \
    "3.9.9" "21.0.11" "PRIVATE_EPHEMERAL" "${hash_b}" "${hash_c}" \
    "${output_parent_fingerprint}"; then
    die "self-test: symlink output was not rejected"
  fi
  [[ "$(cat "${victim}")" == "do-not-overwrite" ]] \
    || die "self-test: symlink victim changed"
  race_output="${test_root}/race.json"
  (set +e; write_manifest "${race_output}" "${hash_a}" "${hash_b}" "${hash_c}" \
    "${hash_d}" "${hash_d}" "/private/candidate.jar" 12 10 0 0 2 3 \
    "${hash_d}" "${gate_fixture}" "/private/java" "${hash_b}" \
    'openjdk version "21.0.11" 2026-04-21 LTS' "${hash_c}" "${hash_d}" \
    "3.9.9" "21.0.11" "PRIVATE_EPHEMERAL" "${hash_b}" "${hash_c}" \
    "${output_parent_fingerprint}" \
    >/dev/null 2>&1; \
    printf '%s\n' "$?" >"${test_root}/race-one") &
  race_one=$!
  (set +e; write_manifest "${race_output}" "${hash_a}" "${hash_b}" "${hash_c}" \
    "${hash_d}" "${hash_d}" "/private/candidate.jar" 12 10 0 0 2 3 \
    "${hash_d}" "${gate_fixture}" "/private/java" "${hash_b}" \
    'openjdk version "21.0.11" 2026-04-21 LTS' "${hash_c}" "${hash_d}" \
    "3.9.9" "21.0.11" "PRIVATE_EPHEMERAL" "${hash_b}" "${hash_c}" \
    "${output_parent_fingerprint}" \
    >/dev/null 2>&1; \
    printf '%s\n' "$?" >"${test_root}/race-two") &
  race_two=$!
  wait "${race_one}" || true
  wait "${race_two}" || true
  [[ "$(sort "${test_root}/race-one" "${test_root}/race-two" | tr '\n' ':')" == "0:1:" ]] \
    || die "self-test: concurrent no-clobber publication did not select one winner"
  rm -rf -- "${test_root}"
  printf 'MAIN-DIRECTORY V82 build manifest self-test: PASS\n'
}

run_build() {
  local before_head after_head dirty source_sha jar_sha migration_sha
  local jar_migration_sha reports
  local tests passed failures errors skipped report_files reports_sha variable
  local gate_suites java_version maven_version maven_java_version maven_output
  local repository_policy java_candidate java_realpath java_sha
  local mvnw_sha wrapper_properties_sha generator_sha generator_contract_sha
  local build_home maven_user_home maven_repository
  local maven_settings maven_toolchains output_parent_fingerprint
  for command in git java mktemp python3 shasum; do
    command -v "${command}" >/dev/null 2>&1 \
      || die "missing dependency: ${command}"
  done
  output_parent_fingerprint="$(validate_output_destination "${OUTPUT}")" \
    || die "manifest output requires one explicit private, empty parent outside the repository"
  [[ -f "${MIGRATION}" && ! -L "${MIGRATION}" ]] \
    || die "V82 migration is missing or is a symlink"
  for build_input in "${MAVEN_WRAPPER}" "${MAVEN_WRAPPER_PROPERTIES}" \
    "${GENERATOR_FILE}" "${GENERATOR_CONTRACT_FILE}"; do
    [[ -f "${build_input}" && ! -L "${build_input}" ]] \
      || die "required build input is missing or is a symlink: ${build_input}"
  done
  grep -Fqx \
    "distributionSha256Sum=${REQUIRED_MAVEN_DISTRIBUTION_SHA256}" \
    "${MAVEN_WRAPPER_PROPERTIES}" \
    || die "Maven distribution checksum is not pinned to the reviewed SHA-256"
  dirty="$(git -C "${ROOT_DIR}" status --porcelain=v1 --untracked-files=all)"
  [[ -z "${dirty}" ]] || die "Git worktree must be clean before candidate build"
  before_head="$(git -C "${ROOT_DIR}" rev-parse HEAD)"
  [[ "${before_head}" =~ ^[0-9a-f]{40}$ ]] || die "invalid Git HEAD"

  for variable in MAVEN_OPTS MAVEN_ARGS MAVEN_CONFIG JAVA_TOOL_OPTIONS \
    JDK_JAVA_OPTIONS _JAVA_OPTIONS; do
    [[ -z "${!variable:-}" ]] \
      || die "unsafe inherited build environment: ${variable}"
  done

  build_home="$(mktemp -d /tmp/main-directory-v82-build.XXXXXX)" \
    || die "private build HOME creation failed"
  EPHEMERAL_BUILD_HOME="${build_home}"
  trap cleanup_build_home EXIT
  chmod 700 "${build_home}" || die "private build HOME permission failed"
  maven_user_home="${build_home}/.m2"
  maven_repository="${build_home}/repository"
  maven_settings="${build_home}/maven-settings.xml"
  maven_toolchains="${build_home}/maven-toolchains.xml"
  mkdir -m 700 -- "${maven_user_home}" "${maven_repository}" \
    || die "private Maven directories creation failed"
  printf '%s\n' '<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0" />' \
    >"${maven_settings}"
  printf '%s\n' '<toolchains xmlns="http://maven.apache.org/TOOLCHAINS/1.1.0" />' \
    >"${maven_toolchains}"
  chmod 400 "${maven_settings}" "${maven_toolchains}" \
    || die "private Maven configuration permission failed"
  repository_policy="PRIVATE_EPHEMERAL"

  java_candidate="$(env -i PATH="${SAFE_BUILD_PATH}" HOME="${build_home}" \
    /bin/sh -c 'command -v java')" || die "Java executable lookup failed"
  java_realpath="$(JAVA_CANDIDATE="${java_candidate}" python3 -I - <<'PY'
import os
path = os.path.realpath(os.environ["JAVA_CANDIDATE"])
if not os.path.isabs(path) or not os.path.isfile(path):
    raise SystemExit(1)
print(path)
PY
  )" || die "Java realpath inspection failed"
  java_sha="$(file_sha256 "${java_realpath}")" \
    || die "Java SHA-256 inspection failed"
  java_version="$(env -i PATH="${SAFE_BUILD_PATH}" HOME="${build_home}" \
    "${java_realpath}" -version 2>&1 | sed -n '1p')" \
    || die "Java version inspection failed"
  [[ "${java_version}" =~ ^(openjdk|java)[[:space:]]version[[:space:]]\"${REQUIRED_JAVA_MAJOR}\. ]] \
    || die "Java major must be ${REQUIRED_JAVA_MAJOR}"
  maven_output="$(cd "${BACKEND_DIR}" && env -i \
    PATH="${SAFE_BUILD_PATH}" HOME="${build_home}" \
    MAVEN_USER_HOME="${maven_user_home}" MAVEN_SKIP_RC=true \
    LANG=C.UTF-8 LC_ALL=C ./mvnw \
      --settings "${maven_settings}" \
      --toolchains "${maven_toolchains}" \
      -Dmaven.repo.local="${maven_repository}" \
      -Duser.home="${build_home}" --version)" \
    || die "Maven version inspection failed"
  maven_version="$(printf '%s\n' "${maven_output}" \
    | sed -n 's/^Apache Maven \([^[:space:]]*\).*$/\1/p' | head -n 1)"
  maven_java_version="$(printf '%s\n' "${maven_output}" \
    | sed -n 's/^Java version: \([^,]*\),.*$/\1/p' | head -n 1)"
  [[ "${maven_version}" == "${REQUIRED_MAVEN_VERSION}" \
    && "${maven_java_version}" =~ ^${REQUIRED_JAVA_MAJOR}(\.|$) ]] \
    || die "Maven ${REQUIRED_MAVEN_VERSION} on Java ${REQUIRED_JAVA_MAJOR} is required"
  mvnw_sha="$(file_sha256 "${MAVEN_WRAPPER}")" || die "mvnw SHA-256 failed"
  wrapper_properties_sha="$(file_sha256 "${MAVEN_WRAPPER_PROPERTIES}")" \
    || die "wrapper properties SHA-256 failed"
  generator_sha="$(file_sha256 "${GENERATOR_FILE}")" \
    || die "generator SHA-256 failed"
  generator_contract_sha="$(file_sha256 "${GENERATOR_CONTRACT_FILE}")" \
    || die "generator contract SHA-256 failed"
  printf '[INFO] build toolchain: Java %s; Apache Maven %s; repositoryPolicy=%s\n' \
    "${REQUIRED_JAVA_MAJOR}" "${maven_version}" "${repository_policy}"

  (cd "${BACKEND_DIR}" && env -i \
    PATH="${SAFE_BUILD_PATH}" HOME="${build_home}" \
    MAVEN_USER_HOME="${maven_user_home}" MAVEN_SKIP_RC=true \
    LANG=C.UTF-8 LC_ALL=C ./mvnw \
      --settings "${maven_settings}" \
      --toolchains "${maven_toolchains}" \
      -Dmaven.repo.local="${maven_repository}" \
      -Duser.home="${build_home}" \
      -DskipTests=false -Dmaven.test.skip=false -DskipITs=false clean package) \
    || die "full Maven clean package failed"

  after_head="$(git -C "${ROOT_DIR}" rev-parse HEAD)"
  dirty="$(git -C "${ROOT_DIR}" status --porcelain=v1 --untracked-files=all)"
  [[ "${after_head}" == "${before_head}" && -z "${dirty}" ]] \
    || die "Git HEAD or worktree changed during candidate build"
  [[ "$(file_sha256 "${java_realpath}")" == "${java_sha}" \
    && "$(file_sha256 "${MAVEN_WRAPPER}")" == "${mvnw_sha}" \
    && "$(file_sha256 "${MAVEN_WRAPPER_PROPERTIES}")" == "${wrapper_properties_sha}" \
    && "$(file_sha256 "${GENERATOR_FILE}")" == "${generator_sha}" \
    && "$(file_sha256 "${GENERATOR_CONTRACT_FILE}")" == "${generator_contract_sha}" ]] \
    || die "build toolchain or generator changed during candidate build"
  [[ -f "${APP_JAR}" && ! -L "${APP_JAR}" ]] \
    || die "exact candidate JAR is missing or is a symlink"
  jar_migration_sha="$(JAR_TO_VERIFY="${APP_JAR}" \
    MIGRATION_TO_VERIFY="${MIGRATION}" python3 -I - <<'PY'
import hashlib
import os
import zipfile

path = os.environ["JAR_TO_VERIFY"]
source_migration = open(os.environ["MIGRATION_TO_VERIFY"], "rb").read()
if not zipfile.is_zipfile(path):
    raise SystemExit(1)
with zipfile.ZipFile(path) as archive:
    names = set(archive.namelist())
    jar_migration = archive.read(
        "BOOT-INF/classes/db/migration/V82__legacy_directory_projection.sql"
    )
required = {
    "BOOT-INF/classes/com/zhuoyu/delivery/DeliveryApplication.class",
    "BOOT-INF/classes/db/migration/V82__legacy_directory_projection.sql",
}
if not required.issubset(names):
    raise SystemExit(1)
if not jar_migration == source_migration:
    raise SystemExit(1)
print(hashlib.sha256(jar_migration).hexdigest())
PY
  )" || die "JAR migration bytes differ from the reviewed V82 source"
  source_sha="$(source_tree_sha256)" || die "backend source SHA failed"
  jar_sha="$(shasum -a 256 "${APP_JAR}" | awk '{print $1}')"
  migration_sha="$(shasum -a 256 "${MIGRATION}" | awk '{print $1}')"
  reports="$(test_report_summary)" || die "test reports are missing or contain failures"
  IFS='|' read -r tests passed failures errors skipped report_files reports_sha \
    gate_suites \
    <<<"${reports}"
  [[ "${source_sha}" =~ ^[0-9a-f]{64}$
    && "${jar_sha}" =~ ^[0-9a-f]{64}$
    && "${migration_sha}" =~ ^[0-9a-f]{64}$
    && "${jar_migration_sha}" == "${migration_sha}"
    && "${tests}" =~ ^[1-9][0-9]*$
    && "${passed}" =~ ^[0-9]+$
    && "${failures}" == "0" && "${errors}" == "0"
    && "${skipped}" =~ ^[0-9]+$ && "${report_files}" =~ ^[1-9][0-9]*$
    && "${reports_sha}" =~ ^[0-9a-f]{64}$ \
    && -n "${gate_suites}" ]] \
    || die "candidate hashes are invalid"
  write_manifest "${OUTPUT}" "${before_head}" "${source_sha}" "${jar_sha}" \
    "${migration_sha}" "${jar_migration_sha}" "${APP_JAR}" "${tests}" \
    "${passed}" "${failures}" "${errors}" "${skipped}" "${report_files}" \
    "${reports_sha}" "${gate_suites}" "${java_realpath}" "${java_sha}" \
    "${java_version}" "${mvnw_sha}" "${wrapper_properties_sha}" \
    "${maven_version}" "${maven_java_version}" "${repository_policy}" \
    "${generator_sha}" "${generator_contract_sha}" \
    "${output_parent_fingerprint}" \
    || die "atomic build manifest write failed"
  printf 'MAIN-DIRECTORY V82 build manifest: %s\n' "${OUTPUT}"
}

case "${MODE}" in
  --self-test)
    [[ "$#" -eq 1 ]] || { usage >&2; exit 2; }
    self_test
    ;;
  --run)
    [[ "$#" -eq 1 ]] || { usage >&2; exit 2; }
    run_build
    ;;
  --help|-h)
    usage
    ;;
  *)
    usage >&2
    exit 2
    ;;
esac
