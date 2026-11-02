# NAS Project Intake F3 Acceptance

Date: 2026-11-02. Status: ISOLATED_INTAKE_ACCEPTANCE_PASS / NOT_RELEASED.

This is a continuation of `nas-project-intake-f1-20261102.md`, not a replacement of its historical artifact facts. The recovered repository has no `main` ref. The working branch is `codex/nas-project-intake-20261102`, based on maintained source `5b7cac246420d8d27fd3f062be435bf6f7e623af`. The old shared checkout was not used for building or overwritten.

## Product And Artifact Boundaries

F3 backend product is `18f3139593f5b34abc79022abc1b82493cd8e99f`:

`77e5f05 -> 6d29076 -> ac49f25 -> 338a97d -> 95c5560 -> 6b8215c -> 18f3139`.

- `77e5f05`: qualified, bounded all-file intake scanner and content proof.
- `6d29076`: existing test fixtures aligned with the proof contract, without weakening rejection cases.
- `ac49f25`: frozen inventory root/file identity carried into the native reader and repeat guards.
- `338a97d`: encrypted archives have a distinct file failure, not a false virus verdict.
- `95c5560`: private persistent inventory, fenced background consumer and shared current revision publication.
- `6b8215c`: dual-MySQL test entry point covers F3.
- `18f3139`: real HTTP acceptance exposed duplicate role joins; use authorization EXISTS rather than duplicate file rows/counts.

Later frontend-only corrections are `c4906542505e94c7dc2b45bea18c5477f2440b28` and `a088ca3c9eae5ecbef544fe92f6bdc6a59c3abff`. The first removes obsolete unregistered-project guidance after successful creation; the second distinguishes confirmed zero-file inventory from an unknown total. Neither changes backend bytes.

Sealed backend JAR:

- `/Users/vc/.zhuoyu-delivery/acceptance/nas-project-intake-20261102-f3/delivery-app-f3-18f3139.jar`
- SHA-256 `5383ddb2653337e6ee120c4cdca6bc3af592765b767851ffd995e0243a7c44ea`
- Earlier `delivery-app-f3-95c5560.jar` has SHA `9c6e286e3153682e1b0c0f78fd29dff4cde9cea86664047fcca0d04671db1a9f` and does not include the pagination correction. Retain it as earlier acceptance provenance, not the final artifact.

## Implemented Behavior

The API-triggered INITIALIZE / REBUILD / RECONCILE run is now consumed. Both `delivery.nas.initialization.enabled` and `delivery.nas.initialization.worker.enabled` default off and must be explicitly enabled together.

- At most two in-process slots, no unbounded executor queue, exact project/run lease and row-version fences, bounded inventory pages and checkpoints.
- Two-pass inventory freezes real totals only after comparison. Directory changes restart a bounded scan generation without mixing prior private entries.
- Frozen admitted authority/root/filesystem/file identities and exact mtime/size are rechecked. No symlink/path fallback or filename-based object proof is used.
- Account, project, source mapping and authorization are rechecked through the existing application/transaction boundary.
- Contents are fully hashed and scanned, then mirrored through the existing storage service. File, object version, revision and current pointer remain the shared DataHub/Collab ledgers.
- Drafts do not masquerade as downloadable current files. A verified replacement does not overwrite the old current revision before publication.
- Ordinary file types, unknown binary, empty files and empty directories are supported. Archive-only/executable content remains non-previewable. This is not a claim that every possible file format has a trusted parser.
- Directory JSONL manifests are private immutable object-storage receipts. NAS is read-only; no source files are deleted.
- One file is processed per objectification quantum. A bounded heartbeat renews the lease during long I/O. Real transfer bytes remain null when not measured rather than fabricated from verified bytes.
- Publication and progress are committed under the same lease fence. Security failures do not publish. Source downtime delays project work rather than generating one issue per file.

The added preparation tables are private inventory/checkpoint data, not a second business file/version/object ledger.

