# Existing 16 NAS Projects And V107 Locator Candidate

Date: 2026-10-28.
Verdict: ISOLATED_V107_AND_COMPATIBILITY_PASS / NOT_RELEASED.
Whole-cohort verdict: BROWSING_AND_OBJECT_READ_CHECKED / SOURCE_RECONCILIATION_NOT_COMPLETE.

## Source And Scope

Released V106 query-hotfix source `ce98ac2ea18ad58f7d69604f8027099012567943`
is the base. It is the user-adopted reconstructed V106 source, not a claim that
original historical Git ancestry was recovered. The protected shared checkout
remains at `091b03d7` with its unrelated dirty files; it was not used for building.

This independent branch contains `f75403b` (exact replay of locator fix
`03b83f69`) followed by `039a7ab989195d7d82e5faff69f0232ad4be45aa`
(scale/metadata-lock evidence harness). Only the locator lifecycle change is
new production behavior; the released query optimization is retained.
No V108+, V137, frontend, DTO, client or Worker change is included.

The 16 existing project IDs are 503--508 and 511--520. The 19 other physical
roots remain unmapped and untouched for subsequent new-project acceptance.

## Current Formal Read-Only Evidence

Evidence root: `/Users/vc/.zhuoyu-delivery/acceptance/existing-16-projects-20261028`.
The Chinese report in that private directory is the per-project inventory.

- Formal PID/managed PID/listener PID: 11700; health UP; Flyway V106,
  103 success/0 failed. Formal JAR SHA-256:
  `33821e8b9ad62c89e68a0fd3fae220638503886b875912606df0f146d2984477`.
- Eleven private configuration fingerprints and all released Boolean switches
  match the V106 release manifest. Autopilot RUNNING/NO_EXECUTABLE_CANDIDATE
  is not proof that the backlog has been objectified. Visible binding/statistics
  queries at the final process-list check: zero.
- BIM jobs/attempts/artifactSets/READY/activeBindings: 4/11/4/4/0.
- Actual SMB mount, 35 top-level project roots; 16 complete/stable recursive
  metadata passes, no IO error. MinIO live HTTP 200; existing ClamAV healthy,
  not newly qualified for the initialization pipeline.
- 95,971 stored references: complete MinIO metadata inventory, zero missing,
  different or unverified. Forty-eight HEAD/Range and 32 complete small-body
  NAS/object/checksum probes pass. These are references, not unique objects;
  full-body checks do not cover all stored files.
- All 16 formal administrator file pages load; one PDF actually renders.
  Ordinary employee writes and all-client full functional acceptance were not run.

## Open Issues, Not Flattened Into A Problem Count

Project 512 has nine failed patrols in seven days with the old locator-token
unique-key error; last success is in August. The V107 migration addresses that
ownership defect, not NAS corruption.

Current metadata classification finds 8,108 nonempty supported-type paths
without an active binding, mostly identity/content-governance candidates.
Project 517 contributes 5,684 and project 515 contributes 1,142. V107 alone
does not prove or apply these relocations. Never merge by name or size alone.
There are also 55,260 paths outside the old extension policy (including photos,
point clouds and video as well as auxiliary files), and ten empty files.

Of 6,005 ledger paths not observed, 5,829 are already missing-confirmed,
168 missing-pending, and eight incorrectly still ACTIVE, all in project 512.
Seven of those eight have no same-name/size candidate; the remaining ZIP has
no trusted historical full-checksum baseline. No rebind/delete was performed.
There are 881 active files without a fixed revision and 20 current NAS versus
stored-version size differences. Retained immutable historical objects do not
establish current NAS availability. The UI total is twice the active file count;
keep the statistics defect separate from the locator patch.

Five Collab spaces are ACTIVE. Eleven use existing lazy entry initialization;
their first real entry was not exercised. Do not infer unusability from absent
space rows, nor declare all 16 complete without that functional verification.

## Candidate And Compatibility Artifacts

Product build source: `039a7ab989195d7d82e5faff69f0232ad4be45aa`.
V107 SQL SHA-256:
`1c5b84148d9b8091cfc8acd4fffb359d9143cf0e0ccdea9db549c08d66b793ab`.
JAR: `delivery-app-v107-039a7ab.jar` in the private evidence root, mode 0400;
SHA-256 `9466de395446229fbe94422cacd4eb595db3c9794323ae5136211c9f6be6d171`.

