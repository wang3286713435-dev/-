# V106 Candidate Statistics Hotfix

Status: BOTH_MYSQL_SCALE_PASS / LATEST_FULL_AND_RUNTIME_PENDING / NOT_RELEASED.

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

Scale, exact-source full clean package, immutable JAR, isolated actual Spring/runtime and unchanged formal fingerprint gates are still required. A clean source-baseline gate must be rerun after committing; the initial dirty-worktree result correctly refused acceptance and reported no missing/changed migration files.

No formal release, restart, migration, queue write or NAS/object-store mutation is authorized or performed by this candidate. Formal release requires its own successful compatibility/rollback review and user authorization. Keep the separate V137 initialization candidate and all AV/publication/continuous-sync blockers independent.
