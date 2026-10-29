# DataHub Project Navigation Isolation

Date: 2026-10-30 (Asia/Shanghai)

Decision: **RELEASED**, DataHub frontend only. This is not acceptance of all project functions.

## Authorized Scope

Fix rapid project navigation issuing NaN requests and carrying the previous project's recent file into the next project. Preserve the existing unified download decision behavior. No backend release, database migration, NAS/MinIO/BIM write, Collab release, miniapp upload, or admission of additional NAS projects.

Source worktree: `/Users/vc/.codex/worktrees/existing-project-usability-20261029/数字化交付平台`

Branch: `codex/datahub-project-navigation-race-20261030`

Commit order:

1. `1e30c63`: approved specification and plan.
2. `a5e7efe`: request ownership, unmount invalidation and project-bound recent-file memory.
3. `f7c4e9f`: controlled static canary, release and rollback tooling.
4. `e8b7064f483e36258b32c2a1e3c0e77dbb1a4d5f`: independent checksum-list request generation, including same-project refresh regression.

The dirty shared main worktree was not modified or used for builds.

## Runtime Changes

- Capture and validate a positive integer project ID before project requests.
- Invalidate pending page, quality, preview and checksum responses when leaving or changing projects.
- Apply directory/file/prefetch responses only to their originating live project.
- Refuse route/state persistence from an old or disposed file browser.
- Version local view memory as `delivery.dataSteward.fileBrowser.state.v2`, carrying its project owner.
- Restore a query's `lastFileId` only with matching `lastFileProjectId`.
- Keep valid same-project file memory and deep-link directory filters.
- Old view memory is ignored, not business data deleted.

## Formal Source Preservation

The recovered maintenance tree preceded the deployed `0535ff16` frontend delta. Its exact three-file frontend delta was preserved before building; no backend portions were imported. The API and download contract test are byte-identical to that formal commit. Unified download decisions remain enabled. The other runtime modules compare equal after build-hash normalization; the project-detail JS chunk contains this fix, and its CSS differs only in Vue scope identifiers/associated CSS variable identifiers. No style rules were intentionally changed.

## Tests

- DataHub: 140/140, zero skipped. Includes 14 production-function navigation regression tests.
- File-browser write-boundary contracts: 5/5.
- Shared platform contracts: 67/67; typecheck passed.
- Static release guards: 4/4.
- DataHub vue-tsc and production Vite build passed. Existing large-chunk warning remains.
- A packaging attempt while Vite was rebuilding failed closed because index.html was temporarily absent. No switch occurred; staging was repeated only after build completion.
- Canary: four rapid enter/exit cycles, foreign-file rejection, same-project restore, desktop 1366x900 and mobile 390x844. Mobile document width was 390px.
- The canary was loaded via `/index.html?__datahub_candidate=nav-a5e7efe`. A nested SPA path did not retain the opt-in on its fallback; that path loaded the old index and was not counted as candidate evidence.
- Formal default entry was refreshed and confirmed to load `app-MCQHLX3Q.js`.
- All original 16 projects passed basic file-list/directory-tree reads: 503–508 and 511–520. Sample 841 and the 19 unadmitted roots were untouched.
- No new browser console errors, NaN project errors or connection-pool timeout errors in the observed acceptance window.
- Remote nginx config test and deployed-file SHA checks passed. Existing hashed chunks were retained so open old tabs can continue loading them.

## Formal Identity

Frontend product source: `e8b7064f483e36258b32c2a1e3c0e77dbb1a4d5f`

Frontend candidate tree SHA-256: `262938a18182a2d1b125c4e9b5a86642279cc346d6cf917c631bb221bc00f5bb`

index.html SHA-256: `9f8fdb0bb643a1cd53e2fbc38dde2fc549ce68f42aae8b075a0123ad4c7930ba`

Remote root: `/opt/zhuoyu-datahub/releases/navigation-isolation-a5e7efe-20261030`

Nginx config: `/etc/nginx/sites-available/datahub.zhuoyusmart.top.navigation-isolation-a5e7efe`

Backend unchanged:

- PID 65806; LaunchAgent `com.zhuoyu.datahub.backend.v109.readpaths.1d8d290.20261030`.
- JAR `/Users/vc/.zhuoyu-delivery/releases/existing-project-read-paths-v109-20261030-005421/staged/delivery-app-v109-1d8d290.jar`.
- JAR SHA-256 `809584ae515f61b0b5349ffd655c5cf87ee93895796c1ca00bdd871507909630`.
- health UP; Flyway 109 / 106 successful / 0 failed.
- BIM jobs/attempts/artifactSets/READY/activeBindings remained 4/11/4/4/0.
- Autopilot RUNNING. LaunchAgent/config hashes unchanged.

## Evidence And Rollback

Release root: `/Users/vc/.zhuoyu-delivery/releases/datahub-navigation-isolation-20261030`

- `release-manifest.json`: source, candidate/deployed asset manifests, hashes and site paths.
- `backup/datahub-static-before.tar.gz`: previous static package, SHA-256 `a8141273ea12f7185d3a20fa1a12086e9e28c2d9ae53384cc6a276fa7ad47de5`.
- `backup/datahub.nginx.conf`: previous site config.
- `evidence/canary-browser.json`: real-session pre-switch gate.
- `evidence/formal-all-16-basic-read.json`: per-project UI evidence references.
- `evidence/formal-post.json`: remote hashes, PID/JAR/Flyway and config invariants.
- `evidence/formal-desktop.png`, `evidence/canary-mobile.png`: rendered evidence.
- `scripts/rollback.sh`: executable, frontend-only rollback; no database rollback.

Wrong-approval rollback was actually rejected and the active site remained unchanged. A full live rollback/re-release rehearsal was not performed. Previous root/config remain available and unmodified.

No new dev server, isolated database or temporary account was created by this frontend batch. The existing logged-in browser session was reused.

## Remaining Acceptance Boundary

All-16 basic reads passing is not full usability acceptance. Upload/rename/move/trash/restore were not exercised against business files in this batch. Some existing entries still show unregistered NAS files or unavailable conversion previews; they require separate investigation. NAS metadata scan evidence from V109 is not an atomic full-content NAS/MinIO equality proof. Local disk has about 5.6 GiB free and requires caution before any later database-sized operation. No extra backup cleanup was performed here.
