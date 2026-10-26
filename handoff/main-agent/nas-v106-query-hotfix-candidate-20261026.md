# V106 Candidate Statistics Hotfix

Status: GO_FOR_V106_HOTFIX_RELEASE_REVIEW / NOT_RELEASED.

## Scope And Provenance

This independent branch starts at `649bd8f5108c98b76838fedeefce0536a699c6aa`, which adds only adoption documents/source gates to the user-adopted reconstructed V106 source `07705abda55a55e1b07dd8b1fe9d530319fdd3e1`. Historical Git ancestry to formal `9816261a` is not recovered. Do not present the reconstructed source as original history.

The only product file changed is `StorageMigrationApplicationService.java`. Its resulting contents are byte-identical to the already isolated-tested P1 optimization at `2d956d080057cf0c3d0aa2c81eb42362a3875e2c`. This branch deliberately does not take P1's locator lifecycle fix, V107 or any later NAS initialization feature. Maximum migration stays V106; all 103 historical migration files/checksums must remain unchanged.

The full statistics query drives binding lookup from authorized projects through the existing index and materializes the globally ambiguous source/candidate file union once. The broad preflight uses the same authorized-project driving order. All old safety predicates, per-file ambiguity exclusion, priority CASE, permission filter and maximum size remain unchanged. No DTO, OpenAPI, frontend, scanner, worker, queue, configuration or scheduling change is included.

## Live Read-Only Motivation

On 2026-10-26, formal V106 was health UP, but read-only JVM stacks and MySQL process-list evidence showed both scheduler and scan callback waiting in the old candidate-statistics SQL for many minutes. RUNNING/UP alone did not prove timely NAS synchronization. Evidence is retained separately under `/Users/vc/.zhuoyu-delivery/acceptance/nas-initialization-p5e-20261025/formal-autopilot-*20261026-055*.{txt,json}`. No query was killed, no service restarted and no queue changed.

This candidate targets that identified bottleneck only. It does not admit the 19 currently unmapped NAS project roots, re-objectify files or prove NAS/MinIO alignment.

## Tests And Reproduction

Three incremental RED/GREEN unit cycles separately prove authorized-project query driving, ambiguity materialization and broad preflight driving. All three now pass. Ten-module test compilation passes. Runner guards cover invalid options, forbidden remote Docker and snapshot hash mismatch before any Docker request, retaining the original error and a cleanup receipt.

The real-scale fixture and independent old-SQL reference are reused from P1, excluding its V107 migration test. The three remaining SQL cases compare exact file sets, counts and priorities, old native SQL on controlled cases, EXPLAIN binding access and a 1,000-eligible-file workload. They assert no migration after V106 and unchanged migration history. The old full query has a three-second probe limit; a timeout is not a measured completed old result.

The de-identified snapshot is from the 2026-10-23 read-only V106 export, SHA-256 `95c0af2f1af8f2e0446ec8a529594f8e97df1703b29e1f1be30791248af2f7c4`. It contains 133,184 file rows, 130,926 bindings, 97,998 active object-version rows, 98,605 observations and 82,101 governance rows. Generic names/paths replace real source/storage names. It is neither a fresh NAS scan nor proof of completed objectification.

```bash
/bin/bash scripts/dev/check-nas-v106-query-isolated.sh \
  --candidate-snapshot /PRIVATE/PATH/deidentified-query-snapshot-final.jsonl \
  --snapshot-sha256 95c0af2f1af8f2e0446ec8a529594f8e97df1703b29e1f1be30791248af2f7c4
```

The runner serially uses pinned local MySQL 8.4 and 8.0.39 images, random loopback ports and its own container labels. Binary logging is disabled only on its disposable servers. It reads no NAS files and never connects to MinIO/COS or the formal database. It verifies three SQL plus three product-query unit cases and one reference-shape unit case per engine, no skips, schema cleanup and owned-container removal. macOS Bash 3.2 is supported. Private evidence root: `/Users/vc/.zhuoyu-delivery/acceptance/nas-v106-query-hotfix-20261026`.

The first standalone V106 scale run did not pass: a newly added 30-second socket timeout interrupted the old-SQL reference whose existing statement deadline is 60 seconds, and its still-running owned query also delayed schema drop. The runner still removed its owned server/container. `combined-query-first-failed-evidence.tar.gz` and `combined-query-first-failed-reports.tar.gz` retain this failed run. Align the isolated socket timeout to 90 seconds, after the reference's unchanged 60-second statement deadline. The optimized-query median-under-two-seconds/every-run-under-five-seconds acceptance remains unchanged. This transport correction is not a claim that the reference or candidate has now passed; a complete rerun is required.

