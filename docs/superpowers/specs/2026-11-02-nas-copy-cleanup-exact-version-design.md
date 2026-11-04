# Exact-Version NAS Copy Cleanup

Status: implementation design for the existing authorized cleanup scope; NOT_RELEASED.

Requirements source: `handoff/project-file-manager/minio-copy-cleanup-plan-20261102.md`. This increment does not authorize a formal deployment, migration or deletion. It adds no maintenance menu, periodic reconciliation or BIM execution capability.

## Decision

The existing upload/derivative cleanup helpers have different ownership and version semantics. The older V135/V136 private initialization compensation branch is not a historical business-object garbage collector and is not replayed wholesale.

Implement a separate, default-off bounded application service using the existing authorization, audit, source verifier and MinIO configuration. A process-only publication lock is insufficient for independent JVMs. A database key fence serializes all current direct-object and physical-locator reference writers with cleanup. No database transaction spans object-storage or NAS I/O.

Unfrozen candidate migration V115 follows the unpublished V110-V113 chain and the separately owned large-file V114. V114 is currently absent in the C slice; no executable placeholder is installed, and full fresh acceptance is deferred until its integration. V115 contains cleanup plans, immutable private item snapshots, idempotent command receipts and physical-key fences. Existing migrations are unchanged. Any runtime reference/schema mismatch disables deletion rather than treating an unknown reference as absent.

## Scope And Proof

- Only MINIO objects with NAS provenance, exact non-null physical version IDs, immutable size/checksum/ETag identity and an attributable terminal migration may qualify.
- Current, inactive, soft-deleted, historical, recycled, shared, preview, avatar, workspace, upload, task and BIM references all retain the object. No state filter erases a historical reference.
- A terminal migration is provenance, not a business reference exemption in general. All such rows must agree on the same project/file/source identity; no pending/running migration may exist. Other execution/task references conservatively retain the object.
- Any other ledger row at the same key conservatively retains the candidate. Unknown/unledgered objects are not enumerated or deleted by this API.
- The server obtains a fresh full-content proof through `NasGenerationContentSafetyVerifier`; request bodies cannot supply a trusted checksum, filesystem path or a verified flag. Source binding/size/mtime/checksum are frozen in the plan and rechecked before deletion. The descriptor remains owned until the operation ends.
- Plan and execution both inspect the exact object version. Missing/unversioned identity, provider drift, current-source drift, incomplete reference-scanner coverage or unknown outcome retains the object. NAS regeneration proof is complete content/size/SHA/stable identity evidence, distinct from antivirus coverage; NOT_SCANNED alone is not a new cleanup veto. The shared verifier continues to reject detected malicious content.

## Publication Fence

V115 installs bounded key-guard procedures and insert/update guards for the current direct foreign-key references to `data_storage_objects` and known physical locator fields. Reference writes first acquire the same per-key row lock used by cleanup. A reference committed first is seen by the final inspection; a cleanup fence committed first rejects the later reference.

The guard catalog is explicit and checked against runtime metadata. It includes mobile upload artifacts, file storage locators, delivery provider references and directory manifests as well as direct object IDs. New/unrecognized schema relationships fail closed. No prefix or bucket deletion is exposed.

The C P2 slice currently verifies exactly 22 direct storage-object foreign keys. The separately owned real V114 will add `data_file_content_evidence.storage_object_id`, binding integrity/scan evidence to current revision, revision-object, object-version, storage-object and source-binding scope. This is a known pending reference, not an ignored table: W3 owns its DDL; main owns integration of its V115 INSERT/UPDATE guards and the reference-inspector retention rule. V115 must not be frozen or released until that real FK is present, guarded and included in fresh/catalog tests. No fake V114 or missing-migration ignore rule is permitted.

Each multi-object guard freezes object ID/provider/bucket/key/physical-version tuples before acquiring key fences, deduplicates canonical MINIO/S3-compatible key aliases in binary order, locks by physical-key digest, then current-rereads the frozen tuples. Artifact-set and conversion-attempt writers use this common set guard rather than column order. This is per guard invocation, not a guarantee that arbitrary multi-row transactions or concurrent ledger rewrites can never deadlock; database aborts remain fail-closed and broader batch/retry ownership belongs to the later application slice.