## Candidate Migrations And Contracts

Formal remains V109. Candidate migration chain is strictly V109 -> V110 -> V111 -> V112 -> V113. Existing V107-V109 bytes were not changed.

| Version | SQL SHA-256 |
| --- | --- |
| V110 | `1c2dbb48915a468aa52f40f274adcbf352c85eaf36887cafd5eac321e6ddc011` |
| V111 | `218e19d56b609d6938e24a86f7b3674e51842ff9876d43952cc6c3dca5cb36ba` |
| V112 | `11566f26c30a0edbc6d94c44041eb7eec940d7b701e2c1e08ef1d35f9821f8ed` |
| V113 | `9e6c04b0457f9ad82ea1c98abc7195d87baa89e575473565231afea8d2223cb9` |

V113 adds next-poll scheduling and the private resumable inventory/entry tables. It has not been executed against formal MySQL.

Consumer-only contract order remains `ceb8c67 -> bf5f982 -> 5973fdf`. F3 does not introduce a new public DTO. Preserve newer consumer schemas through a semantic union.

- Runtime OpenAPI SHA: `f43dc69587b46a0cf05b7ab40bc4da8c6e8698f122ad2e42958d9f04ceea0e52`.
- Generated NAS contract SHA: `1ac4bc806f53fb50c13731427857983d4ec3c29d58f38049b6270f9202aa02c4`.
- Runtime OpenAPI equals repository-generated types and the actual installed frontend package after an offline frozen-lockfile dependency refresh. Package manifest and lockfile bytes did not change. The earlier stale installed-package failure remains in evidence.

## Actual Acceptance

Evidence root: `/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102` (called H below). Backend artifact root: `/Users/vc/.zhuoyu-delivery/acceptance/nas-project-intake-20261102-f3`.

- Final backend clean package: 3,759 tests, failures 0, errors 0, 239 conditional skips. Log: `/private/tmp/nas-intake-f3-full-package-r4.log`.
- Final complete frontend package test entry point `corepack pnpm test`: 249/249, failures/skips 0. DataHub-only subset is 170/170 and the feature-related subset is 46/46; these overlapping counts are not summed. Log: artifact root `frontend-all-tests.log`.
- Focused `tsconfig.project-file-manager.json` typecheck passed. Vite build passed, 124 files / 12,972,748 bytes; dist manifest SHA `77f64db1b79ed848ae0c2d15d711e71f3c5e735ccdb84317175b7f2ca64b6d9a`, index SHA `0464e7fa6c2d70f5e867b0449adaae3d62cde6c07f965df133b143c76f0cafee`. Evidence: `H/http-e2e/final-frontend-a088ca3/`.
- The default `vue-tsc --noEmit` exits 0 against an empty root files/reference configuration; it is not full-app proof. Explicit `vue-tsc --noEmit -p tsconfig.app.json` reports 176 diagnostics (including Node test typing and other modules). Full-app typecheck remains NOT green and is not hidden by the focused pass or Vite build.
- Final real MySQL 8.0.39 and 8.4: 87 tests per version, failures/errors/skips 0. Fresh and consecutive candidate upgrades, fencing, transactions, shared publication and duplicate-grant pagination exercised. Disposable schemas and test containers cleaned by the script. Evidence copied into the artifact root `mysql-final/` from `T/zhuoyu-nas-p2.T2OpRG`.
- Qualification of the separate isolated ClamAV: raw 9/9, final Java 6/6, report SHA `c7a912031b24589e3a9e965345949959d755060a79a494f928412b202ee2c043`. Formal ClamAV is not qualified by this result.
- Native/local filesystem fixtures include 0B, unknown/no-extension, Chinese paths, `.bak`, `.db`, OSGB, 100 MiB + 1 byte, empty directories and intentional exclusions. No synthetic source was represented as real SMB NAS.
- Real discovery/preflight/initialize APIs created four isolated projects A/B/C/D; C was created using the DataHub browser form with a real fixture employee selected as owner. No SQL project/member seed was substituted for creation.
- A/B/D completed with 13/2/3 verified files; C completed with zero files and a shared empty child directory. Eight logical directories, including empty ones, agree across the shared query paths.
- 18 business fixture files: 54 complete downloads across DataHub, Collab current and Collab exact revision matched full checksums; 56 Range samples passed. Large transfers stayed in local isolated MinIO, not COS.
- Initial content proof: `H/http-e2e/download-checks/20261102T093830Z-a561d218/result.private.json`. The later final-JAR targeted repeat covers duplicate-role pagination, current/exact downloads, zero-byte/archive-only files and access negatives: `H/http-e2e/download-checks/20261102T095802Z-2c8de257/result.private.json`.
- B initially exposed total/raw 4 but unique 2 because of two authorization grants. After `18f3139`, total/raw/unique are 2, page size 1 produces two distinct pages then an empty third page. The real SQL red test was retained; the fix is not client-side deduplication.
- Idempotent initialization reuses the same run. Stale-row pause rejects; pause/resume through OBJECTIFY passed. Unauthorized management and cross-project reads reject. The historical list contract may return an empty authorized subset rather than HTTP 403; the acceptance harness was corrected without relaxing the product guard.
- Controlled fixture membership revocation immediately invalidated existing DataHub tickets and Collab content paths; the exact original fixture relationships were restored in finally/CAS cleanup. Evidence: `H/http-e2e/revocation/runs/20261102T095121Z-4f30d9a0/result.private.json`.

