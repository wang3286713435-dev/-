# Existing Project Quality Query: V108 Work In Progress

Historical development snapshot. V108 was subsequently formally released;
see `existing-project-quality-v108-release-20261029.md` for current evidence
and remaining blockers. Do not use this WIP's pre-release state as current.

Status: TDD_AND_SCALE_PASS / FINAL_BUILD_AND_RUNTIME_GATES_PENDING / NOT_RELEASED.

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
historical candidate records. An indexed exact count found24,547,919 historical
rows in total (the earlier information_schema estimate15.65M was not exact).
These are historical scan records, not a count of damaged/unusable files.
Do not multiply them again by the employee's project-role count.

## Current Narrow Changes

- AssetQualityRepository replaces role joins with membership EXISTS in file,
  candidate/task, event and risk-project reads. It preserves the existing count
  definition, project/source filters and ownership of unassigned global tasks.
- Candidate counting starts from distinct authorized projects and explicitly
  uses the covering index. Global unmatched/creator-owned records are counted
  in a disjoint UNION ALL branch in the same statement. Risk aggregation pushes
  the selected project filter into all subqueries and uses the covering index.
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
All completed runs removed their own temporary databases/containers.

## Actual Scale Gates

The guarded scale test uses a synthetic query-equivalent compact schema, not a
formal full-schema/data clone. It preserves query columns, existing index paths,
task foreign key, and7500 task identities; unrelated file payload is omitted.
The separate small integration suite executes the complete real migration chain
and checks every original fixture column. Do not conflate the two evidence types.

- MySQL8.0.39,26,000,000 rows /24,700,000 matching PENDING rows: old query exceeded
  its3s bound; index59.567s; scoped count8.226s; global count7.020s. Original-row
  ordered SHA and previous Flyway history unchanged. This run covers the two
  count methods, not the subsequently added risk-query scale assertions.
- MySQL8.0.39,6,000,000 rows /5,700,000 matching rows (greater than the largest
  formal project's5,292,512 total historical rows): scoped/global counts
  1.466s/1.342s; scoped/global risk queries0.843s/1.145s. All four plans use the
  covering index and all rows/history checks pass; index15.213s.
- Scale REDs independently caught MySQL selecting the old project index for
  both the count and risk query. The explicit index selection is covered by
  actual EXPLAIN JSON assertions, not merely index-existence assertions.

Evidence directories: `statistics-scale-smoke-5293b27b429d` (count plan RED),
`statistics-scale-26m-c1879088fc6d` (26M count PASS),
`statistics-scale-risk-1m-86bbed406e1a` (risk plan RED),
`statistics-scale-risk-6m-937f8413ef5a` (four-query PASS).

## Required Next Gates

1. Obtain the pending explicit V108 formal-release answer; development and
   isolated verification are allowed, but no formal V108 DDL before approval.
2. Run MySQL8.0.39 as well as8.4, complete backend regression and immutable JAR,
   actual runtime OpenAPI/generated-contract checks and compatible rollback.
3. Preserve the completed scale receipts and their compact-fixture limitation.
   Do not delete old backups or formal data to make space for more clones.
4. Verify formal migration/index ownership, sufficient disk, a fresh backup,
   exact process drain and zero active transactions before any DDL; preserve
   all NAS/MinIO, project mappings, user files, BIM/Windows/gateway states.
5. Confirm all16 business project file pages/actual supported workflows without
   JDBC-pool saturation, then resume the separate NAS reconciliation acceptance.
   Keep sample841 separate and do not admit the other19 NAS roots.

No all-project usability, employee write E2E, frontend/COS/Worker change or
GO_FOR_RELEASE is claimed by this WIP commit.
