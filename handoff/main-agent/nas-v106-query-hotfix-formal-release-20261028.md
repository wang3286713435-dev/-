# V106 NAS Query Hotfix Formal Release

Status: RELEASED. Scope: independent candidate-statistics SQL hotfix and continuation of the existing objectification configuration, not NAS initialization or a whole-platform E2E claim.

## Authorization And Source

The human confirmed the controlled V106 release and stated there is no existing company full-file AV service. This does not authorize bypassing AV qualification, releasing V137, admitting the 19 unmapped project roots, changing BIM execution or uploading confidential files to an external scanner.

- Clean release branch: `codex/nas-v106-candidate-query-hotfix-20261026`.
- Pre-release documentary HEAD: `8c2117196d9c877231c06238a6f86f13b1c1f3ab`.
- Exact fully tested build source: `b529ce9343e56b1466e3627bdc014bce5a4b9b5e`.
- Product commits: `a14c64ab607454c6b674e266f04ac81dd3262b3b` then test/reference correction `b529ce9343e56b1466e3627bdc014bce5a4b9b5e`.
- Source gate: 1,895 user-adopted reconstruction fingerprints; historical Git ancestry to formal `9816261a` is not restored. The only product file changed is `StorageMigrationApplicationService.java`.
- Shared dirty main remains `091b03d7b704b782f3937c444f0a3727d3c2b2e6`. Its reports, `.superpowers`, temporary files and `target 2` were neither edited nor used for building.

## Formal Identity

- Backend managed/listener/process PID: `11700`.
- LaunchAgent: `com.zhuoyu.datahub.backend.v106.nas-query.b529ce9.20261028`.
- Actual immutable JAR: `/Users/vc/.zhuoyu-delivery/releases/nas-query-v106-20261028-180216/staged/delivery-app-v106-nas-query-b529ce9.jar`.
- JAR SHA-256: `33821e8b9ad62c89e68a0fd3fae220638503886b875912606df0f146d2984477`.
- Flyway: V106, 103 successful migrations, failed=0; no migration executed. Entire migration-history fingerprint before/after: `d73749e671b30029fa57323c74f1ec3b497601654faf47256475e03fa3180645`.
- All 103 SQL resources are byte-identical to the previous formal JAR. SQL manifest SHA-256: `6e4337667f6d5696f2f4582311c062bb2d5be9cfafa41cf7e897dd6ff8257c8d`.
- Runtime canonical OpenAPI SHA-256: `dbe378eb123a8546a5aceee7762fb06d52d80f4fc882344a1e71a0d431ccb2ef`, 549 paths; exactly the previous formal contract. Removing only `servers`: `45a6dc4cc0fe88853386d8eaa63996198fea91f45a20dcdfe5f398e904629888`.

## Acceptance

