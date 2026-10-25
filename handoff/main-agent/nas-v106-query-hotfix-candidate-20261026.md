# V106 Candidate Statistics Hotfix

Status: SOURCE_CANDIDATE / SCALE_AND_FULL_RUNTIME_GATES_PENDING / NOT_RELEASED.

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

The runner serially uses pinned local MySQL 8.4 and 8.0.39 images, random loopback ports and its own container labels. Binary logging is disabled only on its disposable servers. It reads no NAS files and never connects to MinIO/COS or the formal database. It verifies three SQL plus three unit cases per engine, no skips, schema cleanup and owned-container removal. macOS Bash 3.2 is supported. Private evidence root: `/Users/vc/.zhuoyu-delivery/acceptance/nas-v106-query-hotfix-20261026`.

## Release Boundary

Scale, exact-source full clean package, immutable JAR, isolated actual Spring/runtime and unchanged formal fingerprint gates are still required. A clean source-baseline gate must be rerun after committing; the initial dirty-worktree result correctly refused acceptance and reported no missing/changed migration files.

No formal release, restart, migration, queue write or NAS/object-store mutation is authorized or performed by this candidate. Formal release requires its own successful compatibility/rollback review and user authorization. Keep the separate V137 initialization candidate and all AV/publication/continuous-sync blockers independent.
