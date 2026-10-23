# NAS Initialization P2A: Durable Run Core

Date: 2026-10-23
Base: `2d956d080057cf0c3d0aa2c81eb42362a3875e2c`.
Scope: the first persistence/orchestration component of approved P2.
Verdict: P2A_ISOLATED_PASS / P2_IN_PROGRESS / NOT_RELEASED.

## Objects And Relationships

V108 adds only three tables, without rewriting project/file/object data:

- One `data_nas_initialization_roots` anchor per existing project. It references
  the existing NAS mapping, captures its path digest, root-identity digest and
  rules version, and allocates monotonically increasing generations. No root
  path is returned to a client.
- Many `data_nas_initialization_runs` per anchor. Each has opaque identity,
  immutable source/rules snapshots, a hashed idempotency key and request digest,
  durable phase/counters/cursor, row version and a fenced lease. A generated
  nullable unique active-project key allows only one QUEUED/RUNNING/PAUSED run
  per project. Cancelled history remains intact but releases that slot.
- Append-only `data_nas_initialization_events` records each accepted run-row
  version exactly once. Safe status/phase/count snapshots are retained, but no
  path, cursor, lease credential or storage locator enters event JSON. Operator
  registration/start/cancel/resume also use the existing core audit service in
  the same transaction.

These are preparation/orchestration records for the same shared backend, not
a Collab/mobile file mirror. Existing members, contracts, shares, revisions,
READY packages, file rows and object references are not rewritten.

SQL: `V108__nas_project_initialization_runs.sql`.
SQL SHA-256: `35013850f28dd24182144e3216752b8483b8796af28f78c725e55778b36eb3a1`.
V107 remains byte-identical to its accepted P1 value. Formal is still V106;
future integration must execute V106->V107->V108, not skip V107. These are
candidate allocations and must be rechecked before any release.

## State, Authorization And Fencing

The component defaults OFF via `delivery.nas.initialization.enabled=false`.
There is no scheduler, startup discovery, physical NAS access, object upload,
public controller or new externally callable route in this subtask.

`register` is an internal entry point for the later server-owned discovery and
preflight adapter. It accepts an already-authorized existing project/mapping
and a trusted proof digest, not a client path. P2A does not itself prove a
physical NAS directory's identity. Changed mapping paths, mappings from another
project, disabled mappings and mismatched proof/rules are rejected.
Controlled anchor rebinding after a new physical proof is a P2 follow-up;
registration deliberately cannot overwrite an existing source proof.
Physical root-to-project uniqueness and rename resolution also belong to that
admission adapter. Do not expose `register` as a route accepting client-supplied
proof digests. A later rebind must fence the old generation before accepting
work against a changed source.

All reads and writes recheck active company account, SUPER_ADMIN and active
project/mapping scope using the existing authorization locks. Lock order is
the shared super-admin mutex, active project, company user, mapping, then run
anchor; the role is checked again while locked. New transactions have a
15-second budget. Joining an outer transaction requires explicitly declared,
non-read-only READ_COMMITTED isolation; an older repeatable-read snapshot
cannot bypass a newly revoked role. A valid outer coordinator's own deadline
applies when joining it. An archived project or revoked admin cannot continue
a lease.

Repeated exact start requests return the original run without another event
or start audit. Reusing the key with another request fails. Starting a new
generation requires the expected anchor row version and an empty active slot.
Cancellation preserves phase/counters/cursor and invalidates the lease.
Resume reuses the same run/generation only while it is still the latest
unpublished generation; a superseded generation cannot return to service.

Internal leases contain a random capability whose digest alone is stored.
Raw capability values are omitted from JSON and redacted from `toString`.
Claim increments lease epoch and row version. Checkpoints require project,
run, original authorized operator, epoch, token digest, exact row version and
unexpired database-clock lease. Accepted checkpoints renew for 60 seconds.
Expired/replaced capabilities, stale row versions and old generations fail
closed; compare-and-swap and event insertion are in one transaction.

Only the same or immediately next phase is accepted, with bounded,
non-regressing durable counters. Eligible/excluded/waiting are disjoint subsets
of observed; problem is a subset of eligible. There is no invented percentage.
SWITCH/HEALTHY are reserved contract states: ordinary checkpoints cannot enter
them. Actual directory-manifest publication and project-view switching await
P4 proof and cannot be faked by a counter update.

## Reproduction And Evidence

```bash
/bin/bash scripts/dev/check-nas-initialization-state-isolated.sh
```

The runner requires local Unix-socket Docker and already-present MySQL 8.0.39
and 8.4 images. It uses run-labeled containers, empty test-root credentials on
random loopback ports, random schemas, and no production config. It refuses
port 3306, non-loopback JDBC, unsupported MySQL versions and DOCKER_HOST
overrides. Test teardown drops only its random schemas; EXIT removes only
containers successfully created by that invocation, including their volumes.

