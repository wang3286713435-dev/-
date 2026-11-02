#!/usr/bin/env bash
set -euo pipefail
umask 077

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$(mktemp -d "${TMPDIR:-/tmp}/zhuoyu-nas-p2.XXXXXX")"
RUN_ID="$(basename "${OUT}" | tr '[:upper:]' '[:lower:]')"
CONTAINERS=()
cleanup() {
  local container
  for container in ${CONTAINERS[@]+"${CONTAINERS[@]}"}; do
    docker rm --force --volumes "${container}" >/dev/null 2>&1 || true
  done
}
trap cleanup EXIT

for dependency in docker java awk grep tr mktemp cp sleep; do
  command -v "${dependency}" >/dev/null 2>&1 || { printf 'Missing dependency: %s\n' "${dependency}" >&2; exit 1; }
done
[[ $# == 0 ]] || { printf 'Usage: %s\n' "$0" >&2; exit 2; }
[[ -z "${DOCKER_HOST:-}" ]] || { printf 'DOCKER_HOST override is forbidden\n' >&2; exit 1; }
ENDPOINT="$(docker context inspect --format '{{.Endpoints.docker.Host}}')"
[[ "${ENDPOINT}" == unix://* ]] || { printf 'Local Unix Docker socket required\n' >&2; exit 1; }

for version in 8.0.39 8.4; do
  image="mysql:${version}"
  docker image inspect --format '{{.Id}}' "${image}" >"${OUT}/${version}-image.txt"
  container="${RUN_ID}-mysql-${version//./-}"
  docker run --detach --pull=never --name "${container}" --label "com.zhuoyu.isolated-run=${RUN_ID}" \
    --publish 127.0.0.1::3306 --env MYSQL_ALLOW_EMPTY_PASSWORD=yes "${image}" \
    --performance-schema=OFF >"${OUT}/${version}-container.txt"
  CONTAINERS+=("${container}")
  ready=false
  for attempt in {1..90}; do
    if docker exec "${container}" mysqladmin -uroot --host=127.0.0.1 ping >/dev/null 2>&1; then ready=true; break; fi
    sleep 1
  done
  [[ "${ready}" == true ]] || { printf 'MySQL startup timed out\n' >&2; exit 1; }
  port="$(docker port "${container}" 3306/tcp | awk -F: 'NR==1 {print $NF}')"
  [[ "${port}" =~ ^[0-9]+$ && "${port}" != 3306 ]] || exit 1
  (
    cd "${ROOT}/backend"
    NAS_P2_MYSQL_URL="jdbc:mysql://127.0.0.1:${port}/mysql?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC" \
    NAS_P2B_MYSQL_URL="jdbc:mysql://127.0.0.1:${port}/mysql?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC" \
      ./mvnw -o -pl delivery-app -am \
      -Dtest=NasInitializationMysqlIntegrationTest,NasIntakeWorkerMysqlIntegrationTest,NasIntakeFailurePolicyTest,NasInitializationProgressPolicyTest,NasProjectRootScannerTest,NasRootAdmissionMysqlIntegrationTest,NasInitializationControllerTest,NasProjectProvisioningMysqlIntegrationTest,SharedNasProjectProvisioningAdapterTest,NasProjectIntakeControllerTest,NasProjectIntakeQueryServiceTest,NasInitializationHistoryTest,NasInitializationContractOpenApiConfigurationTest \
      -Dsurefire.failIfNoSpecifiedTests=false clean test
  ) >"${OUT}/${version}-tests.log" 2>&1
  for suite in NasInitializationMysqlIntegrationTest NasIntakeWorkerMysqlIntegrationTest NasIntakeFailurePolicyTest NasInitializationProgressPolicyTest NasProjectRootScannerTest NasRootAdmissionMysqlIntegrationTest NasInitializationControllerTest NasProjectProvisioningMysqlIntegrationTest SharedNasProjectProvisioningAdapterTest NasProjectIntakeControllerTest NasProjectIntakeQueryServiceTest NasInitializationHistoryTest NasInitializationContractOpenApiConfigurationTest; do
    module=delivery-app
    package=com.zhuoyu.delivery.app
    if [[ "${suite}" == NasIntakeFailurePolicyTest || "${suite}" == NasInitializationProgressPolicyTest || "${suite}" == NasProjectRootScannerTest || "${suite}" == NasInitializationControllerTest || "${suite}" == NasProjectIntakeControllerTest || "${suite}" == NasProjectIntakeQueryServiceTest || "${suite}" == NasInitializationHistoryTest ]]; then
      module=delivery-data-steward
      package=com.zhuoyu.delivery.datasteward.nas.initialization
    fi
    if [[ "${suite}" == NasIntakeWorkerMysqlIntegrationTest || "${suite}" == NasRootAdmissionMysqlIntegrationTest || "${suite}" == NasProjectProvisioningMysqlIntegrationTest ]]; then
      package=com.zhuoyu.delivery.datasteward.nas.initialization
    fi
    if [[ "${suite}" == SharedNasProjectProvisioningAdapterTest ]]; then
      package=com.zhuoyu.delivery.integration.nas
    fi
    if [[ "${suite}" == NasInitializationContractOpenApiConfigurationTest ]]; then
      package=com.zhuoyu.delivery
    fi
    report="${ROOT}/backend/${module}/target/surefire-reports/${package}.${suite}.txt"
    grep -Eq 'Tests run: [1-9][0-9]*, Failures: 0, Errors: 0, Skipped: 0' "${report}"
    cp "${report}" "${OUT}/${version}-${suite}.txt"
  done
  remaining="$(docker exec "${container}" mysql -uroot -N -e \
    "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name LIKE 'nas_p2_%' OR schema_name LIKE 'nas_intake_%'")"
  [[ "${remaining}" == 0 ]] || { printf 'Isolated schema cleanup failed\n' >&2; exit 1; }
  printf 'PASS MySQL %s; schemas cleaned\n' "${version}"
done
printf 'NOT_RELEASED; evidence: %s\n' "${OUT}"