The next run isolated an independent-reference planning issue: its old relation retained all predicates but had lost the native SELECT STRAIGHT_JOIN hint. Under V106 this reference reached its unchanged 60-second statement deadline. `combined-query-reference-timeout-evidence.tar.gz` retains that failure. Restore only the native join-order hint to the test reference; do not change product SQL or its performance acceptance. A new pure-reference regression requires the hint and byte-identical non-ambiguity relation/priority CASE. The initial regression incorrectly assumed the frozen fixture had no leading provenance comment, so its first RED/GREEN-named logs are both setup failures and are not TDD proof. The corrected `reference-native-join-hint-valid-red.log` fails specifically on the reference missing the hint; `reference-native-join-hint-valid-green.log` passes. The intervening overall failed run and its passing SQL sub-results remain archived as `combined-query-reference-fixture-comment-failed-evidence.tar.gz`; those sub-results were not promoted as overall acceptance.

## Final Scale Results

`combined-query-final-mysql84-mysql80.log` and `combined-query-final-evidence.tar.gz` record seven executed tests per engine, zero failures/errors/skips, no schema beyond V106, unchanged 103-row historical migration chain, and complete owned schema/container cleanup.

| Measurement | MySQL 8.4.10 | MySQL 8.0.39 |
| --- | ---: | ---: |
| Optimized formal-shaped snapshot statistics | 587 ms | 1,407 ms |
| 1,000 eligible-file workload | 550 / 528 / 492 ms | 718 / 601 / 705 ms |
| Old full-statistics probe | timed out at 3,132 ms | timed out at 3,034 ms |

Exact candidate identity sets, project counts and minimum priorities agree with the independent reference. All 29 controlled cases, including nine eligible cases and global ambiguity/cross-project exclusions, also agree with native old SQL. Snapshot candidates are zero under the unchanged old eligibility gates; that is not a claim of objectification completeness. EXPLAIN rejects full binding-table access for the optimized query. These local clone timings are not a promise of production latency.

The product/source parent `a14c64ab607454c6b674e266f04ac81dd3262b3b` passed a complete ten-module clean package: 3,422 tests, zero failures/errors, 163 conditional skips. XML was aggregated with an actual XML parser and module-qualified reports archived before SQL-specific reruns. JAR SHA-256 was `33821e8b9ad62c89e68a0fd3fae220638503886b875912606df0f146d2984477`, retained as a parent build only. The added test-reference correction requires a latest-source full rebuild and new immutable fingerprint before final acceptance. Shared contracts passed 67/67 and typecheck; actual runtime-generated comparison is still pending.

## Release Boundary

## Final Exact-Source And Runtime Gates

Exact product/test source `b529ce9343e56b1466e3627bdc014bce5a4b9b5e` passed all ten modules in a new clean package: 3,423 tests, zero failures/errors, 163 conditional external-service skips, 679 fresh XML suites across eight tested modules. No XML from the prior selected SQL run was counted. Full log: `full-clean-package-reference-final.log`; XML aggregation/archive: `full-clean-package-b529ce9-test-summary.json` and `full-clean-package-b529ce9-reports.tar.gz`.

Immutable JAR: `/Users/vc/.zhuoyu-delivery/acceptance/nas-v106-query-hotfix-20261026/nas-v106-query-b529ce9.jar`, mode 0400, SHA-256 `33821e8b9ad62c89e68a0fd3fae220638503886b875912606df0f146d2984477`. The rebuilt bytes match the parent JAR because later changes affect test/reference/runner evidence only. This does not replace the new exact-source full test requirement, which was separately completed.

The private reusable runtime runner is `/Users/vc/.zhuoyu-delivery/acceptance/nas-v106-query-hotfix-20261026/check-v106-query-runtime.mjs`, SHA-256 `9fb23cd2419fe48c73b0c6f2055d8318e276e8847e0feae6a172fcc76f1b80b4`, mode 0600. It requires explicit JAR/source hashes, a clean checkout and free 18184, removes inherited application environment, uses its own pinned loopback MySQL and private credentials, and disables all storage/asset/BIM execution paths. The enabled Viewer/mobile surface is for contract inspection only, with a random disposable token key and invalid external origin.

