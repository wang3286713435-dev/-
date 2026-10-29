# Existing Project Usability: V107 Release And Remaining Blocker

Date: 2026-10-29.
V107 narrow release: RELEASED after separately approved audited maintenance.
Whole existing-project usability goal: NOT_COMPLETE.

## Product And Verification

Product source `d9ed605f5b9074d1f3d29473ba445a231f15d989` retains the
user-adopted reconstructed V106 and reviewed V107 locator lifecycle patch.
It adds a narrow statistics fix: seven aggregate queries use membership EXISTS,
so multiple roles cannot multiply file counts or sizes. No permission is widened.
Two equal-sized real files still count separately. No frontend/DTO/BIM change.

- Full backend: 3,436 tests, failures/errors 0/0, 176 conditional skips.
- Statistics MySQL 8.0.39 and 8.4: five cases each, zero skips; valid RED showed
  2 files/200 bytes incorrectly returned as 4/400 before the fix.
- Shared contracts 67/67, typecheck, actual runtime generated-contract check pass.
- Exact V107 JAR plus guarded V106 fallback: seven isolated runtime groups pass.
- Actual PDF download saved its Chinese basename and .pdf extension; 525,110
  bytes and complete SHA-256 match the ledger. This is one sample, not all files.

## Formal Release

Private release root:
`/Users/vc/.zhuoyu-delivery/releases/nas-project-usability-v107-20261029-135200`.

JAR `staged/delivery-app-v107-d9ed605.jar`, SHA-256
`50a1fe17d3bdceb2b19a3ad2d8a63177dd79ae314b02cbff22db45c43c95d698`.
Managed/listener/actual JAR PID 37332. Flyway V107, 104 success, failed 0;
V107 checksum -1216902421, SQL SHA-256
`1c5b84148d9b8091cfc8acd4fffb359d9143cf0e0ccdea9db549c08d66b793ab`.
Five initial health probes pass. Normal Flyway is enabled; temporary maintenance
mode was ended. OpenAPI without servers remains
`45a6dc4cc0fe88853386d8eaa63996198fea91f45a20dcdfe5f398e904629888`.

The first formal ALTER reached its lock budget and produced one failed V107
history row. Availability was restored with the guarded compatibility JAR.
After separate user approval, a second failed-state backup was created. An
isolated real-lock-timeout fixture exercised the exact official repair API.
Formal 8080 was then stopped; active transactions and relevant metadata locks
were zero. Official repair removed only failed V107; all other history is byte
identical. The original frozen V107 SQL executed independently in 12.185 sec.
All 130,929 original binding rows and all original column values have identical
ordered SHA-256 before/after. No manual history UPDATE or business deletion.
The initial historical lock holder was not conclusively identified.

Two verified compressed database backups are retained in `backup/`, with
complete receipts in `evidence/database-backup.json` and
`evidence/failed-state-backup.json`. Full restore rehearsal was not claimed.
`scripts/rollback.sh` uses the guarded V106 compatibility JAR, not the old
unguarded V106 package. Normal rollback was rehearsed against V107 in isolation.

All eleven configuration file hashes and Boolean business/Worker switches are
unchanged. BIM jobs/attempts/artifactSets/READY/activeBindings remain 4/11/4/4/0;
node2 PAUSED; 18443/18444 processes unchanged. No NAS/MinIO content was changed by
release/maintenance. Existing automation is allowed to continue normally.
The protected shared main checkout and its unrelated dirty files were untouched.

## New Actual-Use Blocker, Not Hidden By Core Health

The formal browser shows corrected counts (for example project512: 9,281 rather
than 18,562). Rapid project switching nevertheless exposes an existing quality
overview query that exhausts JDBC connections. Its application class is
`AssetQualityRepository`, unchanged by V107. Formal read-only EXPLAIN shows it
driving scan tasks then candidates via `idx_asset_candidate_scan`; project504
alone has 2,728,261 historical candidate rows. The whole candidate table has
approximately 15.65 million rows and lacks a covering project/review/deleted/task
index. Slow quality reads caused connection timeouts and incomplete directory
loads; do not report all sixteen projects or all workflows as accepted.

Next narrow proposal: V108 performance indexes and membership-safe quality
queries, preserving records, count definitions, project fences and audit history.
Separate user authorization was requested for formal V108 release; development
and isolated performance verification may continue in the meantime. Do not add
an unverified index to V107 or edit its executed SQL/checksum.

The 16 business NAS projects remain the cohort. Preserve sample project841
separately. Do not admit the 19 other NAS roots. Source reconciliation still has
the previously documented missing/unbound/version evidence; V107 is not proof
that those files are repaired, and browsing or one PDF does not prove employee
uploads/move/restore or Collab/mobile E2E.