## Real Process-Crash Recovery

This was executed against the sealed original F3 JAR, before the independent pagination fix; the backend consumer itself was not changed afterwards.

- A generation 2 reconcile run was killed at OBJECTIFY with verified 1/13.
- Restart used the same JAR/config. Before natural lease expiry, the row/epoch/counters remained unchanged; no early takeover.
- After the original 120-second lease naturally expired, the same run resumed and completed 13/13.
- No SQL lease edit, replacement run or progress rollback occurred.
- File IDs, asset UUIDs, current revisions, object versions, storage objects, ETags and all content versions matched the original baseline. There were 18 content versions before and after; only a new directory-generation manifest was added.
- Evidence: `H/http-e2e/intake/restart/recovery-summary.json` and `H/http-e2e/minio-audit/runs/20261102T094725.208981Z`.

## Formal Service Is Separate And Unchanged

The user-approved unique V109 recovery is complete. Final read-only check at 2026-11-02T10:09:24Z:

- Exactly one loaded DataHub backend label: `com.zhuoyu.datahub.backend.v109.readrepair.57073f5.20261031`.
- Managed PID = 8080 listener PID = 39371; actual JAR path and SHA match the approved V109 artifact.
- JAR SHA `b350cc3422a399f6fdee8c51c0d933165dc9e77838517a1dee379669aa873b70`, health UP.
- Flyway V109, successful versioned rows 106, failed 0.
- BIM jobs/attempts/artifact sets/READY = 4/11/4/4.
- Receipt: artifact root `formal-final-readonly.json`. Recovery configuration/JAR backup and rollback are under `/Users/vc/.zhuoyu-delivery/maintenance/v109-single-service-20261102/`.
- Public DataHub and Collab entry GETs returned HTTP 200. One initial DataHub CLI TLS connection failed; both the subsequent direct retry and the existing configured local-proxy route returned 200. This is recorded as a transient connection result, not a persistent backend failure or a reason to change proxy/server configuration.

This batch did not migrate the formal database, initialize a real NAS project, delete formal objects or start a BIM Worker. Normal existing background processes are not represented as whole-database zero writes.

## Explicit Remaining Gates

