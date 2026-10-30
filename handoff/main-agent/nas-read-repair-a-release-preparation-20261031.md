# Same-content read repair A: release preparation

## Verdict and exact source

**CANDIDATE_ACCEPTED / NOT_RELEASED.** The human approved the normal-login
SUPER_ADMIN operation surface. This record is not formal deployment or
permission to replace that deployment with a historical pre-CORS package.

Owned clean integration branch:
`codex/nas-content-governance-prerequisites-20261030`, checkout
`/Users/vc/.codex/worktrees/existing-project-usability-20261029/数字化交付平台`.

Sequence after protected `2b0f2bd308a8a38e291b2927dc2ff77fc884b506`:

1. `ddb18cc` operator-entry approved design.
2. `04b729596cbaf8faa9b61959cab301260c506363` backend repair/rollback and isolation.
3. `57073f5fdbe6ee1f46d80ef3de6d0459c87387df` administrator UI, quarantine guard and browser evidence harness.

No Collab/miniapp source, migration, strategy, task queue, remote gateway or
Worker product change. Shared main remains protected and was not updated.

## Frozen artifacts and verification

- JAR: `backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar` in the owned checkout.
- JAR SHA-256: `b350cc3422a399f6fdee8c51c0d933165dc9e77838517a1dee379669aa873b70`.
- Runtime OpenAPI: `64d029fdbc7b681532355f481063041829b09eead047da8c5e8783a9635bfa2c`.
- DataHub dist tree: `3ab90ad5b48a8bd8fff272401287a4b525eedca500947560673a466c03f7dffa` (118 files; sorted relative path, TAB, individual SHA-256, LF).
- Secure reader: `scripts/ops/native/nas-pinned-read.py`, SHA-256 `7838a5cc9f89acb759023f5163c54fb8d542c18587ac20f85de08fac9f34b12d`.
- Python executable: canonical `/usr/bin/python3`, SHA-256 `12bed4523661307059b879b9b54e77a73176e9d27d27a0e40363271d8f0668ba`.
- Formal NAS filesystem: `smbfs`; expected store digest `0c165fd2cbd4d89710c953213e173f2958f9cb5d9e954817efd3b2d6220195fe`.
- Full backend: 3,501 tests, zero failures/errors, 187 existing conditional skips. Final log `a-final2-backend-clean-package.log` under `/Users/vc/.zhuoyu-delivery/acceptance/nas-content-governance-main-20261030/evidence`.
- Focused Java 42/42, POSIX helper 3/3, DataHub 147/147 plus typecheck/build, shared contracts 67/67 plus typecheck and runtime generation check.
- Final isolated result: 16 parent groups (15 API/runtime + browser aggregate), zero failures; browser 10/10 and no page runtime exception. Evidence `/Users/vc/.zhuoyu-delivery/acceptance/read-repair-1793377057876-2c61d0/evidence`.
- Fresh MySQL 8.4 reaches V109/106 successful/0 failed. All 106 migration SQL resources are identical to the released package. There is no schema upgrade.
- The 2,989 released classes are byte-identical; only 20 maintenance classes are added.

Earlier failure logs are retained: the initial unchanged BIM timing test
failure, wrong test route identity, nested JDBC borrowing, isolated CORS and
ClamAV port restart issues, and narrow-screen action positioning. They are
not retroactively labelled passes. The final scanner uses an explicit owned
port and asserts restart consistency; only the isolated origin is allowed.

## Normal operator entry

After a separately controlled deployment, the authorized administrator uses
the existing DataHub login and Asset Governance > Single-file read repair,
route `/admin/file-read-repairs`. Do not copy cookies, tokens or localStorage.
Project administrators and company-management-only accounts cannot enter.
The server still checks the live active company SUPER_ADMIN under mutation
locks for every execution/replay/rollback.

First exact canary: project **505**, file **13198**, fixed revision **17**,
old object version **85**, target object version **84759**, old binding **17**.
Its existing opaque handle is
`lfh_7347b935-58b2-11f1-aae9-1e851063bccc`. Governance identified the CAD/fire-water
asset, not the other same-named PDF branch. Never select by filename alone.

Preview checks full NAS bytes through pinned descriptors, real ClamAV, MinIO
HEAD/If-Match/full bytes and the exact database graph. A five-minute audited
plan must be freshly confirmed. `sourceObservedAt` is an observation watermark,
not an atomic future SMB-write guarantee. Execution preserves file/revision
identity and content, retires rather than deletes the old binding, advances
read epochs and revokes old tickets. It never writes NAS or object bytes.

The receipt UUID is non-secret but must be retained before an intentional page
reload. An uncertain request can be retried with the same UUID in the page;
target editing/re-preview cannot silently erase it. The exact receipt recovery
form uses the current authenticated actor; it is not an authorization bypass.

## Configuration to prepare, not yet enabled

