# NAS Initialization P1: Locator Lifecycle

Date: 2026-10-20
Verdict: LOCATOR_SUBTASK_ISOLATED_PASS / P1_IN_PROGRESS / NOT_RELEASED.

## Adopted Source

Base: recovered V106 `07705abda55a55e1b07dd8b1fe9d530319fdd3e1`.
User adoption record: `v106-development-baseline-adoption-20261020.json`.
Adoption SHA-256: `dcf3c271ed0e9307b3a38b65a5a409e7eec703e2f00bdfb99c6f52bf1863bce7`.
New commits before this product change: `6961830 -> 649bd8f`.
The protected shared old main and the frozen recovery branch were not modified.

## Reproduction And Fix

The real MySQL 8.0.39 test first reproduced a duplicate-key failure on
`uk_file_source_binding_locator_token`. A retired historical binding still had
`deleted=0/delete_token=0`, while its file was soft-deleted; the scanner correctly
could not use that file, but could not bind a new file at the locator either.

V107 replaces only locator ownership semantics: a generated, nullable current
locator digest is unique per project/mapping for non-retired, non-deleted
bindings. Retired/deleted bindings retain their original locator, identity,
row version, snapshots and history, but do not own the current locator.
The independent file-identity key and all foreign keys are retained. There is
no DELETE, UPDATE, INSERT IGNORE or disabled constraint in the migration.
One atomic ALTER installs the new unique key and history lookup index before
removing the old key. Metadata lock waiting is bounded to 15 seconds.

Source observation and its compare-and-swap update now exclude retired
bindings. A second red test proved the old code reactivated a retired binding
whose legacy file row was still visible; that test is now green.

This does not implement proof-based relocation or resurrect historical assets.
Those remain explicit reconciliation operations requiring stable identity/content
evidence in the later NAS inventory/reconciliation work.

## Migration Admission

Read-only formal check: MySQL 8.0.39, Flyway V106/failed=0. Adopted source has
all 103 formal migration files with identical names and bytes. V107 was unused
at this check and is allocated only to this unpublished candidate; recheck
version occupancy before any future integration/release.

- SQL: `V107__nas_source_locator_lifecycle.sql`.
- SQL SHA-256: `1c5b84148d9b8091cfc8acd4fffb359d9143cf0e0ccdea9db549c08d66b793ab`.
- Formal active-locator conflict groups under the proposed key: 0.
- Existing non-deleted retired bindings: 5,936; all 5,936 join soft-deleted
  files. This is a read-only count, not a repair or a problem-pool count.
- No formal migration was attempted.

## Tests

- Source-baseline gate: 17/17; explicit adopted-reconstruction verdict,
  no historical-ancestry claim. Wrong/missing pins, modified receipts, source
  inventory mismatch, unrelated ancestry and dirty worktrees fail closed.
- MySQL 8.0.39: 7/7, zero skips.
- MySQL 8.4: 7/7, zero skips.
- Both engines execute fresh V1->V107 and populated V106->V107; executed
  historical checksums remain unchanged; repeated startup executes zero migrations.
- Tests cover retired-path reuse with unchanged historical rows; refusing
  retired reactivation; current-locator duplicate rejection; full transaction
  rollback; two concurrent claims with one winner and no loser file; equal
  content at two present paths retaining distinct identities; historical restore
  unable to steal a current locator.
- Complete offline clean package: all 10 modules SUCCESS; 3,423 tests,
  failures=0/errors=0/conditional skips=160. The skipped external-service tests
  are not claimed as live NAS/MinIO/COS end-to-end acceptance.
- No shared DTO/OpenAPI or client code changes in this product subtask.

Build JAR SHA-256:
`f3b7446a13835bae8bb86dbf781cf02861208d7cefdf3d4ff5435a6094720d00`.
Preserved read-only candidate:
`/Users/vc/.zhuoyu-delivery/acceptance/nas-authoritative-p1-20261020/nas-source-locator-v107.jar`.
This is not a production release artifact approval.

## Reproduction And Cleanup

From this checkout:

```bash
/bin/bash scripts/dev/check-nas-source-locator-isolated.sh
```

The script uses only local Unix-socket Docker, already-present MySQL 8.0.39/8.4
images, new run-labeled containers and random loopback ports. It does not load
formal credentials/config or connect to formal MySQL. The test refuses the
default MySQL port and creates only random `nas_p1_` schemas in those containers.
Both engine schemas are dropped after testing. EXIT removes only the containers
successfully created by that invocation, including their disposable volumes.
An early-failure test rejects a DOCKER_HOST override without an unbound-variable
cleanup error on macOS Bash 3.2.

Private persistent evidence:
`/Users/vc/.zhuoyu-delivery/acceptance/nas-authoritative-p1-20261020/`:
`backend-clean-package.log`, `mysql8039-locator-tests.xml`,
`mysql84-locator-tests.xml` and the read-only JAR. The runner prints its own
private temporary log directory. No real credentials are embedded in fixtures.

## Production Boundary And Remaining Work

Read-only observations: 8080 PID 17076, health UP, original V106 JAR;
Flyway V106/failed=0; BIM jobs/attempts/artifactSets/READY=4/11/4/4;
Autopilot RUNNING. NAS root is readable (34 raw top-level directories),
MinIO live health HTTP 200. Raw directory count is not full project admission,
initialization, or proof that all NAS files align with objects.

No service/configuration restart, formal DB write, NAS mutation, object-store
write/delete, queue operation or BIM execution occurred. Normal existing
Autopilot/audit activity is not represented as globally frozen.

P1 candidate-statistics query optimization, realistic scale equivalence/performance
and metadata-lock tests remain open. P2-P8 initialization, continuous sync,
automatic repair/problem pool, UI and long-running E2E acceptance are not complete.
Do not publish this subtask independently as a finished NAS initialization batch.