Fallback branch: `codex/nas-v107-rollback-compat-20261028`, source
`432c3d29526b5bb2861eaf30d85c3de15436cc30`. It retains V106 production
migration resources and the five retired-binding guards. V107 SQL is test-only,
not packaged. JAR `delivery-app-v106-compat-432c3d2.jar`, mode 0400;
SHA-256 `2868e25018d2606acc32093b97cbe35508468d65a76f89d7f90db7c9b268da50`.
The unguarded previous formal JAR is not an accepted post-V107 fallback.

Archive-container hashes initially differed because nested project JARs were
rebuilt. The final comparison recursively inspects their actual entries.
Only the source-binding service and its two nested record debug tables differ
from formal code; `javap -p -c` proves unchanged nested-record instructions.
All other logical application entries/third-party libraries are identical.
Candidate versus compatibility contents differ only by the production V107 SQL.

## Executed Gates

- Exact clean package: 3,431 total/0 failures/0 errors/171 conditional skips;
  fallback 3,430/0/0/170. XML parsed and module-qualified reports archived
  before selected reruns. Conditional skips are not claimed as live-service tests.
- Shared contracts 67/67 and typecheck pass.
- MySQL 8.0.39 and 8.4.10: eight cases each, zero skips. Fallback: seven each,
  zero skips, using V107 only from test resources.
- De-identified 2026-10-23 formal-shaped snapshot: 130,926 bindings,
  SHA `95c0af2f1af8f2e0446ec8a529594f8e97df1703b29e1f1be30791248af2f7c4`.
  The final formal admission check has 130,929 bindings, 5,936 non-deleted
  retired bindings, and zero groups conflicting with the proposed current key.
  This is not a full current-database restore rehearsal.
- Every original binding column has identical SHA-256 before/after the scale
  ALTER on each engine; all earlier migration checksums remain unchanged.
  Expected held-metadata-lock failures occur in 17,685/17,006 ms. After releasing
  the disposable test locks and repairing only those test schemas, migration
  takes 2,520/3,835 ms; repeat execution migrates zero. No formal repair ran.
- Actual 18184 runtime: seven groups pass. Fresh V1--V107 executes exactly 104
  packaged migrations. The guarded V106 fallback then starts on that V107
  database with normal Flyway enabled, no history change or schema downgrade.
  Both runtimes preserve anonymous denial and the same generated contracts.
- Canonical candidate OpenAPI SHA:
  `de790cacdca31604f64ebe5ebdea0e0c60cda0365c6c4ae75ae015aecefd23c7`.
  Formal and candidate both have 549 paths and are identical except `servers`;
  hash without `servers` is
  `45a6dc4cc0fe88853386d8eaa63996198fea91f45a20dcdfe5f398e904629888`.

Runtime receipt: `v107-locator-runtime-49e2ccd5995f0caa0053/result.json`.
Reusable private runner: `check-v107-locator-runtime.mjs` with explicit source,
candidate/fallback JAR hashes and evidence directory. SQL runner:
`scripts/dev/check-nas-source-locator-isolated.sh`, optional pinned de-identified
snapshot arguments. Only local Unix Docker, immutable existing images and
owned random-loopback resources are permitted.

## Cleanup And Formal Release Boundary

All candidate processes stopped, 18184 released, owned MySQL schemas/containers
and temporary credentials removed. Formal 8080 identity remains unchanged.
No project was admitted, no formal file/source binding/permission/queue was
manually changed, and no NAS or object content was written. Ordinary controlled
preview/download tickets and audit records may be created; existing automation
continues, so this is not a claim of globally zero database writes.

A future V107 release still needs explicit authorization, fresh production
admission checks, enough free space, a fresh database/JAR/config backup, and
an executable process-identity/port-release/compatible-fallback rollback bundle.
Do not substitute this candidate report for that release record. Do not deploy
V137, initialize all projects, bypass full-file safety qualification, or alter
BIM/Windows/Gateway execution as part of the locator fix. Existing 16 projects
remain the priority; the other 19 are reserved for later project-creation tests.