Actual runtime evidence: `runtime-b529ce9.log`, `runtime-b529ce9-evidence.tar.gz`, and `v106-query-runtime-874aa19e499f053c01ac/result.json`. Five groups pass: actual Spring startup/health/owned listener; fresh V1-to-V106 exact 103 migrations with failed=0; original Autopilot route in runtime OpenAPI; all six existing generated shared-contract families match runtime; anonymous Autopilot access remains 401. Canonical runtime OpenAPI SHA-256: `de790cacdca31604f64ebe5ebdea0e0c60cda0365c6c4ae75ae015aecefd23c7`.

Cleanup confirms candidate stopped, 18184 released, owned container removed, private credentials removed and formal 8080 fingerprint unchanged. No formal database/storage write occurred. This is startup/contract/query compatibility acceptance, not a three-client full business E2E or proof of completed NAS synchronization.

Clean source-baseline gate passes: 1,895 adopted source fingerprints, all 103 formal migration files unchanged, candidate maximum V106, no missing migration, historical Git ancestry still explicitly false. Reports: `source-baseline-v106-clean.json` and `source-baseline-v106-final.json`. The initial dirty-worktree result correctly refused acceptance and was retained separately.

Formal read-only check during this batch: PID 17076, health UP, Flyway V106/failed=0; two original candidate-statistics queries were still executing, maximum observed age 1,005 seconds. The formal JAR remained SHA-256 `5da4d44f6758f458b05d0933044a20f568133a698cedadb6bafeb64cfc981b72`. A later physical-root check confirmed an actual SMB mount, readable authoritative root and 35 direct non-hidden directories with stable identity/listing during the check. Neither observation proves complete recursive NAS/MinIO alignment.

No formal release, restart, migration, queue write or NAS/object-store mutation is authorized or performed by this candidate. Formal release requires its own successful compatibility/rollback review and user authorization. Keep the separate V137 initialization candidate and all AV/publication/continuous-sync blockers independent.

The user has been asked asynchronously whether to authorize this independent no-migration V106 release. Until a response and complete formal preflight/backup/rollback checks, do not restart 8080 or change configuration. Continued development of the separate initialization branch is not blocked by that pending release decision.

## Formal Read-Only Contract Comparison

At 09:20 CST on 2026-10-26, the live formal OpenAPI was fetched read-only and compared to the accepted candidate runtime. Both contain 549 paths. There are no formal-only paths, candidate-only paths, changed common paths, missing schemas or changed common schemas. The sole changed top-level key is `servers`; removing only that service-address field makes the entire canonical documents identical, SHA-256 `45a6dc4cc0fe88853386d8eaa63996198fea91f45a20dcdfe5f398e904629888`.

Raw formal canonical OpenAPI SHA-256 is `dbe378eb123a8546a5aceee7762fb06d52d80f4fc882344a1e71a0d431ccb2ef`; candidate remains `de790cacdca31604f64ebe5ebdea0e0c60cda0365c6c4ae75ae015aecefd23c7`. Evidence under the same private root: `formal-openapi-readonly.json` and `formal-hotfix-openapi-readonly-comparison.json`. This adds contract-compatibility evidence only; it is not release authorization, formal backup/rollback completion or production query execution acceptance. No formal write was made and the runtime artifact/product source did not change.

## Operational Write Boundary

Source review confirms that restoring the existing RUNNING Autopilot can create ordinary objectification jobs after its existing infrastructure/selection checks. Its readiness probe may itself perform disposable object IO, and the existing queue processor can write MinIO objects. A no-manual-write SQL hotfix is therefore not a promise of zero automatic IO after restart. Do not call provider-readiness during a read-only audit, or silently pause/change the current queue/configuration to manufacture a zero-write result.

The asynchronous authorization question has been clarified to distinguish controlled V106 release plus restoration of existing automation from the separate 35-project/V137 initialization rollout. Authorization remains pending. Any actual release still requires fresh exact-state/space/backup/rollback/security checks. Faster SQL is not whole-file AV qualification, NAS freshness proof or permission to bypass the separate unresolved scanner safety gate. No production action was taken to prepare this note.

At 11:19 CST an offline comparison rehashed both immutable JARs, enumerated and hashed their actual `BOOT-INF/classes/db/migration` resources, and proved all 103 paths/SQL bytes identical with maximum V106. Migration-manifest digest: `6e4337667f6d5696f2f4582311c062bb2d5be9cfafa41cf7e897dd6ff8257c8d`. Evidence: `formal-hotfix-sql-offline-comparison.json`. This did not connect to or change the database and does not replace release-time Flyway validation/backup/authorization.
