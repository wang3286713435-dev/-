# C2 operations admission candidate

Status: **OPS_HARDENING_CANDIDATE / NOT_RELEASED / NO_FORMAL_GO**.

This is a script-only continuation of `47db8727c8056ef11fc187420e6c27575c9b23a8`.
It does not change C2 product `d358ba01`, handoff `978c5aa1`, or the JAR
`68f3e8227492385e38981587b43d50136c2d766c8fde67208597b8f4b98c7913`.
No backend, migration, frontend, NAS/MinIO object, Worker or formal process
was changed by this candidate.

## Review That Triggered This Work

The independent operations report is:

`/Users/vc/.zhuoyu-delivery/acceptance/content-stability-20261030/isolation/c2-release-operations-independent-review-20261031.md`

SHA-256: `69e969b5f923d1f38b7e155115492a46f63bf7db9b44d2c37acc49ea81d08d2c`.
Its two P1 findings concern task admission between a one-time idle sample
and stop, and rollback stopping an application without checking active work
or its cutover stage. The earlier 8-test suite did not exercise these flows.
That old package remains superseded and must not be deployed.

## Implemented Candidate Controls

- Full backup hashing occurs before taking the task-admission barrier.
- One non-reconnecting MySQL client holds READ locks on
  `data_asset_scan_tasks`, `data_objectification_jobs`, and
  `data_object_migration_tasks` through the cutover and its immediate
  compensation. Acquisition has a five-second metadata-lock wait limit.
- The holder never calls the ordinary SQL helper. It sends only session
  setup, `LOCK TABLES`, constant challenges, and `COMMIT; UNLOCK TABLES`.
  Window samples use a separate read-only connection.
- Every challenge also checks the holder's exact connection/thread in
  `performance_schema.metadata_locks`: all three named tables must have
  GRANTED, EXPLICIT, SHARED_READ_ONLY locks. A live connection alone is not
  accepted as lock ownership. No silent reconnect is permitted.
- With the barrier held, scan PENDING or RUNNING, active queue, C3 inflight
  migration, historical paused Autopilot jobs, or Autopilot not PAUSED
  rejects the operation. PENDING scans are included because patrol first
  inserts PENDING, then marks RUNNING, before reading the NAS.
- The full previous identity/configuration/mount/ClamAV preflight is run
  again under the barrier. The expected old PID is also checked immediately
  before stop; same-JAR PID replacement is not silently accepted.
- Stage receipts distinguish OLD_STOP_REQUESTED,
  CANDIDATE_START_REQUESTED, CANDIDATE_VERIFIED and APPLICATION_ROLLED_BACK.
  Failures before a stop request do not automatically call rollback.
- Standalone rollback requires a matching candidate/previous-service
  stage receipt, acquires the same barrier, and applies the same idle
  checks. It does not stop active work or an unknown process.
- Each cutover has a random runId and a 30-minute, non-renewing receipt
  lifetime. Expiry is checked before admission and again inside the
  rollback guard. Stage snapshots are appended, and the latest-state
  pointer is replaced atomically. `close-cutover` accepts only a verified
  candidate and closes the old cutover grant before operational/C3 work
  resumes; closed or expired receipts cannot authorize later rollback.
- Stop/bootstrap/disable actions recheck the barrier/window immediately
  before their process side effects. PID/listener/health drain checks are
  retained as a distinct, post-stop condition.
- Cutover/rollback now additionally require explicit approval fields
  `admissionControl=TASK_TABLE_READ_LOCK_V1` and
  `processActions=C2_RELEASE_AND_APPLICATION_ROLLBACK`.
  These fields do not authenticate a human; the operator must still have
  a real, appropriately scoped human response. No approval was created.

