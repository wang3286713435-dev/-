# C: NAS current-generation recovery candidate

Decision: **GO_FOR_INTEGRATION / NOT_RELEASED**. No formal writes, source
reads, objectification, configuration changes or deployment were performed.
The human requested faster completion of availability repairs; the narrow
implementation and acceptance proceeded without repeating the design choice.
Formal release and real C-file processing still need their own approval.

## Source and immutable artifact

- Owned checkout: `/Users/vc/.codex/worktrees/existing-project-usability-20261029/数字化交付平台`
- Branch: `codex/nas-content-generation-recovery-20261031`
- Base: `51cc0ab53251a9d46a3b092f7af263a36edfaaab`
- Sequence: `ea46b8d7` design scope, `097c1bf1` shared selection SQL,
  `fade27f4ec9385e88e20d654c124499c4ae00213` full-content safety integration,
  then this evidence/script commit. No shared-main checkout changes.
- JAR: `backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar`
- JAR SHA-256: `c7785d0beb0e0bf593ff94defd2c5d0130efdc41384b4458f5acaf4a1beaacda`
- Runtime OpenAPI SHA-256: `ba674b0fa94f9bc36747962f4b7c28023755a8c6fd6f0c2d2e8ca81fb8d8f0a0`
  (SHA of JSON.stringify of the isolated runtime document).
- No migration, DTO, route or generated TypeScript changes. Flyway stays V109.

## Implemented boundary

Scheduling counts and executable selection now share one SQL predicate.
PENDING/RUNNING work always blocks. FAILED history is retained unchanged and
can cease blocking only when a later verified same-file/project/provider
publication uniquely proves the current READY revision/object binding and
objectified source metadata, followed by a genuinely different stable NAS
content snapshot. Known source-identity mismatches, unknown ordering,
unverified objects, current failures, failure-pool decisions, quarantine,
inactive projects and withdrawn membership still block. Duplicate project
roles cannot duplicate an executable file.

Legacy failures with null path digests are not given invented snapshots.
Their file-history resolution requires the later exact verified publication;
a newer timestamp alone is insufficient. See the preceding design record.

Recovered-generation processing now requires a pinned descriptor-based NAS
reader, trusted mount identity, full-source SHA-256/size, existing document
content detection, the configured CLAMAV scanner, complete scanner
consumption, unchanged source identity/metadata, and a matching mirror proof
before the existing immutable publication transaction. Temporary scan
replays are deleted in finally blocks. Missing scanner/configuration fails
closed. Safety audit records include the exact source binding/row version
and content proof, not raw source paths.

The recovery reader has an independent **100 MiB** maximum. The existing
same-content A repair remains capped at **10 MiB**. This does not authorize
larger archive processing or redefine scan coverage for every file format.

## Test evidence

1. Full backend clean package: **3517 tests, 0 failures, 0 errors, 190
   conditional skips**; all ten reactor modules succeeded. Log:
   `/Users/vc/.zhuoyu-delivery/acceptance/nas-generation-recovery-20261031/evidence/backend-clean-package-3.log`
2. Shared contracts **67/67**, typecheck PASS; generated runtime contracts
   checked against each isolated 18184 JVM, PASS.
3. MySQL **8.4.10 and 8.0.39**, fresh V1 through V109, **31 SQL safety
   scenarios each**, plus old-SQL reproduction and a 1001-file selection
   test. The 8.4 selection runs took 14/15/13 ms; this small fixture is not a
   claim of full-production workload performance. Evidence root:
   `/Users/vc/.zhuoyu-delivery/acceptance/nas-generation-1793383316883-15cdbc`
4. Old formal JAR reproduced eligible=0 after two real isolated NAS scans:
   `/Users/vc/.zhuoyu-delivery/acceptance/nas-publication-1793384721799-21967b`
5. Corrected JAR: **5 positive HTTP groups PASS** at
   `/Users/vc/.zhuoyu-delivery/acceptance/nas-publication-1793385464378-cf6e1a`:
   two scans; one job under ten concurrent ticks; full ClamAV-safe
   publication; separate exact V1/V2 full downloads and Range 206; repeated
   scans/ticks without duplicate versions; cross-project and membership
   withdrawal including an existing download ticket. Downloaded fixture
   bodies total **129 bytes**. Employee fixture uses PROJECT_ADMIN, not a
   proven least-privilege role matrix.
6. **Malicious-content rejection PASS**, no new object or revision:
   `/Users/vc/.zhuoyu-delivery/acceptance/nas-publication-1793385515026-32b689`
   The existing streaming signature scanner rejects EICAR before its
   downstream ClamAV stage; this is not claimed as a new external-engine
   malware-detection test.
7. **Real isolated ClamAV interruption PASS**, no new object or revision:
   `/Users/vc/.zhuoyu-delivery/acceptance/nas-publication-1793385571238-574203`