1. The initial real NAS check was INSUFFICIENT (`NAS_NOT_MOUNTED`), retained as historical evidence. After the user reconnected NAS, the bounded compatibility repeat at 2026-11-02T10:52Z passed using the sealed final backend JAR and frozen helpers: two pages (authority plus one project root), Java `smbfs` FileStore/F1 identity, and one naturally encountered 10,466-byte file read through the frozen pinned FD reader and hashed without retaining its body. Evidence: `H/http-e2e/nas-compat-r4/runs/20261102T105213.480426Z/result.private.json`. NAS writes/DB requests/MinIO requests/initializations were all zero. This supersedes the mount prerequisite failure only; full-NAS inventory, all-file availability and throughput remain unverified.
2. Formal large/all-file scanning needs a separately qualified daemon and capacity configuration. The existing formal 100 MiB scanner cannot inherit the isolated daemon's qualification by assertion.
3. The new consumer has not been integrated with legacy Autopilot/queue ownership. Do not enable both on the same project without an explicit coexistence/drain gate.
4. Periodic automatic reconciliation, moved-file identity rebinding, absent-after-two-complete-scans plus 24-hour retirement and project self-rebuild thresholds are not implemented in this candidate. API-triggered RECONCILE is not continuous NAS synchronization.
5. No 1-2 day full-company throughput promise is established by these bounded fixtures. Real NAS volume/capacity and concurrency qualification are still required.
6. Old object-copy deletion has not been executed. A bounded 200-object sample with no eligible deletions is not a complete inventory or a deletion authorization substitute. Exact version/reference and NAS regeneration proof remain required.
7. No new formal release authorization is inferred from the separate V109 service-recovery approval. No public DataHub/Collab/miniapp static package has been switched by F3.

## Final Browser And Retained Environment Receipt

Final frontend product `a088ca3` passed seven actual browser checks with real APIs and five screenshots. C/project 6 shows confirmed empty inventory as `本轮无文件`, without `总量待确认` or a numeric 0/0 percentage. A/project 3 retains generation 2, verified 13/13 and 100%. The employee sees A/D/C but not B and has no new-project control. Existing-project reopening was tested after the UI fixes; no new project was created in this final repeat (`initializeRequests=0`). The post-creation branch is covered separately by unit tests and the earlier real C creation.

- Result: `H/http-e2e/ui/runs/2026-11-02T10-13-02.754Z/ui-result.json`.
- SHA-256: `f0d2b724a7c9b953de7fa5937b22733a464f8d4dc645345da58c57e4de443718`.

The authoritative retained-environment receipt is `H/http-e2e/current-safe-runtime-20261102.json`, recorded at 2026-11-02T10:13:12Z. The older contradictory resource receipt was retained separately and `resources-safe.json` now matches the current receipt.

- Isolated backend PID 433 / port 18184 / final JAR SHA `5383ddb...c44ea`; isolated Vite PID 5993 / port 18185.
- Isolated MySQL port 64427, schema `nas_intake_http_20261102_u_861d1e5e`, V113 / 110 successful versioned migrations / 0 failed.
- Five fixture runs, zero active runs. Retained object-store and scanner resources are exclusively test resources; no formal source or object writes are implied.
- `H/http-e2e/stop-owned-resources.py` defaults to read-only status. Explicit `--stop` first verifies exact PID/JAR/config/container identities, stops only the owned backend/Vite/MinIO/ClamAV and deletes no data or evidence. It excludes the shared MySQL container. Script SHA `3d62fcba492052aa5a5bdaacf11590c6aec7f4b942752ef4ba132e41b1165b53`.
- The environment is intentionally retained for the NAS reconnection follow-up. Do not stop or delete its processes, schemas or object-store container by name alone.

Final conclusion remains ISOLATED_INTAKE_ACCEPTANCE_PASS / NOT_RELEASED. The explicit full-app typecheck, full-NAS/capacity and legacy-executor ownership gates above remain open; the bounded real-SMB compatibility prerequisite has passed. The formal service is still the recovered V109.
