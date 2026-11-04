# NAS Intake / Cleanup Release Readiness

Status: PREPARATION_CHECKLIST_ONLY / NO_FORMAL_RELEASE_AUTHORIZATION / NOT_RELEASED.

Subsequent isolated progress is recorded in `nas-intake-cleanup-preflight-supplement-20261104.md`: tiny V114-data -> V115 and same-JAR six-file intake/24 GETs passed and stopped safely. They do not close full-app type debt, formal backup/rollback, full-clone V115, or continuous-sync boundaries. New intake object rows still have NULL physical-version IDs; no formal deletion eligibility is inferred.

This document packages the reviewed source/artifact/evidence references and the remaining release/rollback requirements. It is not an executable release grant, a completed formal backup, an approved deletion list or a claim that all project contents are healthy. No new release/backup/rollback command was executed for this preparation.

## Scope To Freeze Before Approval

1. Identify the final clean union commit and immutable backend product `61e1327` / JAR `d16f1ecb4e972620e526a7d08d3ef31435a21c61ea7d0b54b420fb7030be85ec`. Preserve the eleven exact core paths from `d3ecc2a00e4e5c3d4b29ba9461c3ae420e403ed8`; no old migration rewrite or unrelated BIM/Worker/M2 feature may be introduced.
2. The formal baseline observed on 2026-11-04 is V109 / PID39371 / JAR `b350cc3422a399f6fdee8c51c0d933165dc9e77838517a1dee379669aa873b70`. Re-read its managed/listener/argv/hash/health/schema/config identity immediately before any authorized operation; this dated observation is not a release lock.
3. Candidate migrations must run in order V109 -> V110 -> V111 -> V112 -> V113 -> real V114 -> V115, using the frozen migration SHA-list `764c777a69cb39436b5871409e03283fbd5ef72960c5b5c7d20bd5b60c6f222f`. Do not invent V114, baseline over history, skip checks or enable out-of-order migration. Fresh isolated V115 is proven; compatibility with the final formal-data clone and the old application's appended schema still requires a specifically matched receipt.
4. Separate publication of initialization/admin APIs and UI from activation of a project intake Worker or physical cleanup. Cleanup stays disabled unless a separate exact-scope authorization is issued. Current strict formal deletion candidates are zero; historical-reference retirement is only a proposal awaiting business choice.

## Missing Release Gates

- Reconcile previous clone evidence with the exact final migration/schema set. Reuse verified unchanged evidence when it truly covers the same bytes; do not create another large clone by default. Any uncovered V109 -> V115 step needs an owned, bounded compatibility test, row-count/reference checks and old-JAR startup/rollback proof.
- DataHub's default `typecheck` uses an empty root configuration. The explicit app-config diagnostics recorded by F3 have not been resolved or revalidated here. Treat them as an explicit release-review item, not a green full-app typecheck.
- Full runtime OpenAPI generation was not all-domain green in the cleanup window because Viewer was disabled. Cleanup and NAS-initialization domain checks passed. Obtain compatible retained full-feature evidence or a separately owned matching-flag runtime before asserting a global generated-contract gate.
- Review current project ownership using `nas-intake-legacy-consumer-ownership-audit-20261104.md`: the union has transactional scan/migration handoff, but adjacent checksum/integrity/projection writers and old-V109 rollback do not inherit that coverage. Never substitute a global-disable property for project-only control.
- Pin actual NAS mount/root/filesystem/helper/Python identities, content-read capacity and antivirus qualification/configuration. The isolated local fixtures and limited SMB compatibility read are not whole-company NAS/capacity proof. An unscanned warning does not permit known malicious content.
- Continuous all-type NAS scheduling, moved-file rebinding, absence confirmation and self-rebuild/problem-pool thresholds are not implemented by first initialization. Freeze their separate design before promising perpetual NAS alignment.
- Freeze the human-approved initial project cohort, reader/writer budgets, maintenance window and post-release employee acceptance. Do not import the nineteen pending directories or start a BIM task by implication.

## Formal Backup And Rollback Package Requirements

The existing V109 single-service recovery materials are retained at `/Users/vc/.zhuoyu-delivery/maintenance/v109-single-service-20261102/`. Historical A/C2 release packages remain evidence for their original scope; do not run their old release or rollback script against this V115 candidate.

Before an authorized switch, create a new private immutable release directory and capture:

- The current complete database backup with stream/gzip/hash checks, schema/Flyway snapshot and sufficient free space. Never replace it with the isolated fixture dump or restore it over later legitimate writes as an application rollback.
- Exact old and candidate JARs, LaunchAgent plist/label, all configuration references, protected-file hashes, source-helper/runtime pins and the required DataHub static package. Preserve private file mode0600/directory0700 and redact secret values from manifests.
- Exact current operational state: maintenance gate, inflight readers/writers/leases, Autopilot/queue state, existing BIM policy/node/gateway/CRL state and counters. Read-only status must not call a write-audited login endpoint.
- An executable, approval-bound and idempotent rollback for this exact candidate/baseline. It must reject unknown listeners, configuration drift and active work; use the real drain/recovery protocol rather than editing maintenance state files.
- Both switch and rollback must wait until the old managed PID is gone, 8080 has no listener and old health is unreachable before starting the replacement. Require managed PID = listener PID, exact argv/JAR path and hash, health/schema checks before any acceptance claim.
- Preserve successful appended schema and legitimate later file/version/audit writes. Do not downgrade schema, delete version rows, roll back NAS/MinIO bodies, or clear unresolved cleanup intents. Compatibility of V109 with the final appended schema must be proven, not assumed; if unproven, stop before migration.
- Save static backups and verify backend/static compatibility. Restore the prior static package on application rollback; do not copy unrelated Collab or miniapp feature branches.
- Negative tests for missing/wrong/expired approval, identity drift, unfinished work, unavailable backup and incomplete port drain, plus an owned successful rollback rehearsal. A syntax check or already-healthy-old-service no-op is not a full rollback drill.

## Post-Release Acceptance To Prepare

Only after separate approval and a passing release package: verify unique managed/listener/actual JAR identity, normal Flyway validation, health, DataHub/Collab own-session project visibility, minimum-role file queries/current/fixed-version full read and Range, project owner/space initialization, real task progress, cancellation/restart, cross-project/revocation rejection and operation-state restoration. Preserve the approved existing project scope and all NAS originals. Stop on the first core failure; do not use repeated release attempts or hand SQL to bypass it.

The six-case cleanup receipts are listed in `nas-intake-cleanup-final-isolation-20261104.md`. Their PASS allows review of the isolated candidate, not deletion of referenced formal objects. Current formalBytesFreed=0. The overall NAS-authoritative platform goal remains open.
