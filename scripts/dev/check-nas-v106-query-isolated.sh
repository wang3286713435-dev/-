#!/usr/bin/env bash
set -euo pipefail
umask 077

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$(mktemp -d "${TMPDIR:-/tmp}/zhuoyu-nas-v106-query.XXXXXX")"
RUN_ID="$(basename "${OUT}" | tr '[:upper:]' '[:lower:]')"
CONTAINERS=()

remove_owned() {
  local container="$1"
  if docker inspect "${container}" >/dev/null 2>&1; then
    [[ "$(docker inspect --format '{{index .Config.Labels "com.zhuoyu.isolated-run"}}' "${container}")" == "${RUN_ID}" ]] || return 1
    docker rm --force --volumes "${container}" >/dev/null 2>&1 || return 1
    ! docker inspect "${container}" >/dev/null 2>&1
  fi
}

cleanup() {
  local status=$?
  local removed=true
  local container
  for container in ${CONTAINERS[@]+"${CONTAINERS[@]}"}; do
    if ! remove_owned "${container}"; then removed=false; status=1; fi
  done
  if command -v node >/dev/null 2>&1; then
    node -e 'const fs=require("node:fs");fs.writeFileSync(process.argv[1],JSON.stringify({exitCode:Number(process.argv[2]),ownedContainersRemoved:process.argv[3]==="true",formalTouched:false,scope:"V106_QUERY_EQUIVALENCE_NOT_SYNC_OR_RELEASE"},null,2)+"\n",{mode:0o600})' \
      "${OUT}/cleanup.json" "${status}" "${removed}" || status=1
  fi
  printf 'Evidence: %s\n' "${OUT}"
  exit "${status}"
}
trap cleanup EXIT

