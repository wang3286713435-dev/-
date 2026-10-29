# Existing-project read paths: V109 candidate

Decision: **GO_FOR_FORMAL_RELEASE_REVIEW / NOT_RELEASED**.
The goal of making all sixteen existing business projects usable is **not complete**.
V109 formal migration and application switching require the separate approval requested from the user.

## Scope and provenance

- Continue the user-approved, reconstructed V106 maintenance source; do not describe it as recovery of the original complete V106 Git history.
- Formal baseline: V108 product `c3745a5e84afd7ed432fa38d76a214b984f2016a`, archival HEAD `cdbe52e8c1e42b04c03c75008b7219160acdbdf8`.
- Independent branch: `codex/existing-project-read-paths-v109-20261029`.
- Worktree: `/Users/vc/.codex/worktrees/existing-project-usability-20261029/数字化交付平台`.
- Product sequence: `7cca799102e73e47a5d5c9f2f7bb592a6494bc7f` then `1d8d290dc67d1b9e0ac6edfd3252c48794309ae2`.
- Protected shared main remains at `091b03d7b704b782f3937c444f0a3727d3c2b2e6`; unrelated test-agent reports and untracked files were not modified.
- No frontend, Collab, miniapp, BIM worker, project admission, NAS/MinIO content or objectification-queue changes.

## Reproduced causes and changes

1. Catalog directory row mapping repeatedly queried project mappings while holding its outer JDBC connection. Four rows caused seven mapping reads; the RED unit test reproduced this. The fix loads one immutable request-local mapping snapshot after project authorization, before reading directory rows. No cross-request cache is introduced. Longest-root matching, relative paths, empty directories and the next request's current mapping are preserved.
2. The quality overview's latest-event query scanned project event history. Read-only profiling of the formal V108 and prior V107 classes both timed out at 15 seconds for project 506; this was not introduced by V108.
3. V109 adds one nonunique covering index to `data_asset_events(project_id,created_at,operator_id)` and seeks one latest timestamp per distinct authorized project. Global owned/unmatched-event and source-filter semantics are preserved. Timestamps, not maximum IDs, determine recency. The full index prefix in the correlated ORDER BY prevents a MySQL filesort.

Only two production Java source files and one new SQL file change. Five nested Catalog class files have shifted debug metadata; their complete `javap -p -c -s -constants` disassembly is identical. All other application entries and dependencies are byte-identical to V108.

## Frozen artifacts

- Product source: `1d8d290dc67d1b9e0ac6edfd3252c48794309ae2`.
- Candidate JAR: `/Users/vc/.zhuoyu-delivery/acceptance/existing-project-read-paths-v109-20261029/delivery-app-v109-1d8d290.jar`.
- JAR SHA-256: `809584ae515f61b0b5349ffd655c5cf87ee93895796c1ca00bdd871507909630`.
- SQL: `V109__asset_event_project_time_lookup_index.sql`.
- SQL SHA-256: `61a685e10b83fe6093f3a3f14087c5322ec1882e053e7c962b29878cb09e8b2d`.
- Runtime OpenAPI canonical SHA-256: `de790cacdca31604f64ebe5ebdea0e0c60cda0365c6c4ae75ae015aecefd23c7`, identical to the V108 isolated runtime at the same address.
- No DTO or route changes; no consumer backport is required.

## Verification

- Full backend clean package: **3451 tests, 0 failures, 0 errors, 187 conditional infrastructure skips**. These skips are not represented as real infrastructure passes.
- Dedicated owned MySQL 8.0.39 and 8.4: four migration/query tests each, zero skips. Fresh V1 through V109 applies 106 historical migrations; V108 through V109 applies exactly one. Original event rows, columns, prior indexes and all prior Flyway history are unchanged. Repeat migrate executes zero changes.
- Ninety actor/project/source combinations match the old query exactly, including duplicate roles, revoked roles, unauthorized projects, no events, owned unmatched events and source-prefix filtering. Out-of-order event IDs do not change the latest timestamp.
- Synthetic query-equivalent compact scale fixture, **not a formal clone**: 6,000,000 events, 5,700,000 in one project. The formal read-only project count used for comparison was 5,258,398 for project 506.
- MySQL 8.4.10: old query timed out at 3033 ms; new scoped/global/source-filtered reads 18/11/6 ms; index migration 7457 ms.
- MySQL 8.0.39: old query timed out at 3021 ms; new scoped/global/source-filtered reads 28/11/9 ms; index migration 9394 ms.
- Both scale runs retain the same all-row digest `314950bdfdd4c979e4acf8461be532d470fa0972999f3e970dc6d43abb2e7827` and prior migration history. The intermediate 1200 ms global-query failure was retained; the full-prefix ordering fix removes that filesort without relaxing the 1000 ms gate.
- Platform contracts **67/67** and typecheck; DataHub **126/126**, typecheck and production build all pass. No static artifact was deployed.
- Actual 18184 runtime: **11 gate groups pass**. Real employee login, scoped/global quality, source filters, current membership revocation, cross-project denial, generated contracts and anonymous denial pass.
- Directory HTTP fixture: 5000 file-backed directory paths plus one empty directory; maximum Hikari pool size **1**; eight simultaneous authorized requests all return 5001 directory rows. Durations 168–570 ms; the initial request is 94 ms. No nested connection borrow or SQL timeout is logged. Physical parent paths are not returned; directory/file/event row fingerprints are unchanged by reads.
- Normal V108 application fallback starts against the V109 schema with Flyway enabled, unchanged migration history, unchanged OpenAPI and unchanged anonymous denial. No database downgrade is needed.
- Two early HTTP runs stopped during fixture seeding; the diagnostic repeat reported missing required `storage_uri`. They remain in evidence as failures. The corrected fixture then completed all eleven groups; no product change or weakened schema constraint was used to bypass the fixture error.

