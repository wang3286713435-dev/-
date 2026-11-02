# Cleanup Command Admission Slice

Status: implementation slice only; NOT_RELEASED. No cleanup endpoint, scheduler or formal deletion was enabled.

## Scope

`JdbcNasCopyCleanupCommandLedger` is a package-private SQL-only collaborator, not a registered application service. It admits one bounded command owner per plan, persists idempotency and safe command receipts, and fences expired owners. Authorization, audit, reference/source proofs, per-item admission and SDK orchestration still belong to the pending application slice.

The unapplied V115 candidate adds the plan execution command, epoch, private token and expiry. Its composite foreign key requires that the execution command belongs to the same plan. No applied migration was edited. V115 is still unfrozen: C does not yet include W3's real V114 and its content-evidence reference guard, so this result is not complete fresh-chain acceptance.

## Behavior

- A plan row lock serializes commands across independent connections. Replaying the same request returns the existing command without issuing another lease or batch.
- Request/manifest/version mismatches, oversized batches, terminal plans and active owners fail closed.
- Only an explicit RETRY may replace an expired command owner. The old command is marked failed; item identities, deletion intents and physical-key fences are not cleared or retargeted.
- PAUSE persists its own safe receipt, blocks new claims and preserves an already-owned operation for finalization. Owner completion preserves PAUSED rather than silently resuming.
- Plan expiry does not prevent inspection/finalization of an old intent, but no new SDK DELETE may be admitted after expiry.
- All mutations require an actual READ_COMMITTED transaction. Completion and its receipt roll back with the caller's audit transaction.
- Lease serialization and `toString` are redacted. No locator, object version, token or credentials appear in safe receipts.

The intended application lock order is plan, project, file, all source rows for the file, frozen mapping, deterministically ordered physical-key fences, object tuples, then reference/intent/audit checks. NAS and SDK I/O must occur outside these transactions. This slice does not claim to have completed that orchestration.

## Red/Green Evidence

Initial test failures were retained for missing command admission, duplicate ownership, stale versions, manifest mismatch, expiry, oversized batches, lease validation, explicit recovery, pause, terminal plans, delete-after-expiry, completion, and pause receipts.

Two intermediate regressions were corrected without weakening assertions: argument validation initially changed the stale-version error, and the terminal-state guard initially masked the active-owner error. A concurrent proof build also observed an incremental class/test mismatch while this class was evolving; it was a compilation timing issue, not a proof test failure. Subsequent focused execution uses a private output directory rather than shared Maven targets.

Final verification:

- Command ledger: 17 actual JUnit tests, 0 failures, 0 errors, 0 skips. H2 transaction/concurrency semantics are not represented as MySQL certification.
- Actual MySQL 8.4.10: 36 tests, 0 failures, 0 errors, 0 skips. This reruns the existing 32 SQL guard tests plus four command tests: ten independent concurrent connections yield one command/lease, rollback removes authority, pause stores a JSON object without claiming an item, and cross-plan command borrowing is rejected by the database FK.
- The 17 tests were compiled/executed with Java 21 and the actual JUnit launcher using the repository's resolved dependency classpath. The MySQL test reads the current candidate migration directory, not stale target resources. No Flyway ignore/out-of-order option was used.
- This is not a full backend build, HTTP acceptance, NAS source proof or object deletion acceptance.

## Reproduction And Isolation

Local evidence directory:

`/Users/vc/.zhuoyu-delivery/acceptance/nas-copy-command-ledger-20261102`

Its `run-focused.sh` compiles only the ledger/test into its own classes directory. `run-mysql.sh` validates the exact disposable container ID, ownership label, loopback port and database UUID before running. It uses a new random schema per run and verifies those test schemas have been dropped.

Owned MySQL identity: `77bab6217594c1d8b7795ec161f51c0158405664253f1f7d279d4c8b54e4f99b`, label `com.zhuoyu.acceptance.owner=main-nas-large-20261102`, `127.0.0.1:60382`, UUID `ff4520a3-d6c8-11f1-bf5c-66c9a5c1c5c3`. This is the main-owned V114 acceptance container, not formal MySQL. Its retained runtime schema is separate from the dropped command-test schemas.

Logs: `/tmp/nas-cleanup-command-ledger-final-focused.log` and `/tmp/nas-cleanup-command-ledger-final-mysql.log`. No SDK call, NAS file write, formal database migration, formal queue change or Worker start occurred in this slice.

## Remaining Gates

Plan creation and canonical manifests, per-item bounded claims and exact durable intent, current superadministrator checks, core audit, reference/NAS proof composition, deletion/independent-absence finalization, and real HTTP recovery remain pending. Before release, integrate the real V114 and its new FK guard, rerun the complete migration chain and formal-structure clone, full backend/contracts, and independent new-schema/new-prefix HTTP acceptance. A formal deletion additionally requires separately approved current manifests and proven NAS regeneration.
