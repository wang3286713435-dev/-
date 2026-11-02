# NAS Project Intake F1 Integration

Date: 2026-11-02. Product tree: `657f8b5`. Status: CONTROL_FOUNDATION_VALIDATED / WORKER_INCOMPLETE / NOT_RELEASED.

## Scope

This candidate replays only the existing project admission, persistent run, real employee owner, shared directory root and Collab provisioning foundation onto maintained source `5b7cac246420d8d27fd3f062be435bf6f7e623af`. It does not merge the entire old `cdc81ab` research branch or introduce another file ledger.

Sequence: `9c8cff1 -> be9daa0 -> 51cee2c -> a208dd7 -> fbae720 -> ceb8c67 -> d86ce76 -> bf5f982 -> ef759e2 -> 5973fdf -> 657f8b5`.

`657f8b5` is the equivalent integration of DataHub frontend candidate `3d15ffd4981a738574dbec90cd771a59ad7e9c5e`. No Collab or miniapp frontend files changed.

## Shared Contract

Consumer-only order: `ceb8c67 -> bf5f982 -> 5973fdf`. These commits contain only platform-contracts changes. Preserve newer consumer contracts through a semantic union rather than replacing a whole generated directory.

Base: `/api/data-steward/nas-initialization`.

- Existing discovery, preflight, initialization, rebind, run read, cancel and proof-bound resume remain.
- `GET /projects/by-id/{projectId}/current`: explicit nullable project handle/current run.
- `POST /projects:current`: `{projectIds:[...]}`, 1-50 unique positive identifiers, current-project-page batch. All requested projects are authorized before any task read, and authorization is checked again before returning. One denied project rejects the batch.
- `GET /projects/{projectHandle}/runs`: bounded generation-keyset history, default 20, maximum 100.
- `POST /projects/{projectHandle}/runs/{runHandle}:pause` and `:retry-failed`: expected row version, current superadmin authorization, transaction and audit. Retry rechecks the configured NAS root identity, not client paths.
- Ordinary authorized members can read current progress but receive no management capabilities. Management commands still require the existing superadmin rules.
- Run includes `canPause`, `canRetry` and a server-owned `projectNavigationPath`. A capability flag is authoritative; it is not a promise that every phase supports a command.
- `PAUSING` and `COMPLETED_WITH_ISSUES` are represented in Java/OpenAPI/generated types and SQL state constraints. The current pause implementation safely fences discovery/inventory/stabilization work; objectification-stage pause/partial failure retry still needs the queue bridge below.

Progress adds `inventoryComplete`, nullable `totalFiles`, `totalBytes`, and `transferredBytes`. Unknown inventory does not expose a guessed denominator. Frozen totals cannot change within a run, and confirmed transfer bytes cannot decrease or exceed the byte total. `waiting` keeps its historical meaning: not-yet-stable/eligible source entries, bounded by `observed-eligible-excluded`; it is not all unprocessed files.

## Migration Decision

Existing V107/V108/V109 bytes are unchanged. The unpublished old initialization V108/V109/V110 were rebased to candidate V110/V111/V112. No formal migration was executed.

- V110 SQL SHA-256: `1c2dbb48915a468aa52f40f274adcbf352c85eaf36887cafd5eac321e6ddc011`
- V111 SQL SHA-256: `218e19d56b609d6938e24a86f7b3674e51842ff9876d43952cc6c3dca5cb36ba`
- V112 SQL SHA-256: `11566f26c30a0edbc6d94c44041eb7eec940d7b701e2c1e08ef1d35f9821f8ed`

## Evidence

Protected artifact directory: `/Users/vc/.zhuoyu-delivery/acceptance/nas-project-intake-20261102-f1`.