Cleanup persists its intent and key fence before SDK I/O. The key remains fenced after a crash or uncertain outcome. After confirmed exact-version absence, the old object row is tombstoned and the item/audit receipt is completed in the same transaction before the key fence reopens. The old object ID and exact physical tuple cannot be resurrected. A new physical version may be registered as a new legitimate object row; raw-key references after retirement require such a live unretired row. The existing NAS mirror key is derived from project/file/checksum/name, so permanently banning the whole key would incorrectly prevent regeneration. Historical ledger and audit rows are not removed.

## Application Contract

Base path: `/api/data-steward/storage-copy-cleanup`. Every request requires a current superadministrator; sensitive responses use `no-store`. The feature is conditional on `delivery.storage.nas-copy-cleanup.enabled=true`, default false, and is unavailable in the Worker Gateway profile.

1. `POST /plans`, `Idempotency-Key`: `{projectId, storageObjectIds:[1..100 unique IDs], cutoffAt, maxDeleteBytes}`. IDs are private administration inputs, not newly exposed in employee file DTOs. The response returns only a plan handle, manifest SHA-256, row version, status, safe item handles/reasons and counts/bytes.
2. `GET /plans/{planHandle}`: safe status and per-item receipts; never bucket, key, physical version, source locator, provider credentials or SQL.
3. `POST /plans/{planHandle}:execute`, `Idempotency-Key`: `{manifestSha256, expectedRowVersion, limit:1..10}`. An explicitly requested bounded batch; no background cleanup scheduler. The server does not enlarge the frozen scope. Replaying the command does not start another batch.
4. `POST /plans/{planHandle}:pause`, same command binding: prevents new claims; an already-owned item finishes its receipt or retains its uncertain intent.
5. `POST /plans/{planHandle}:retry`, same binding: explicit recovery of uncertain/failed items using the original physical identity, current authority and a fresh source proof. An already-absent version is finalized, never replaced with deletion of the current key.

Handles use `ncp_<canonical UUID>` and `nci_<canonical UUID>`. A plan expires after 24 hours for new deletion claims, but an old persisted intent may still be inspected/finalized; expiry does not erase an uncertain fence. Plans bind the creator, project, cutoff, limits, target identities, source bindings, provider configuration digest and retained reasons into a canonical manifest.

## States And Recovery

### No-Intent Retained Re-Evaluation

A RETAINED snapshot is an immutable observation, not a permanent reservation. A new request with a new idempotency key may prepare a new immutable plan after the server re-proves the current source, physical identity, references and authority. The old plan/item and its original reason are never rewritten or deleted. Both plans retain their ordinary transactional creation audit.

Only an old RETAINED item with null intent, zero lease epoch, no lease token/expiry, no submitted/acknowledged deletion and no absence receipt is excluded from reservation/reference checks. Missing/unknown execution fields retain the object. READY, FAILED, issued/uncertain/confirmed items and an active key fence still block another plan. Existing command retry semantics do not change. This requires no V115 SQL change.

Plan: DRAFT / RUNNING / PAUSING / PAUSED / COMPLETED / COMPLETED_WITH_ISSUES.

Item: READY / RETAINED / DELETE_REQUESTED / OUTCOME_UNKNOWN / ABSENT_CONFIRMED / FAILED.

Intent, fence and audit are committed atomically. DELETE always carries the exact version ID. A successful request is not an absence receipt: independent exact HEAD plus bounded exact GET must confirm absence. A lost DELETE reply or database receipt failure preserves the intent/fence. Recovery inspects that same version and either finalizes absence, retries only the same exact target with a fresh proof, or retains it for review. Logical freed bytes count each confirmed physical version once, not retained items, delete markers or duplicate requests.

## Validation And Release Gates

Incremental red/green tests cover scope/manifest tampering, any historical reference, cross-project provenance, missing versions, stale proofs, alias keys, ten-way idempotence, new-reference races, pause, uncertain delete replies and receipt failures. Real isolated MySQL 8.0.39/8.4 fresh/upgrade and versioned MinIO tests preserve other versions and NAS bytes. Independent acceptance uses a new schema/bucket/project, not the retained A/B/C/D fixture baseline.

The F3 intake rollout also needs an explicit legacy executor ownership/drain gate. That gate must prove old Autopilot/queue selection for the target project cannot overlap a new intake generation; this cleanup API does not silently pause, delete or rewrite old jobs.

Formal deletion additionally requires a current approved manifest and current real NAS regeneration proof. The newly passed bounded SMB compatibility check is not a full-NAS inventory or a deletion list. No estimated object count or expected reclaimable byte total is asserted.
