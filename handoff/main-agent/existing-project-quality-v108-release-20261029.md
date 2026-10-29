# V108 Release And Remaining Existing-Project Read Blockers

V108 status: RELEASED_CORE_GATES_PASS.
User's complete16-project usability goal: NOT_COMPLETE.

## Frozen Production

- Product source: `c3745a5e84afd7ed432fa38d76a214b984f2016a`.
- Product commits: `2258f5b` then `c3745a5`, based on formal V107 `d9ed605`.
- Independent branch: `codex/existing-project-quality-v108-20261029`.
- Managed/listener/actual JAR PID:61865.
- Label: `com.zhuoyu.datahub.backend.v108.quality.c3745a5.20261029`.
- JAR: `/Users/vc/.zhuoyu-delivery/releases/existing-project-quality-v108-20261029-153328/staged/delivery-app-v108-c3745a5.jar`.
- JAR SHA256: `37f380f3b487e4c277617873be58c865c77d2a32fbf7d9323cc37f0a0918e8a1`.
- Flyway: V108,105 successful,0 failed; normal validation enabled.
- V108 checksum:-724966904.
- V108 SQL SHA256: `a359da611542de155fcdd21b491754be2adb96c6a36c7df0ad247f8e0b893933`.
- Official Flyway execution65.343s; migration plus preservation checks69.537s.
- Candidate-history table count/minId/maxId unchanged: `24556210:1:24561583`.
  Original columns/indexes and all prior Flyway history unchanged. These are
  scan-history rows, NOT damaged-file counts.
- Five consecutive health checks UP. Canonical OpenAPI excluding servers:
  `45a6dc4cc0fe88853386d8eaa63996198fea91f45a20dcdfe5f398e904629888`.
- Eleven private configuration fingerprints and all Boolean flags unchanged.
- BIM jobs/attempts/artifactSets/READY/activeBindings:4/11/4/4/0; node2 PAUSED.
- Existing18443/18444 process identities unchanged; no Windows/BIM action.
- Protected shared dirty main was not modified, built, reset or cleaned.

## Completed Gates

- Full backend3442 tests, failures0,errors0,conditional skips182.
- Real MySQL8.0.39 and8.4:5 tests each,0 skips, fresh V1→V108 and V107→V108.
- Synthetic compact query-equivalent26M scan rows: scoped/global counts
  8.226s/7.020s;6M rows: counts1.466s/1.342s, risk queries0.843s/1.145s.
  All accepted plans are index-covered; fixture rows/prior history preserved.
  These are synthetic scale gates, not a complete formal-data clone.
- Actual18184:9 groups passed, including login, role dedupe, filters,
  cross-project/revocation denial, generated contract checks and normal-Flyway
  V107 fallback against the upgraded V108 schema. Resources/credentials cleaned.
- Contracts67/67 plus typecheck; DataHub126/126 plus typecheck/build.
  Frontend dependencies were installed offline using the unchanged lockfile.
- Production artifact comparison: only AssetQualityRepository.class and the
  new V108 SQL differ from V107; all other logical entries/libraries identical.
- Release tool negative gates4/4; exact standalone migration tool rehearsed
  against owned MySQL8.4 from V107 to V108, old fixture row/history unchanged.

## Backup And Rollback

Release root:
`/Users/vc/.zhuoyu-delivery/releases/existing-project-quality-v108-20261029-153328`.

- Database: `backup/delivery_platform_v107_before_v108.sql.gz`.
- Backup bytes2248304373; SHA256:
  `111f5d90dd9735ae7a46354c21dcbf935e964558fdd91322a0c6de57119ab513`.
- Consistent transaction, dump exit0, complete gzip/marker verified. No complete
  backup restore rehearsal is claimed.
- Old JAR/LaunchAgent and private configuration copies are in `backup/`.
- Executable rollback: `scripts/rollback.sh`; restores V107 application while
  retaining additive V108 schema, normally with Flyway enabled. A failed-DDL
  availability fallback would be explicitly marked temporary maintenance and
  require separate repair approval; no repair capability exists in this batch.
- Main evidence: `evidence/migration.json`, `post-release.json`,
  `drained-before-migration.json`, `flyway-v108.log`, `database-backup.json`.

## Remaining Failures: Do Not Claim All Projects Accepted

1. Read-only profiling with the exact formal V108 repository found C塔
   latestEventAt6.824s; 国交 latestEventAt exceeded the15s diagnostic bound.
   The exact V107 repository also exceeded15s for 国交 on the same database,
   confirming a pre-existing independent event-time query blocker. Other V108
   国交 candidate/risk counts were52ms/191ms. The event table has only separate
   project and created_at indexes, not a project/time covering index.
   A separate V109 narrow index/query release question is pending.
2. Browser file-page captures are PARTIAL, not complete acceptance. Several
   directory-tree requests displayed a load-failed toast while the direct
   file/folder list remained usable. Early root counts can be partial and must
   not be treated as final tree counts. Source inspection found per-directory
   repeated pathMappingRepository.list calls from safeCatalogDirectoryPath;
   a bounded request-local snapshot fix still requires TDD/runtime acceptance.
3. Project switching retained another project's lastFileId3861 in the query.
   Resetting the current view cleared it without changing NAS data. Preserve
   this as a separate frontend defect; do not weaken cross-project guards.

Keep the16 NAS business projects503–508/511–520 as scope; sample841 remains
separate, and the other19 NAS roots are not admitted. No NAS/MinIO content was
changed by this release. Existing automatic objectification/patrol activity was
not disabled or relabeled as manual repair. Full source/path reconciliation,
all-file availability and real write/preview/download workflows remain to be
accepted after these read-path blockers are closed.