- Backend `clean package`: 3,638 tests, failures 0, errors 0, 233 conditional skips. The first run retained a one-second BIM fake-daemon identity-test timeout and stopped before app cleanup; unchanged product code passed the complete repeat after historical service contention was removed. No identity or lease check was weakened.
- Real MySQL 8.0.39 and 8.4: final 80 tests per version, failures/errors/skips 0. Fresh and consecutive upgrades through candidate V112, owner and Collab provisioning, concurrency, pause fencing, frozen progress, state constraints and cleanup were exercised. Final evidence: `mysql-final/`; disposable schemas and containers were removed.
- The first isolation run caught stale deleted migration resources in target/classes; the isolation script now performs `clean test`. Its failure evidence was not rewritten.
- platform-contracts: 71/71 and actual TypeScript check PASS.
- DataHub behavior tests: 242/242; focused `vue-tsc --noEmit -p tsconfig.project-file-manager.json` PASS; Vite production build PASS with existing large-chunk warnings.
- Full `vue-tsc -p tsconfig.app.json` is NOT green: existing test inclusion/Node typing and other app-level errors remain. The default empty root tsconfig check is not counted as full app validation.
- Shared generated SHA-256: `1ac4bc806f53fb50c13731427857983d4ec3c29d58f38049b6270f9202aa02c4`.
- Candidate unified JAR: `delivery-app-f1-657f8b5.jar`, SHA-256 `32463857f0ce0b4ee83ded77ded92f94a7a183caea2146b8948fe8f624205510`. It is a read-only control-foundation artifact, not the complete Worker release.
- OpenAPI schema-export/generated equality passed. This is a configuration/DTO export, not a runtime 18184 or whole-Worker HTTP acceptance claim. No 18184 service is retained.

## Required Next Implementation

The persistent QUEUED run is not yet consumed by a production project intake Worker. The root discovery API lists approved project folders; it does not recursively ingest their contents. Provisioning tests deliberately show no file rows or object writes. These are preparation tests, not content availability tests.

1. Integrate the independently owned bounded recursive inventory reader and Mac pinned directory helper. Persist entries plus cursor under the same project generation and lease; partial scans cannot become complete.
2. Bridge the current generation to the existing objectification jobs/items and safe shared file/version/directory publication. Do not treat private upload/proof receipts as published files.
3. Integrate the preserved H1 verified-content changes from `existing-project-usability-20261029` before any new canonical objectification path. Those seven uncommitted files remain untouched and were not silently included here.
4. Complete zero-byte, all-format and large-file safety capability. The existing 100 MiB verifier limit and unqualified archive/large-file scanning cannot be hidden by shrinking totals or falsely marking files safe.
5. Run real isolated NAS -> object storage -> shared DataHub/Collab listing and content download acceptance, including crash recovery, control commands, permissions and continuous synchronization. Until then do not claim the Worker or all files are available.
6. Perform the separately authorized old-copy cleanup only from a read-only, exact-version inventory with current/history/share/BIM/upload/download references and NAS regeneration proof. No deletion occurred in F1.

## Formal Service Recovery Is Separate

The user separately approved recovery of the existing V109 service. Its evidence is `/Users/vc/.zhuoyu-delivery/maintenance/v109-single-service-20261102/recovery-report.md`. Formal PID 39371 uses the existing V109 JAR SHA `b350cc3422a399f6fdee8c51c0d933165dc9e77838517a1dee379669aa873b70`, Flyway V109/0 failed. It does not run this F1 candidate. No new SQL, F1 frontend or Worker was published.

## F2 Continuation After This Artifact

The following later commits are not contained in the sealed F1 JAR above:

- `da4e955`: equivalent of inventory reader `8af3f22`; bounded DFS, private resumable checkpoint, all ordinary file types/0B/empty directories, two-pass metadata comparison.
- `636b95c`: equivalent of owned H1 archive `4298305`; the seven previously uncommitted safety files are now committed and integrated. Both source and integration checkouts are clean.
- `89af1ab`: equivalent of native adapter `db36919`; pinned Python directory descriptors, full existing admission-identity checks, bounded process lifetime and two concurrent read slots.

Main integration focused tests: 60/60, failures/errors/skips 0, covering H1 plus reader and actual native adapter. Main Python real local-filesystem tests: 12/12. Logs: `/private/tmp/nas-project-intake-f2-native-content-20261102.log` and `/private/tmp/nas-project-intake-f2-native-python-20261102.log`.

These are not a second complete backend/package or a real NAS/MinIO/Collab Worker acceptance result. Production persistent consumption, atomic page/checkpoint persistence, shared canonical publication, zero-byte publication, large-file scanning and true end-to-end availability remain next. Do not use the old F1 JAR as if it contained F2.