The 13 real-MySQL cases cover consecutive V106->V107->V108 and fresh V1->V108,
historical checksum/data preservation, repeat migration, idempotent registration
and start, ten concurrent starts and the actual unique active-project key,
cancel/resume checkpoints, expired/replaced leases, mapping drift, safe audit,
injected audit/event failure with full rollback, stale generation, cross-project
handles, disabled feature, admin removal/account disable, archived project and
disabled mapping, paused-run self-slot resume, and outer isolation admission.
Two policy tests cover legal progress and invalid bounds,
regression, phase skipping and unwired publication.

P1's locator test helper is pinned to V107 rather than silently extending its
test target to every later migration. Its original seven locator assertions
remain intact; V108 has its own fresh/upgrade tests.

Full regression also exposed a P1 test-projection defect: extracting file IDs
discarded the production `STRAIGHT_JOIN` modifier, so the comparison query
could time out despite unchanged business predicates. A new red/green unit
test requires the complete relation and join strategy to remain intact.
Only that test helper changed, not product SQL, result expectations, safety
filters or time budgets. Re-executed scale tests passed on both engines;
the 1,000-file statistics measurements were 754/638/629 ms on 8.0.39 and
547/574/444 ms on 8.4.10, with exact membership/count/priority agreement.

An earlier full run hit an existing BIM fake-process cleanup deadline (one
second), reporting CONTAINER_CONTROL_FAILED instead of PROCESS_FAILED. Its
unchanged 55-test class passed on focused rerun. The original failed full
logs are retained, not discarded; no BIM code, assertions or skip flags were
changed to bypass it. The final full-run result is recorded separately below.

Private evidence:
`/Users/vc/.zhuoyu-delivery/acceptance/nas-initialization-p2a-20261023/`.
Red/green logs retain the observed missing feature/migration, repeated-audit,
mapping drift, lease renewal and durable-audit failures before each fix.

## Final Verification

- MySQL 8.0.39 and 8.4: each 13/13 real-database cases plus 2/2 policy tests,
  failures/errors/skips all zero. Final runner evidence is
  `combined-isolated-run-final/`; earlier attempts and red/green logs remain.
- Complete offline `clean package`: all 10 reactor entries SUCCESS; 3,446
  tests, failures=0, errors=0, conditional skips=160. P1 locator/scale and P2A
  real-database tests were enabled together. External-service skips are not
  represented as full NAS/MinIO/ClamAV/HTTP acceptance.
- Final complete build: 4 minutes 28 seconds;
  `backend-clean-package-final.log`. XML evidence:
  `full-build-state-tests.xml`, `full-build-candidate-tests.xml`.
- Final P1 snapshot statistics: 926 ms; 1,000-file workload 693/743/605 ms;
  exact file membership, project counts and priorities agree. The original
  query timeouts and first two failed complete logs are retained separately.
- Source-baseline gate unit tests: 17/17. Final clean-commit admission is
  saved as `source-baseline-gate.json` after commit.
- Candidate JAR SHA-256:
  `b44a23a9cee91f6614d69345851dfb005419d634b76c908e5ff3adac11d92b8b`.
  Read-only preserved artifact: private evidence directory
  `nas-initialization-state-v108.jar`.
- Invalid options and forbidden DOCKER_HOST early exits fail clearly without
  an unbound-variable cleanup error on macOS Bash 3.2.
- All owned schemas were verified absent. Both runner-created engines and
  both separately created scale-test engines were removed with their own
  disposable volumes. No formal container or object-store object was removed.

Product source was frozen for the final complete build; only evidence and
plan documentation were finalized afterward. This is an isolated development
candidate, not an immutable formal release approval.

V108 contains three MySQL CREATE statements, not transactional business DDL.
Formal admission still requires metadata-lock/partial-DDL failure planning in
P7/P8 and a separately authorized repair if one is ever needed. P2A does not
authorize executing or repairing this migration on the formal database.

## Not Yet Delivered

P2 is not complete. Server-owned NAS root discovery/preflight, public management
routes, real-employee administrator selection/admin-only onboarding, idempotent
Collab/root/default-role provisioning, runtime OpenAPI/generated TypeScript
and authenticated 18184 HTTP acceptance remain P2 follow-ups. These DTO records
are not yet a frozen externally consumable route contract; no consumer backport
is authorized on the strength of P2A alone.

P3 inventory/reconciliation, P4 verified objectification/manifest switching,
P5 ongoing sync/automatic repair/problem pool, P6 DataHub UI and P7/P8 sustained
acceptance/release are not implemented by this component. It does not initialize
all real projects, clear a problem pool, or start any formal worker.

## Formal Read-Only Recheck

8080 PID 17076, health UP; original formal JAR SHA-256
`5da4d44f6758f458b05d0933044a20f568133a698cedadb6bafeb64cfc981b72`;
Flyway V106/failed=0; Autopilot RUNNING;
BIM jobs/attempts/artifact sets/READY = 4/11/4/4. Formal P2A table count is zero.
No formal migration, service/config change, queue command, NAS mutation or
object-store write/delete was performed. Normal existing Autopilot/audit
activity was not frozen or claimed to be globally unchanged.