The MySQL mechanism follows the documented LOCK TABLES contract, including
autocommit=0 and explicit commit/unlock. Reference:
[MySQL 8.4 LOCK TABLES](https://dev.mysql.com/doc/refman/8.4/en/lock-tables.html).
The documentation is not an actual-server test of this script.

## Tests and Exact Limits

`node --test scripts/ops/nas-generation-c2-release.test.mjs`: **18/18**.
New red/green sequences cover:

1. A new scan admitted during full backup hashing: no stop, start or rollback.
2. Missing/mismatched rollback stage, and active queue before rollback.
3. Barrier loss after old stop: no candidate start or blind compensation.
4. One non-reconnecting lock session, owned-table checks and verified unlock.
5. Old grants lacking the new maintenance scope are rejected.
6. Post failure while locked invokes guarded application compensation.
7. A connection answering SQL without all three owned locks is rejected.
8. Same-JAR old PID drift after hashing rejects before cutover.
9. Expired/closed receipts reject before admission; expiry during barrier
   acquisition also rejects before an application stop.

The barrier transport and process effects in these tests are fake
dependencies. The real CLI test spawns only a temporary Node process and
rejects absent approval before manifest/process access. These are not real
MySQL-lock, NAS, application stop/start or rollback rehearsals.

Logs are under:

`/Users/vc/.zhuoyu-delivery/acceptance/nas-generation-recovery-20261031/evidence/c2-ops-*-red.log`

The previous product's 3519-test result is unchanged, not rerun for this
script-only candidate. No C2 formal-check script, database query or lock
was performed in this continuation. The later read-only listener/gateway
inventory is separately recorded below. No formal database backup or C3
body read was performed.

## Remaining Release Blockers

**The three-table barrier is not a global source-read or writer barrier.**
Fixed-source review identified two paths outside it:

- `POST /api/data-steward/projects/{projectId}/storage-objectification-integrity:repair`
  can call `repairIntegrityRowsConcurrently` / `repairIntegrityRow` and
  `mirrorNasFileToObject` before publishing, without inserting the three
  task tables. The whole body operation is not enclosed in a database
  transaction. Locking a later file/storage table would not prove an
  already-selected in-memory repair has drained.
- `AssetJobWorker` claims `data_asset_jobs` and may fully read a file to
  calculate checksum, outside the three tables.
- `StorageObjectificationAutopilotScheduler.tick` calls
  `enrichPendingChecksumBatch` before its migration tick. Its candidate
  query uses completed scans and pending governance records, without an
  Autopilot-status or autoApplyEnabled check. Autopilot PAUSED therefore
  is not proof that all source-body reads are stopped. No current formal
  candidate or running invocation was assumed from this source finding.

These are known implementation paths, not evidence that a current C3
file is being repaired or a checksum job is active. No new formal query
was used to assume their presence or absence.

Before a formal GO, the maintenance design must either demonstrably stop
these relevant admissions and drain their work, or establish an explicitly
reviewed, scoped exclusive-administrator maintenance boundary. A verbal
promise or thread snapshot must not be presented as a hard technical
barrier. Do not grow this into an unreviewed full-database lock, injected
JVM agent, manual task UPDATE or forced termination.

The actual MySQL 8.0.39 lock set (including implicit foreign-key locks),
blocking footprint, connection-loss behavior and candidate health while
the lock is held have **not** been exercised. Queue workers start delayed
asynchronous polls, but static inspection is not a startup compatibility
test. Isolated startup validation is deferred until the entrance/scope
strategy is reviewed. No formal lock experiment is allowed.

The runId/expiry/close protocol is a local operation journal, not a
cryptographic human authorization or protection against a trusted OS user
editing the files. It does not justify arbitrary later operational
rollback. Admission coverage, real isolated lock/startup evidence,
independent re-review, and a new exact human authorization remain release
gates. The old sealed executable package has not been replaced by this
candidate.

## Existing Maintenance Capability Inventory

The first pass used local source and saved snapshots. A subsequent bounded
read-only listener/gateway inventory confirmed the following live facts,
without changing any configuration.

- No shared application maintenance/drain/admission endpoint was found in
  the inspected app/core/data-steward sources. Existing one-shot BIM
  maintenance runners do not provide that capability and are out of scope.
- `scripts/deploy/remote-demo/nginx-datahub.conf.template` is an ordinary
  `/api/` proxy template, not a maintenance-control implementation. Its
  installer changes a cloud proxy, but does not prove that LAN/direct
  backend paths are closed or in-flight requests have drained.
- The saved A-release `backup/datahub.nginx.conf` routes `/api/` to
  `127.0.0.1:18080` and has no maintenance/503 control. This dated file
  does not establish the current cloud configuration, TLS edge, Collab
  or download gateway, nor the current backend bind address.
- Fresh local `lsof` observes Java PID72572 listening on `*:8080`.
  Wildcard binding is not a connectivity test from every LAN/interface.
- Key-only SSH reads current DataHub, Collab and download site file hashes
  and whitelisted routing/control directives. DataHub `/api/` targets
  `127.0.0.1:18080`; Collab's named upstream resolves to that same port;
  download public-share API also targets that port. The download503
  handler is an upstream-error response, not a maintenance admission
  switch. No existing maintenance control was established by these reads.
- The latest self-captured inventory receipt is
  `/Users/vc/.zhuoyu-delivery/acceptance/nas-generation-recovery-20261031/evidence/c2-maintenance-ingress-readonly.json`,
  SHA `96142b225653d9ecf8cc34c2ab390ca1de5b262343a0f8fbc2c4f36e25e8efdd`.
  It records seven commands: one local listener read and six SSH hash/
  directive reads, with individual timestamps and output hashes. Preliminary
  inspection also performed one listener read and four SSH directory/
  directive reads. There was no nginx test/reload, lock, service action,
  DB query, HTTP request, source/body/object read, or private-key output.
- No evidence currently proves that all public, LAN and direct paths for
  the privileged repair endpoint can be closed with existing controls.
  An administrator promise plus one Thread.print sample is only auxiliary
  evidence, not a barrier against subsequent requests.

The next narrow maintenance-design checkpoint is a read-only inventory of
actual ingress/bind paths and available maintenance controls. Any solution
must reject relevant new requests, let in-flight work finish naturally,
coordinate the background readers and standard task admissions, and
restore the original access paths with auditable bounded exit. Do not
implement or operate a broad firewall/global-lock/JVM-injection workaround
under this script-only candidate. Current judgment remains **NO_FORMAL_GO**.

Seven legacy RUNNING migrations and B224 remain HOLD. Successful A10
repairs and any future successful C3 data must never be reverted by an
application rollback. C3 formal content acceptance remains pending.