8. The content-type unit test first failed because PDF was incorrectly sent
   as generic octet-stream. The fix reuses the existing content detector;
   it does not relax the scanner. Red and prior failed harness/build logs
   are retained and are not counted as passes.

Each successful HTTP run contains result.json, generated-contract-check.log
and cleanup.json. All owned JVMs, containers/volumes, fixture source files
and temporary credentials were removed; port18184 was released. Formal
PID72572 and command SHA
`783638c9c7e0af386ecb7699e858f1f75738a4742fab8c39d3a79697a9357341`
were identical before/after; health remained UP.

Final small read-only formal snapshot at 02:43:54 China time independently
confirmed JAR SHA `b350cc3422a399f6fdee8c51c0d933165dc9e77838517a1dee379669aa873b70`,
Flyway `109:0:106`, BIM jobs/attempts/artifactSets/READY/activeBindings
`4/11/4/4/0`, Autopilot RUNNING and all runtime BIM execution flags false
(Viewer true). This is not a claim that enabled persisted project/global
policies were changed. Snapshot:
`/Users/vc/.zhuoyu-delivery/acceptance/nas-generation-recovery-20261031/evidence/formal-final-readonly.json`

## Reproduction

Use the owned checkout, a local Docker socket, installed local images and
the existing read-only ClamAV database volume. The script creates private
random credentials; do not supply production credentials. Its private LAN
MinIO binding is the repository's existing isolation pattern, not formal
NAS/MinIO. Only the ClamAV signature database volume is reused, read-only.

```sh
node scripts/dev/check-nas-generation-publication-isolated.mjs \
  /absolute/path/to/delivery-app-1.0.0-SNAPSHOT.jar \
  c7785d0beb0e0bf593ff94defd2c5d0130efdc41384b4458f5acaf4a1beaacda
```

Run again with final argument `malware` or `scanner-unavailable` for the two
negative cases. Runs must be sequential because each owns localhost18184.
`scripts/dev/check-nas-generation-recovery-isolated.mjs` reproduces the
separate two-MySQL-version SQL matrix.

## Formal release prerequisites, not yet executed

Preliminary read-only impact checks at 02:45-02:47 found only the three known
project512 files with both CONTENT_CHANGE_READY and FAILED history; all are
below100MiB. The exact new executable query currently returns zero because
the observation points to RUNNING scan9625: completeMappingScan=0 and
sourceStateGateApplied=0. The three migrationUnblocked values are1 and queue
blocked values0, so the repaired history predicate works while the complete
scan gate still correctly holds. Scan9625 started02:34:55, had scanned10052
entries by02:47:25, had0 failures and an update one second before the check;
it was progressing, not demonstrated stuck. No source bytes were read.

Evidence files under the main acceptance evidence directory:
`formal-candidate-impact-readonly.json`, `formal-c-three-gates-readonly.json`,
`formal-c-active-scan-readonly.json`. One initial ad-hoc read-only SQL
extraction had a JavaScript replacement-string escaping error and was
rejected during SQL parsing; the corrected literal substitution produced
the recorded result. This was not an application SQL failure or a write.
Repeat the impact/CAS checks before actual release/processing.

1. Recheck current PID/JAR/config/Flyway, NAS mount, ClamAV, and active queue
   without regressing the formally accepted A10 repairs. Do not rerun A's
   immediate-release binding baseline: legitimate governance repairs have
   since changed those bindings.
2. Measure the exact newly eligible production set. Formal Autopilot is
   RUNNING: switching this shared predicate can affect more than the three
   known C files. Do not describe it as an exact-three-only switch without
   an impact inventory and controlled dispatch boundary. Files above the
   100 MiB scanner bound must not silently enter this repair or be mistaken
   for accepted content. Do not bypass gates with raw SQL.
3. Stage both pinned-reader files together in a protected immutable
   directory, set helper permissions0400/directory0700, pin the Python
   executable and all hashes, and supply the existing trusted NAS-store
   digest. Prepare the six `delivery.storage.objectification.safety.*`
   settings described by the verifier; `allow-local-test-filesystem` must
   be false. No new secret is needed; use existing ClamAV configuration.
4. Back up the current application/config/database per the release policy,
   verify an idempotent application rollback, and preserve all existing
   immutable revisions/objects and A domain repairs. No schema rollback.
5. Only after release approval, freeze fresh source/CAS evidence for
   project512/files103588,103589,103590, use the audited shared application
   path, then have governance independently verify both old and new fixed
   revisions. No unbounded formal tick, NAS mutation, BIM activation or
   automatic inclusion of the 19 unmapped roots.

This closes a demonstrated C product defect, **not all-file availability**.
The A10 accepted subset, unresolved B identity/path ambiguities, D large
archive coverage, least-privilege/preview checks and sustained stability
remain separately tracked. The ordinary objectification path for files
without FAILED history is unchanged by the new safety integration; this
candidate does not prove universal malware coverage or repair every global
dependency pause/resume issue.
