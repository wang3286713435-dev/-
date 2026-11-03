# NAS Copy Cleanup Application Checkpoint

Status: `PARTIAL_CANDIDATE / NOT_RELEASED / NO_DELETION_AUTHORITY`.

Base: `ee774c4e3f358e38bffb4c8c5c4463868a1820c4`. Checkout: `/Users/vc/.codex/worktrees/nas-authoritative-v106-20261020/数字化交付平台`, branch `codex/nas-intake-cleanup-union-20261103`. Main owns the source/index; other owners have ended their scoped edits. This checkpoint does not claim a final uniform build or two-Worker integration acceptance.

## Implemented Slices

- PlanWriter obtains server-owned physical/source snapshots, audit and key reservation in a short READ_COMMITTED transaction. ID-only retained references handle missing metadata without fabricating a strict Target; existing ownership is rechecked. Different concurrent idempotency keys cannot reserve the same key twice.
- Access rechecks the current superadministrator and project. Write admission requires the same DataSource and current short READ_COMMITTED transaction, locks authorization mutex/project/user first, and makes caught authorization failure roll back the caller.
- Preparation validates ownership of the complete requested set before NAS/SDK I/O, then acquires actual content-proof handles and object observations outside SQL. The same-jdbc factory constructs its SQL collaborators. Audit/authorization/snapshot failure rolls back creation. Unknown commit or post-commit close/read failure requires readback, never a second automatic creation.
- VerifiedNasProof invalidation is separate from descriptor closure. A failed SQL snapshot check revokes evidence immediately but does not close NAS resources inside a transaction. The owning orchestration closes explicitly after the transaction.
- ItemLedger owns intent/fence, fresh source/reference checks, lease CAS, exact absence confirmation, tombstone and audit. ItemExecutor does NAS/SDK work outside SQL; uncertain outcomes retain intent and require readback/recovery.
- CommandApplication/Reader implement bounded execute/pause/retry and strict durable receipt decoding. Replaying a command does not select a second batch. RETRY supports only original DELETE_REQUESTED/OUTCOME_UNKNOWN intents; arbitrary FAILED items without intent are explicitly unsupported, not converted into READY work.
- MinioAdapter uses the shared maintenance gate, exact-version operations, full hash verification, and independent exact HEAD/bounded GET for absence. Its one-shot deadline closer waits for actual callback exit, not Future cancellation, before releasing work admission.
- Public application facade composes preparation, safe plan reads and command calls, with default-off/profile guards, administrator-before-private-project resolution, shared gate and core audit mapping. Public DTOs exclude physical locations and internal command IDs. No controller has been registered yet.

## Actual Evidence, Not A Summed Acceptance Total

| Slice | Actual result | Boundary |
| --- | --- | --- |
| PlanWriter | 69 H2 tests; 10/10 real MySQL | Fresh 112 migrations to V115; exact owned schema dropped and container stopped |
| ItemLedger | 30 H2; 5 real MySQL | No actual SDK/NAS |
| ItemExecutor | 27/27 | Real H2 transactions with explicit source/object/ledger doubles |
| Access | 7/7 | H2/mocked shared authorization |
| Preparation/Reader/Proof | 58/58 | 22 preparation/reader + 36 proof; H2, content/SDK doubles |
| CommandApplication/Reader | 25/25 | 10 application + 15 reader; no real successful deletion/recovery chain |
| MinioAdapter/deadline | 28/28 | Mock SDK and real callback latches, no real MinIO |
| Public DTO inputs | 4/4 | Bean validation and safe response shape |
| Facade guards | 3/3 | Default-off, administrator-before-SQL and closed command gate |

The figures overlap dependencies and must not be added to imply an end-to-end total. No final reactor/MySQL/HTTP/SDK acceptance was run after composing these slices.

Evidence roots:

- `/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/cleanup-plan-preparation-20261103/HANDOFF.md`.
- `/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/cleanup-item-ledger-20261103/HANDOFF.md`.
- `/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/cleanup-item-executor-20261103-v2/HANDOFF.md`.
- `/tmp/nas-plan-writer-window-20261103-0218/window-receipt.json` (the stop acknowledgement exception is preserved; independent state verification confirmed exit 0, no OOM, zero remaining owned schema/connections/transactions).
- `/tmp/nas-cleanup-deadline-20261103/receipt.json` and `green-final-owner-loss.log`.
- `/Users/vc/.codex/tmp/nas-cleanup-command-20261103.8gjHOS/final-focused.log`.
- `/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/cleanup-dto-20261103/fb1b7bd9e24b/result.json`.
- `/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/cleanup-service-20261103/6adacaf7b7e7/result.json`.

## Required Next Work

1. The final core maintenance product `d3ecc2a00e4e5c3d4b29ba9461c3ae420e403ed8` has now been exactly cherry-picked after the cleanup checkpoint as `5767a96`; all eleven product files applied without conflict. This is source integration only: a uniform build and runtime acceptance of the combined tree have not run. The independently tested core JAR must not be relabeled as a cleanup-enabled combined JAR.
2. Review the complete composed source and safe facade/audit wiring. Add the real conditional no-store controller, runtime OpenAPI and generated-contract checks. Do not publish empty routes or serialize internal Stored/Target records.
3. Run a full clean reactor and real MySQL fresh/upgrade/rollback tests on the uniform source. V115 remains an unpublished cleanup migration; preserve all earlier SQL hashes and include real V114 reference guards.
4. Execute a new isolated HTTP/MySQL/versioned-MinIO/NAS fixture through prepare, exact READY deletion, original-intent retry, pause, revoked permission, late lease, unknown reply and actual descriptor/callback exit. Preserve other versions and source bytes.
5. Resolve historical physical-version coverage before claiming useful space reclamation. A formal read-only aggregate found 98,805 NAS-origin OBJECT_STORED rows with zero recorded named physical versions. Current strict policy retains these rows. Server metadata discovery and any recovery policy need separate proof; never treat SQL NULL or the literal string `null` as a fabricated named version, nor relax deletion safeguards to obtain a passing result.
6. Formal release, migration, enablement and actual deletion remain separate controlled decisions. No formal files, objects, queue or Worker state were changed by this checkpoint.

The agreed scope is first all-type project initialization/objectification plus safe obsolete-copy cleanup. A constant all-type incremental NAS synchronization scheduler was not added. Frontend experience acceptance belongs to the human user; necessary API/data/Worker safety checks still belong to main.
