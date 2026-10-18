# Collaboration Full File Manager M1 Candidate

Status: `GO_FOR_INTEGRATION / NOT_RELEASED`

## Scope

- Baseline: `main@40a933cd38c3014a7c49da8a910a7ae6d37ca155`
- Product candidate: `4795e35f`
- Migration: `V97__collaboration_file_manager_m1.sql`
- CFM-READ consumer baseline remains external and unchanged: `2224d2ce -> 3a7b1d1c -> 2cafb4fc`
- No formal 8080, formal database, formal MinIO, physical cleanup, or frontend release was performed.

## Ordered commits

1. `dcdbed28` - approved written design
2. `c5071935` - approved implementation plan
3. `09e1ec9c` - V97 internal-role permission baseline
4. `4795e35f` - shared contracts, Collab facade, DataHub adapters, tests, OpenAPI, and isolation gates

## Shared contract

All commands live below `/api/collaboration/projects/{projectId}/files-v2` and use the existing Collab workspace session plus opaque handles. Seventeen frozen operations cover:

- create, rename, move, and trash directories;
- rename, move, copy, and trash objectified files;
- paged trash query and restore;
- resumable upload prepare, part upload, session read, finalize, conflict decision, pause/resume/cancel;
- project change cursor polling.

The shared DTOs expose only opaque identities, checked `rowVersion` values, upload state, and stable error codes. They do not expose NAS paths, bucket names, object keys, storage URIs, or database row identifiers.

Stable M1 errors include `FILE_ACTION_FORBIDDEN`, `FILE_TARGET_NAME_CONFLICT`, `FILE_DIRECTORY_CYCLE`, `FILE_REVISION_CONFLICT`, `FILE_CONCURRENT_MODIFICATION`, `FILE_IDEMPOTENCY_CONFLICT`, upload-session/part errors, `FILE_SCAN_REJECTED`, and `FILE_TRASH_ENTRY_NOT_FOUND`.

## Authorization and persistence

- Every request rechecks the DataHub account, project access, Collab membership, exact `FILE:*:PROJECT` action, and resource project binding.
- Commands are restricted to `INTERNAL` project members. Observer and external membership remain fail-closed.
- V97 adds the eight M1 actions only to active internal system-role templates: project owner, discipline lead, participant, reviewer, document controller, and BIM lead.
- V97 grants no M1 action to observer, external participant, legacy internal, disabled, or custom roles; it does not widen core roles or project assignments.
- Existing `data_nas_directory_records`, `data_nas_quarantine_records`, and `data_nas_operation_records` receive optimistic versions and command idempotency support. No file, directory, upload, or object ledger is duplicated.

## Verification

- Full backend clean package: 3,026 tests; 2,895 passed; 131 environment-skipped; 0 failures; 0 errors.
- MySQL 8.4: fresh V1 to V97 and V96 to V97, 5 focused tests, 0 skipped/failures/errors. The test schemas use the platform `utf8mb4_unicode_ci` collation.
- V97 permission fixture: 48 exact grants, 0 observer/external/legacy grants, custom-role permission preserved, no unrelated core-role or project-assignment widening.
- Platform contracts: 62/62, TypeScript typecheck passed, generated contract matched live 18184 OpenAPI.
- 18184 real HTTP gate: 10/10. It covered idempotent directory creation, conflicting idempotency, optimistic rename/move, resumable upload and scanning, objectified copy with a new opaque identity, trash/restore, change cursor, and cross-project workspace rejection.
- Candidate OpenAPI SHA-256: `febb9317b14f6124019893c3edfe6b6582ed52dab71fda73d9938b80e50ff9c2`.
- Candidate JAR SHA-256: `d1172e0d5b2e8e16d1f7c3fca48e154035a0160038c958b54ede0dc6d660b4ce`.
- V97 SQL SHA-256: `324ee2fc6da639d63898d0fdf9b065af6aafe8fa259cb59bbd60b51cc15f4a77`.

## Formal boundary

The live formal service remained on PID 2679, the V96 share JAR, health `UP`, Flyway V96 with zero failed migrations, and public DataHub/Collab HTTP 200 throughout this work. V97 was not applied formally.

Autopilot remained `RUNNING` with zero active objectification jobs. The existing formal ClamAV container was read-only observed as `running/unhealthy`; this was not caused or changed by M1, but it is a mandatory formal-release blocker for the resumable upload path.

Isolation services, temporary databases, credentials, and port 18184 are removed after evidence capture.

## Deferred M2

Ordinary-file revision switching, background directory copy, batch commands, ZIP generation, and physical recycle-bin cleanup remain out of scope. No placeholder route or mock marks those features complete.
