#!/usr/bin/env bash
set -euo pipefail
umask 077

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$(mktemp -d "${TMPDIR:-/tmp}/zhuoyu-nas-p1.XXXXXX")"
RUN_ID="$(basename "${OUT}" | tr '[:upper:]' '[:lower:]')"
CONTAINERS=()
SNAPSHOT=''
SNAPSHOT_SHA=''

cleanup() {
  local container
  for container in ${CONTAINERS[@]+"${CONTAINERS[@]}"}; do
    docker rm --force --volumes "${container}" >/dev/null 2>&1 || true
  done
}
trap cleanup EXIT

for dependency in docker java awk grep tr mktemp cp mkdir shasum; do
  command -v "${dependency}" >/dev/null 2>&1 || {
    printf 'Missing dependency: %s\n' "${dependency}" >&2
    exit 1
  }
done
if [[ $# -ne 0 ]]; then
  [[ $# == 4 && "$1" == --candidate-snapshot && "$3" == --snapshot-sha256 ]] || {
    printf 'Usage: %s [--candidate-snapshot ABSOLUTE_PATH --snapshot-sha256 SHA256]\n' "$0" >&2
    exit 2
  }
  SNAPSHOT="$2"
  SNAPSHOT_SHA="$4"
  [[ "${SNAPSHOT}" == /* && -r "${SNAPSHOT}" && "${SNAPSHOT_SHA}" =~ ^[a-f0-9]{64}$ ]] || exit 2
  [[ "$(shasum -a 256 "${SNAPSHOT}" | awk '{print $1}')" == "${SNAPSHOT_SHA}" ]] || {
    printf 'Candidate snapshot SHA mismatch\n' >&2
    exit 2
  }
fi
[[ -z "${DOCKER_HOST:-}" ]] || { printf 'DOCKER_HOST override is forbidden\n' >&2; exit 1; }
ENDPOINT="$(docker context inspect --format '{{.Endpoints.docker.Host}}')"
[[ "${ENDPOINT}" == unix://* ]] || { printf 'A local Unix Docker socket is required\n' >&2; exit 1; }

for version in 8.0.39 8.4; do
  case "${version}" in
    8.0.39) image='sha256:ccb8f749bb5e59f9f8f03bf7282c7ef27a93a1814a24f0a8a926fb4e19b7fb97' ;;
    8.4) image='sha256:8dbcf531a03aade657e181b9cf2f1d1803ce621a1d55610cb44cb531ab7d7db6' ;;
    *) exit 1 ;;
  esac
  docker image inspect "${image}" >/dev/null
  container="${RUN_ID}-mysql-${version//./-}"
  docker run --detach --pull=never --name "${container}" \
    --label "com.zhuoyu.isolated-run=${RUN_ID}" \
    --publish 127.0.0.1::3306 --env MYSQL_ALLOW_EMPTY_PASSWORD=yes \
    "${image}" --performance-schema=OFF --skip-log-bin >"${OUT}/${version}-container.txt"
  CONTAINERS+=("${container}")
  ready=false
  for attempt in {1..90}; do
    if docker exec "${container}" mysqladmin --host=127.0.0.1 ping -uroot >/dev/null 2>&1; then
      ready=true
      break
    fi
    sleep 1
  done
  [[ "${ready}" == true ]] || { printf 'MySQL %s startup timed out\n' "${version}" >&2; exit 1; }
  port="$(docker port "${container}" 3306/tcp | awk -F: 'NR==1 {print $NF}')"
  [[ "${port}" =~ ^[0-9]+$ && "${port}" != 3306 ]] || exit 1
  url="jdbc:mysql://127.0.0.1:${port}/mysql?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&socketTimeout=90000"
  tests='NasSourceBindingLocatorMysqlIntegrationTest'
  candidate_url=''
  if [[ -n "${SNAPSHOT}" ]]; then
    tests="${tests},NasLocatorScaleMysqlIntegrationTest"
    candidate_url="${url}"
    mkdir -m 700 "${OUT}/${version}-scale"
  fi
  (
    cd "${ROOT}/backend"
    NAS_P1_MYSQL_URL="${url}" \
      NAS_P1_MYSQL_USER=root NAS_P1_MYSQL_PASSWORD='' \
      NAS_CANDIDATE_MYSQL_URL="${candidate_url}" NAS_CANDIDATE_MYSQL_USER=root NAS_CANDIDATE_MYSQL_PASSWORD='' \
      NAS_CANDIDATE_SNAPSHOT="${SNAPSHOT}" NAS_CANDIDATE_SNAPSHOT_SHA256="${SNAPSHOT_SHA}" \
      NAS_CANDIDATE_EVIDENCE_DIR="${OUT}/${version}-scale" \
      ./mvnw -o -pl delivery-app -am \
      -Dtest="${tests}" \
      -Dsurefire.failIfNoSpecifiedTests=false test
  ) >"${OUT}/${version}-tests.log" 2>&1
  report="${ROOT}/backend/delivery-app/target/surefire-reports/com.zhuoyu.delivery.app.NasSourceBindingLocatorMysqlIntegrationTest.txt"
  grep -Eq 'Tests run: [1-9][0-9]*, Failures: 0, Errors: 0, Skipped: 0' "${report}"
  cp "${report}" "${OUT}/${version}-tests.txt"
  cp "${ROOT}/backend/delivery-app/target/surefire-reports/TEST-com.zhuoyu.delivery.app.NasSourceBindingLocatorMysqlIntegrationTest.xml" "${OUT}/${version}-tests.xml"
  if [[ -n "${SNAPSHOT}" ]]; then
    scale_report="${ROOT}/backend/delivery-app/target/surefire-reports/com.zhuoyu.delivery.app.NasLocatorScaleMysqlIntegrationTest.txt"
    grep -Eq 'Tests run: 1, Failures: 0, Errors: 0, Skipped: 0' "${scale_report}"
    cp "${scale_report}" "${OUT}/${version}-scale-tests.txt"
    cp "${ROOT}/backend/delivery-app/target/surefire-reports/TEST-com.zhuoyu.delivery.app.NasLocatorScaleMysqlIntegrationTest.xml" "${OUT}/${version}-scale-tests.xml"
  fi
  remaining="$(docker exec "${container}" mysql -uroot -N -e \
    "SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME LIKE 'nas_p1_%' OR SCHEMA_NAME LIKE 'nas_candidate_%'")"
  [[ "${remaining}" == 0 ]] || { printf 'Isolated schema cleanup failed\n' >&2; exit 1; }
  printf 'PASS MySQL %s; schemas cleaned\n' "${version}"
done
printf 'NOT_RELEASED; evidence: %s\n' "${OUT}"
