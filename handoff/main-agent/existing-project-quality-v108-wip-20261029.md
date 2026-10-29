# Existing Project Quality Query: V108 Work In Progress

Status: TDD_AND_SMALL_MYSQL_PASS / SCALE_AND_RELEASE_GATES_PENDING / NOT_RELEASED.

Base: V107 product d9ed605 plus release evidence 1338ce0. The protected shared
main checkout is not the build/development directory. This work has its own
branch `codex/existing-project-quality-v108-20261029` in the reused clean worktree.

Formal currently remains V107, PID37332, normal Flyway enabled, failed0. Do not
confuse these unbuilt V108 source changes with the immutable formal V107 JAR.
The full release/repair/backup evidence is in the private V107 release root
recorded by the preceding handoff. No formal V108 operation has run.

## Actual Blocker

Browser project switching created long quality-overview reads, followed by JDBC
connection timeouts and directory loads that appeared empty. Formal read-only
EXPLAIN for the witnessed query drives scan tasks then candidates by
`idx_asset_candidate_scan`, estimated cost127685. Project504 has 2,728,261
historical candidate records; the candidate table estimate is about15.65M.
These are historical scan records, not a count of damaged/unusable files.
Do not multiply them again by the employee's project-role count.

## Current Narrow Changes

- AssetQualityRepository replaces role joins with membership EXISTS in file,
  candidate/task, event and risk-project reads. It preserves the existing count
  definition, project/source filters and ownership of unassigned global tasks.
- V108 adds only the nonunique covering index
  `(matched_project_id, deleted, review_status, scan_task_id)` on scan candidates.
  It changes no rows or columns, drops no evidence, uses INPLACE/LOCK NONE and a
  bounded metadata-lock budget. The executed V107 SQL must not be changed.
- A guarded MySQL integration fixture proves duplicate-role correctness,
  cross-project/revoked membership denial, global/source-filter semantics,
  V107-to-V108 preservation of candidate rows and prior migration history,
  and a fresh V1-to-V108 chain of105 migrations.

Actual TDD: old counts `[2,2,2,4,4,2]` versus expected `[1,1,1,2,2,1]`;
global old3 versus expected2. An independent index RED fails with no matching
index columns. The final small MySQL8.4 run is five tests, failures/errors/skips0.
Receipts are under the private acceptance root
`/Users/vc/.zhuoyu-delivery/acceptance/existing-project-usability-20261029`:
`statistics-red-quality-20184b25f9d0`,
`statistics-red-quality-index-b24e9402f7da`,
`statistics-green-quality-v108-011a97cb906b`.
All owned temporary databases/containers were removed.

## Required Next Gates

1. Obtain the pending explicit V108 formal-release answer; development and
   isolated verification are allowed, but no formal V108 DDL before approval.
2. Run MySQL8.0.39 as well as8.4, complete backend regression and immutable JAR,
   actual runtime OpenAPI/generated-contract checks and compatible rollback.
3. Use a bounded, owned scale fixture or a space-budgeted relevant-table clone
   to prove the covering plan and performance. The five small tests are not
   large-table performance acceptance. Avoid another full current-DB clone on
   this disk. Do not delete old backups or formal data to make space.
4. Verify formal migration/index ownership, sufficient disk, a fresh backup,
   exact process drain and zero active transactions before any DDL; preserve
   all NAS/MinIO, project mappings, user files, BIM/Windows/gateway states.
5. Confirm all16 business project file pages/actual supported workflows without
   JDBC-pool saturation, then resume the separate NAS reconciliation acceptance.
   Keep sample841 separate and do not admit the other19 NAS roots.

No all-project usability, employee write E2E, frontend/COS/Worker change or
GO_FOR_RELEASE is claimed by this WIP commit.