Backend default remains `delivery.storage.governance.read-repair.enabled=false`.
Before any approved activation, stage the hash-pinned helper into an immutable
ASCII release path, file mode 0400 inside a 0700 directory. A dedicated 0600
configuration must provide the following non-secret controls:

```properties
delivery.storage.governance.read-repair.enabled=true
delivery.storage.governance.allow-local-test-filesystem=false
delivery.storage.governance.expected-nas-store-digest=0c165fd2cbd4d89710c953213e173f2958f9cb5d9e954817efd3b2d6220195fe
delivery.storage.governance.secure-source-reader=<immutable-release-path>/nas-pinned-read.py
delivery.storage.governance.secure-source-reader-sha256=7838a5cc9f89acb759023f5163c54fb8d542c18587ac20f85de08fac9f34b12d
delivery.storage.governance.python-executable=/usr/bin/python3
delivery.storage.governance.python-executable-sha256=12bed4523661307059b879b9b54e77a73176e9d27d27a0e40363271d8f0668ba
```

The angle-bracket path is intentionally not an existing staged release. No
formal configuration was written or referenced. Existing private MinIO and
ClamAV configuration is reused without exposing credentials or bypassing AV.
Recheck the interpreter/helper/share fingerprints at actual release time.

## Formal release gates still required

1. Refresh formal identity, health, Flyway history checksum, all BIM flags,
   persisted policy state, objectification/scan activity, active application
   connections, disk and private configuration permissions.
2. At 00:15 read-only observation, Flyway was `109:0:106`, BIM counts
   jobs/attempts/artifactSets/READY/activeBindings `4/11/4/4/0`, node2 PAUSED.
   All seven runtime submission/gateway/worker/retry/activation/discovery
   switches were false. Persisted global/project policy remains unchanged;
   enabled persisted rows must not be falsely reported as OFF.
3. Autopilot was RUNNING and scan 9617/project511 was actively progressing.
   Do not assume an idle window, stop it, or rewrite its queue. Wait for or
   separately agree a safe release window and refresh this observation.
4. Save one fresh readable formal DB backup, current CORS JAR/plist/private
   configuration references and exact DataHub static backup. Recheck space;
   avoid redundant full backups. No current rollback material is deleted.
5. Build an exact protected release package and executable idempotent rollback
   to the **current Viewer CORS** JAR/plist/static. The old CORS release's own
   rollback script restores pre-CORS code and MUST NOT be reused for this A
   release. No new release script/full DB backup is claimed by this document.
6. Verify stop/port-release/start identity gates: managed PID = listener PID =
   actual immutable JAR path, SHA exact, health UP, Flyway unchanged. Publish
   backend before DataHub UI. Do not deploy Collab/miniapp or alter gateway/
   certificates/Worker/strategy configuration.
7. Preserve exact Viewer CORS origins and all existing flags. Disable this
   maintenance entry if any hard gate fails; restore the current CORS package,
   never an older V109 application. No database downgrade is needed.

## Real governance after deployment

Governance owns the actual content acceptance, first file 13198, then only
the other nine frozen mappings after full/read/Range acceptance. Use new
previews and exact IDs, not old snapshots as execution CAS. The subsequently
prepared normal-UI protocol uses current and fixed-version complete downloads.
Together with preview/execute this is 4S known HTTP body bytes and 6S NAS
reads per file, a logical 10S flow, not a physical network measurement. Use
the governance plan's three batches (approximately 4.73/33.36/43.03 MB known
HTTP body bytes), each strictly below 50,000,000 B; account for unknown
delivery-chain transfers separately. Do not run production concurrency loops
or repeatedly download all ten files in one batch.

The current normal employee UI has no explicit Range probe action. Formal
Range acceptance must remain NOT_TESTED until a legitimate bounded-byte
application/managed-credential path is provided; do not extract browser
Bearer/cookies or use console fetch as a substitute. The candidate's isolated
ordinary-employee fixed-revision full/Range checks are not formal Range proof.
The governance owner may proceed one by one after the approved canary's two
full downloads, exact hashes and post-state guards, while retaining this
separate final-acceptance gap. See
`/Users/vc/.zhuoyu-delivery/acceptance/content-stability-20261030/isolation/a-live-ui-acceptance-plan-20261031.json`.

Rollback is a separate domain action within 24 hours and only under unchanged
post-state CAS. It restores the old mapping, not old readability or revoked
tickets. A JAR rollback does not imply that successful content repairs should
be reverted. Keep all business history and audit receipts; do not restore the
whole DB over unrelated later writes.

B/file125256 remains HOLD because a distinct file125257 candidate has not
been identity-resolved. C new revisions, D archive coverage, continuous sync
root defects and the 19 new directory mappings remain separate work. No
claim of all-project/all-file acceptance is made here. Formal content repairs
remain zero; isolated resources and credentials are cleaned.