## Evidence and reproduction

Private evidence root:
`/Users/vc/.zhuoyu-delivery/acceptance/existing-project-read-paths-v109-20261029`.

- `v109-full-test-summary.json`, `full-clean-package.log`, `clean-source-package.log`.
- `v109-1d8d290-full-backend-reports.tar.gz`, SHA-256 `5d315901c8e424e6f3ce90ec0edb08f292b6e7933be0db4c2edfd2417f3ffc8f`.
- `v109-artifact-comparison.json`, `compare-v109-artifacts.py`.
- `client-regression.json`, `contracts-*.log`, `datahub-*.log`.
- `v109-read-paths-runtime-328bb4edc6f57a651975/result.json`, `directory-concurrency.json`, `runtime-openapi.json`, `generated-contracts.log`, sanitized `candidate.log`.
- Runtime reproducer: `check-v109-read-paths-runtime.mjs`; requires a clean product source HEAD, exact JAR/SHA, owned pinned MySQL 8.4, and unused 18184. Generates temporary bcrypt credentials and private properties, disables all storage/worker integrations, and removes only its labelled container, listener and private credentials on completion.
- MySQL reproducer: `/Users/vc/.zhuoyu-delivery/acceptance/existing-project-usability-20261029/check-statistics-isolated.mjs`.
- Actual scale receipts under the latter directory: `statistics-green-event-scale-6m-seek-prefix-9514a456cf58` and `statistics-green-event-scale-6m-mysql8039-46acd00aa803`.
- Current-source MySQL 8.4 receipt: `statistics-green-event-current-final-mysql84-07c8be588e8d`; MySQL 8.0.39 receipt: `statistics-green-event-final-mysql8039-43b6c633cd44`.
- `capture-formal-readonly.mjs`, `formal-resume-before-runtime.json`, `formal-after-runtime.json`, `formal-readonly-comparison.json`.

All owned MySQL containers, 18184 listeners and temporary credentials used by these gates have been removed. Pre-existing unrelated containers were preserved.

## Formal read-only comparison

- Managed/listener PID **61865**, exact V108 JAR SHA `37f380f3b487e4c277617873be58c865c77d2a32fbf7d9323cc37f0a0918e8a1`, health UP.
- Flyway **V108 / 105 success / 0 failed**; normal migration validation remains enabled.
- Runtime command, live plist, eleven config references/fingerprints, Boolean configuration, prior Flyway history, project/mapping fingerprints and gateway/CRL listener identities are unchanged.
- BIM jobs/attempts/artifact sets/READY/active bindings: **4/11/4/4/0**, unchanged. Node state remains PAUSED; no model execution or storage write occurred.
- Autopilot RUNNING; ClamAV healthy; MinIO live HTTP 200; all sixteen existing NAS mapping roots readable and not symbolic links. Root availability is not represented as proof that all NAS file content is aligned.

## Required formal-release gate and remaining work

V109 is not formally released. After explicit approval, recheck the exact V108 baseline and migration-number availability; validate disk headroom and a fresh readable full backup; preserve the old JAR, LaunchAgent and all private configuration. Drain the old PID, listener and health endpoint, and require zero conflicting transactions/metadata readers before executing the original V109 SQL with official Flyway. The SQL itself limits metadata-lock wait to 15 seconds and only appends the index.

Only after Flyway V109/failed=0 may the exact candidate JAR start. Require managed PID=listener PID=actual JAR path/SHA, unchanged configuration/BIM scope, normal Flyway and core smoke. Rollback restores V108 application/configuration and retains the additional index. Any failed migration record requires a separate, audited maintenance decision; do not silently repair history or hand-mark success.

Then resume real browser and file-workflow acceptance for projects 503–508 and 511–520, including complete directory trees, download, preview and controlled upload/move/restore/version operations. Refresh the prior complete NAS comparison and close the existing-project source-governance gaps. Partial UI captures, nonzero counts, API tests and health do not establish that all sixteen projects are usable. Preserve sample project 841 separately and do not admit the nineteen currently unmapped NAS project roots.