[[ $# == 4 && "$1" == --candidate-snapshot && "$3" == --snapshot-sha256 ]] || {
  printf 'Usage: %s --candidate-snapshot ABSOLUTE_PATH --snapshot-sha256 SHA256\n' "$0" >&2
  exit 2
}
SNAPSHOT="$2"
SNAPSHOT_SHA="$4"
[[ "${SNAPSHOT}" == /* && -f "${SNAPSHOT}" && -r "${SNAPSHOT}" && ! -L "${SNAPSHOT}" && "${SNAPSHOT_SHA}" =~ ^[a-f0-9]{64}$ ]] || exit 2
[[ -z "${DOCKER_HOST:-}" ]] || { printf 'DOCKER_HOST override is forbidden\n' >&2; exit 1; }
for dependency in docker java node awk tr mktemp sleep cp shasum dirname basename; do
  command -v "${dependency}" >/dev/null 2>&1 || { printf 'Missing dependency: %s\n' "${dependency}" >&2; exit 1; }
done
[[ "$(shasum -a 256 "${SNAPSHOT}" | awk '{print $1}')" == "${SNAPSHOT_SHA}" ]] || { printf 'Candidate snapshot SHA mismatch\n' >&2; exit 1; }
[[ "$(docker context inspect --format '{{.Endpoints.docker.Host}}')" == unix://* ]] || { printf 'Local Unix Docker socket required\n' >&2; exit 1; }
node -e 'const fs=require("node:fs"),p=require("node:path");const versions=fs.readdirSync(process.argv[1]).map(x=>/^V([0-9]+)__.*\.sql$/.exec(x)).filter(Boolean).map(x=>Number(x[1]));if(Math.max(...versions)!==106)throw Error("This gate requires the V106-only candidate");' \
  "${ROOT}/backend/delivery-app/src/main/resources/db/migration"

for version in 8.4 8.0.39; do
  if [[ "${version}" == 8.4 ]]; then image=sha256:8dbcf531a03aade657e181b9cf2f1d1803ce621a1d55610cb44cb531ab7d7db6
  else image=sha256:ccb8f749bb5e59f9f8f03bf7282c7ef27a93a1814a24f0a8a926fb4e19b7fb97
  fi
  [[ "$(docker image inspect --format '{{.Id}}' "${image}")" == "${image}" ]] || exit 1
  container="${RUN_ID}-mysql-${version//./-}"
  CONTAINERS+=("${container}")
  docker run --detach --pull=never --name "${container}" --label "com.zhuoyu.isolated-run=${RUN_ID}" \
    --publish 127.0.0.1::3306 --env MYSQL_ALLOW_EMPTY_PASSWORD=yes "${image}" \
    --performance-schema=OFF --skip-log-bin >"${OUT}/${version}-container.txt"
  ready=false
  for attempt in {1..90}; do
    if docker exec "${container}" mysqladmin --host=127.0.0.1 ping -uroot >/dev/null 2>&1; then ready=true; break; fi
    sleep 1
  done
  [[ "${ready}" == true ]] || { printf 'Owned MySQL startup timed out\n' >&2; exit 1; }
  [[ "$(docker exec "${container}" mysql -uroot -N -e 'SELECT @@global.log_bin')" == 0 ]] || exit 1
  port="$(docker port "${container}" 3306/tcp)"
  port="${port##*:}"
  [[ "${port}" =~ ^[0-9]+$ && "${port}" -ge 10240 && "${port}" != 18184 ]] || exit 1
  url="jdbc:mysql://127.0.0.1:${port}/mysql?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&rewriteBatchedStatements=true&connectTimeout=5000&socketTimeout=90000"
  (
    cd "${ROOT}/backend"
    NAS_CANDIDATE_MYSQL_URL="${url}" NAS_CANDIDATE_MYSQL_USER=root NAS_CANDIDATE_MYSQL_PASSWORD='' \
      NAS_CANDIDATE_SNAPSHOT="${SNAPSHOT}" NAS_CANDIDATE_SNAPSHOT_SHA256="${SNAPSHOT_SHA}" \
      NAS_CANDIDATE_EVIDENCE_DIR="${OUT}" \
      ./mvnw -o -pl delivery-app -am -Dtest=StorageAutopilotCandidateQueryTest,NasCandidateQueryReferenceTest,NasCandidateQueryMysqlIntegrationTest \
      -Dsurefire.failIfNoSpecifiedTests=false test
  ) >"${OUT}/${version}-tests.log" 2>&1
  for target in delivery-data-steward/com.zhuoyu.delivery.datasteward.storage.StorageAutopilotCandidateQueryTest delivery-app/com.zhuoyu.delivery.app.NasCandidateQueryMysqlIntegrationTest; do
    module="${target%%/*}"
    class="${target#*/}"
    report="${ROOT}/backend/${module}/target/surefire-reports/${class}.txt"
    node -e 'const fs=require("node:fs");if(!/Tests run: 3, Failures: 0, Errors: 0, Skipped: 0/.test(fs.readFileSync(process.argv[1],"utf8")))process.exit(1)' "${report}"
    cp "${report}" "${OUT}/${version}-${module}-tests.txt"
    cp "${ROOT}/backend/${module}/target/surefire-reports/TEST-${class}.xml" "${OUT}/${version}-${module}-tests.xml"
  done
  reference_report="${ROOT}/backend/delivery-app/target/surefire-reports/com.zhuoyu.delivery.app.NasCandidateQueryReferenceTest.txt"
  node -e 'const fs=require("node:fs");if(!/Tests run: 1, Failures: 0, Errors: 0, Skipped: 0/.test(fs.readFileSync(process.argv[1],"utf8")))process.exit(1)' "${reference_report}"
  cp "${reference_report}" "${OUT}/${version}-reference-tests.txt"
  cp "${ROOT}/backend/delivery-app/target/surefire-reports/TEST-com.zhuoyu.delivery.app.NasCandidateQueryReferenceTest.xml" "${OUT}/${version}-reference-tests.xml"
  [[ "$(docker exec "${container}" mysql -uroot -N -e "SELECT COUNT(*) FROM information_schema.schemata WHERE LEFT(schema_name,4)='nas_'")" == 0 ]] || { printf 'Owned schema cleanup failed\n' >&2; exit 1; }
  remove_owned "${container}"
  printf 'PASS MySQL %s V106-only query equivalence; owned schema/container cleaned\n' "${version}"
done
printf 'NOT_RELEASED; no production database, NAS, object storage or queues accessed\n'
