# DataHub Unified Workspace Readiness

Status: READ_ONLY_DISCOVERY_COMPLETE / PRODUCT_POSITIONING_CORRECTED / NOT_RELEASED.

## Scope and Runtime

The user corrected the earlier native-workspace interpretation. DataHub is the
company-level, permission-filtered project platform. Collab is the single-project
work area for files, versions, conversations and other project operations. Do not
duplicate these workspaces in DataHub. Reuse the backend and preserve the
controlled project entry into Collab. Defer miniapp UI changes.
Original project scope remains 503–508 and 511–520; do not admit the other 19 NAS
roots or start BIM execution as a side effect.

Owned clean maintenance source before these documents:
`2bd16b913a96fdae9a5badfb95de0804bcf6cc0e`.
Product frontend source: `e8b7064f483e36258b32c2a1e3c0e77dbb1a4d5f`.
Protected shared checkout `/Users/vc/Documents/数字化交付平台` was not modified.

At 2026-10-30T04:12:23.609Z:

- 8080 listener PID 65806, actual V109 JAR, health UP.
- JAR `/Users/vc/.zhuoyu-delivery/releases/existing-project-read-paths-v109-20261030-005421/staged/delivery-app-v109-1d8d290.jar`.
- SHA-256 `809584ae515f61b0b5349ffd655c5cf87ee93895796c1ca00bdd871507909630`.
- Flyway V109, 106 successful records, zero failed records.
- BIM jobs/attempts/artifactSets/READY/activeBindings = 4/11/4/4/0.
- Formal MinIO readiness at NAS endpoint returned HTTP 200; this is not byte validation.

Private evidence:
`/Users/vc/.zhuoyu-delivery/acceptance/datahub-unified-workspace-20261030/`.
`formal-project-audit.json` contains bounded read-only SQL results and runtime
fingerprints. `runtime-openapi.json` is from the actual formal JAR.

## Project Preparation

All 16 projects have exactly one enabled NAS mapping, one active directory root,
four active authoritative company employees and active project administrators.

Existing ACTIVE Collab spaces with roles/discussion:
503, 504, 505, 506, 508, 520.

Not yet materialized:
507, 511, 512, 513, 514, 515, 516, 517, 518, 519.

The existing application initializes missing spaces lazily on entry. Missing rows
are a preparation gap, not proof that the entry flow is broken. This audit did not
create spaces, tickets, sessions, members or discussions. Use the transactional
`ProjectSpaceInitializationService` rather than direct INSERTs when executing
the authorized preparation workflow.

DataHub currently exposes message inbox/unread aggregation and launch tickets.
`CollaborationMessagingService` has context-based read/write application methods,
but their existence is not a reason to build a second DataHub chat client. The
previous proposal for native discussion/member facades and UI is withdrawn.
Project visibility, project management and individual resource actions are
separate authorization decisions. All surfaces must enforce them server-side.

## NAS and Object Boundaries

The existing read-only root script completed all 16 recursive metadata traversals
in 207.244 seconds: 154,631 regular files, no traversal errors, stable root
metadata for each traversal. Evidence: `nas-16-metadata.json`.

This was not an atomic filesystem snapshot or full-content hash pass. The
simultaneous shared ledger has 97,290 nondeleted files, 97,063 with an active
OBJECT_STORED version row, 5,990 SOURCE_MISSING_CONFIRMED rows and 227 null current
revision references. Counts use different inclusion/identity rules and must not
be subtracted to assert an exact number of unregistered files. Existing object
rows are not proof of current physical bytes. No missing-source retirement or
object deletion was performed.

Autopilot RUNNING with NO_EXECUTABLE_CANDIDATE is a scheduler fact, not proof of
coverage. The read-only audit issued no formal business writes, NAS writes,
MinIO writes, configuration updates or process restarts.

## Candidate Integration Constraints

Independent NAS source:
`/Users/vc/.codex/worktrees/nas-authoritative-v106-20261020/数字化交付平台`,
HEAD `cdc81ab5b6eb05d2c678ecb62dac4421f5633f15`, maximum candidate migration V137.

- Its V107 SQL is byte-identical to formal V107.
- Its unexecuted V108 run ledger conflicts with formal V108 quality index.
- Its unexecuted V109 root-admission ledger conflicts with formal V109 event index.
- Never deploy the independent JAR wholesale over V109 or change applied SQL.
- Whole-file scanner qualification, final materialization/manifest/CAS,
  complete coordination, soak and release gates remain open in that candidate.

The maintained Collab source is also missing the full already-deployed V105
Shared Viewer frontend. An independent Collab task identified the same boundary.
Do not publish a Collab rebuild from this source until the exact formal frontend
delta is recovered. DataHub-native work must preserve the V109 navigation fixes
and must not overwrite `collaboration-frontend/**`.

## Approved Backup Cleanup

Only the exact six newly approved intermediate SQL backups were deleted, totaling
8,774,422,995 bytes (8.171818 GiB). Audit:
`/Users/vc/Documents/Codex/2026-10-28/wo-xu/outputs/已批准六份中间备份清理审计-20261030.json`.
The operation preserved selected recent recovery points and verified unchanged
formal PID/JAR/health. Current APFS available capacity was approximately 28 GiB
when checked; deleted file sizes are not claimed as measured free-space growth.

## Next Boundary

Read the corrected positioning document:
`docs/superpowers/specs/2026-10-30-datahub-unified-project-workspace-design.md`.
The first increment proposed in `ceb8462` for DataHub-native discussion/member
facades/UI was not approved and must not be implemented. The user asked to first
understand the two platforms' different roles, not to start a replacement UI.
Next scope should prioritize existing-project readiness, per-employee project
visibility/management and the correctly bound Collab project entry. Preserve
shared business ownership, compatibility and current-release rollback.

This receipt is not an implementation or release authorization for unrelated
NAS/BIM/Collab candidates. No new product code, migration or formal deployment
was performed in this discovery batch.