- Existing exact-source full clean package: 3,423 tests, failure/error=0, 163 conditional external-service skips. Real MySQL 8.4/8.0.39: seven cases each, no skips/failures/errors. Contracts 67/67 and typecheck; five actual isolated runtime groups. See the companion candidate handoff for immutable evidence and limitations.
- New release guards: 10/10, including managed/listener mismatch, multiple listeners, old/substr-spoofed JAR, checksum mismatch and absent authorization. Wrappers pass Bash syntax checks. Actual rollback invocation before cutover proved the already-healthy-old-service idempotent path; a full outage/rollback drill was not performed.
- Old PID disappearance, port release and old health unavailability were required before starting the unique new label. The retired immediate predecessor is now disabled; the new label is enabled. Only this new backend label is currently loaded. Older historical LaunchAgent files were not cleaned up in this batch.
- Multiple post-release health groups passed 5/5 HTTP 200 with UP. Actual launchctl PID, listener PID, process JAR and artifact SHA match.
- Anonymous Autopilot status remains 401. All 11 runtime config files remain byte-identical and mode 0600. No app flag or frontend changed.
- Autopilot remains RUNNING. Read-only observation recorded two distinct completed `NO_EXECUTABLE_CANDIDATE` cycles at DB timestamps `2026-10-28T10:27:54.000000` and `2026-10-28T10:29:44.000000`; scheduler leases were released, candidates=0. These are persisted completion facts, not a per-query production timing benchmark or proof all files are objectified.
- Two long queries that began before cutover were still visible afterward and were not killed. New JVM stack samples did not show candidate-statistics blockage at the sampling moments. Application-account access to performance_schema timing tables was denied; no privileges were granted and no exact production query latency is claimed.
- Objectification queue aggregate counts were unchanged; no manual tick, queue rewrite, project admission or provider-readiness call was made by the operator. Existing automatic readiness/objectification paths retain their normal authorized IO behavior; no global zero-write claim is made.
- BIM jobs/attempts/artifactSets/READY/activeBindings remain `4/11/4/4/0`; node2 PAUSED, row_version unchanged. All backend BIM execution switches stay false. Both IP-specific 18443/18444 service pairs retain their original PIDs/JAR/command fingerprints; no Gateway/CRL/Windows operation was performed.
- DataHub and Collab public root responses remain HTTP 200 with unchanged bytes. The download-domain root was already 404 and remains byte-identical; this is not a real public-share-link E2E test. NAS MinIO readiness remains HTTP 200. Existing ClamAV remains running/healthy, not qualified for new full-content NAS publication.
- New stdout/stderr: no ERROR/WARN or startup failure; 13 configured secret values and phone-like values were checked without printing them, zero matches. This is not a scan of all historical logs or a full application security audit.

## NAS Coverage Boundary

Fresh read-only SMB checks before and after release agree: 35 physical nonhidden project roots, 16 uniquely mapped, 19 unmapped; no ambiguity, NFC collision, multiple-root assignment, malformed mapping or orphaned direct-root mapping. Mapping digest remains `e686605daa19aa326d052118db5a151fb9e56aa61ccde924820eaf1f175b80df`. This is top-level mapping metadata only, not recursive content/MinIO alignment. The new initialization pipeline remains NOT_RELEASED.

## Backup, Space And Rollback

Release directory: `/Users/vc/.zhuoyu-delivery/releases/nas-query-v106-20261028-180216` (0700).

- Consistent full SQL dump: `backup/delivery_platform_v106_before_nas_query.sql.gz`, 2,221,614,416 bytes; SHA-256 `2c201c1749c02c7e5a0a98831bb2110823923351825b2d4fc39b45266d9f7bd1`. Dump exit=0, stderr empty, gzip fully read and completion marker verified. A full database restore rehearsal was not performed.
- Previous JAR, exact LaunchAgent and all 11 referenced private configs are retained under `backup/`; private files are 0600, JARs 0400. No historical formal rollback package was removed.
- Executable idempotent application rollback: `scripts/rollback.sh`. It restores the original label/JAR/config references after exact PID/port drain, without database downgrade. It does not reverse legitimate ordinary writes made after the backup.
- Initial free space was approximately 203MiB. Only this task's idle, regenerable frontend dependency directory was removed. In addition, 69 intermediate NAS test JARs (6,365,686,690 bytes) were compacted into an 86MiB XZ tar; every member's size and SHA-256 was checked before removing original duplicate files. The latest accepted V137/V106 JARs, source, test XML/logs and formal backups are preserved. Archive/manifest live in release evidence; originals are recoverable byte-for-byte. Final observed free space was about 21GiB.
- Initial staging refused two IP-specific auxiliary listeners rather than changing them. The evidence collector was corrected to snapshot/preserve both pairs. A wrapper's guessed Node path was corrected to the actually installed path before any cutover. These were local release-tooling fixes, not candidate product fixes; the final guards were rerun.

Machine-readable manifest and full receipts: `release-manifest.json`, `evidence/{before,preflight,post-release,autopilot-observation,database-backup,external-before,external-after,root-coverage-before,root-coverage-after,log-safety,intermediate-nas-jars}.json`.
