# NAS Authoritative Reads And Version-Copy Retirement

Status: proposal only, not implemented or approved for formal execution. No migration number is reserved. This does not widen the current exact-version cleanup guard.

## Evidence And Constraint

The current formal read-only aggregate found 98,807 active NAS-origin MINIO object rows, all with NULL named physical versions and all referenced by at least one file-object-version row. Their logical size sum is 1,311,571,189,393 bytes; this is not measured disk usage or reclaimable space. The current orphan-copy admission is zero at a necessary reference gate.

NAS remains the authority for employees' current folders/files. The database preserves identities, permissions, directory/index and version relationships. A MINIO object referenced by an immutable historical version is currently a version reserve, not merely a disposable hot cache.

There is a hard limitation: a mutable NAS path cannot by itself preserve an immutable historical version. Employees can replace a file directly over SMB between scans. If its sole fixed MINIO copy has already been deleted, the previous bytes cannot be reconstructed merely from a checksum or a database row. A pinned read proves bytes during that read; it does not make tomorrow's path immutable. A metadata transaction/key fence is not a global NAS write lock.

Therefore a safe solution must retain at least one durable immutable copy for every version promised to remain readable, unless a separately verified immutable NAS snapshot/archive supplies that exact content.

## Options

### A. Recommended First: Current NAS Reads + Minimal Immutable Version Reserve

Current file reads can prefer a server-verified NAS binding while preserving fixed version identity. MINIO remains the fallback/version reserve, with hot-cache status separate from durable-retention status. Deduplicate genuinely identical immutable copies within the same project after exact content proof, retaining one canonical copy and retiring only redundant references/copies.

This preserves history without depending on new NAS capabilities. It may release duplicate space but cannot promise to release the whole logical total. First measure duplicate content groups and fan-out read-only; do not infer duplication from names, ETag or checksum metadata alone. Cross-project deduplication is excluded from the first scope.

### B. Conditional: Immutable NAS Snapshot As The Version Reserve

If NAS already offers read-only snapshots with stable version handles, retained lifetime and access guarantees, bind historical versions to those exact snapshot identities after full content verification. MINIO may then be a removable hot copy of that immutable version.

Snapshot availability is currently unproven. Live paths, ordinary backups without guaranteed restore/read access, and a dated folder name are not substitutes. The platform must not change NAS source files or silently configure snapshots. Snapshot administration/retention requires a separately confirmed operating policy.

### C. Conditional: Dedicated Immutable Cold Archive

Move a version reserve to a durable archive with explicit retention and successful readback before retiring its MINIO reference. The existing 200-GiB deletable COS cache must not be relabeled as permanent version storage: its quota/eviction contract is incompatible. Storage cost, data location and archive lifecycle need separate approval. Moving bytes elsewhere is not deletion of the company's only historical copy.

Discarding version rows/history or pointing every version to the live NAS path is not an option under the required readable-history boundary.

## Minimal Staged Implementation For A

1. **Read-only classification.** Count version-content groups, current/historical readers, same-project duplicate SHA/size groups, existing physical-version evidence and durable-copy count. Report unknown/incomplete groups explicitly. No prepare or mutation is necessary for this discovery.
2. **Shared fixed-version resolver.** Introduce an additive provider-neutral content-binding boundary used by DataHub, Collab and mobile. Public file/revision/opaque IDs and permissions remain unchanged. Every read resolves the requested fixed checksum/size, not a mutable latest pointer. A changed or ambiguous NAS binding fails closed or uses the exact immutable reserve; it never serves different bytes as the old revision.
3. **NAS-current preference canary.** Verify a small same-project sample through ordinary read/preview/download/Range paths. Test rename/move, partial write, deletion, concurrent replacement and permission revocation. Preserve the existing MINIO references throughout this phase. This is reversible by selecting the existing reserve, not by rewriting NAS.
4. **Canonical reserve selection.** For duplicate copies only, prove complete bytes, actual named version, size/checksum/ETag and source ownership. Select a same-project immutable canonical reserve. Existing file/revision/object-version identities remain; all current/history/share/preview/task/BIM/content-evidence consumers must be reviewed before changing the private storage binding. Active lease/publication/unknown cleanup outcome blocks retirement.
5. **Audited reference retirement.** A short SQL transaction under current authorization and the shared key/source locks moves the live content binding to the proven reserve, records old/new binding provenance and increments a content-binding epoch. Historical business rows are not deleted. Any schema change to make a legacy MINIO FK optional must follow a compatibility release; it is not a manual NULL update. Old signed tickets must either remain bound to valid immutable bytes or be explicitly invalidated/reissued, never silently redirected.
6. **Ordinary strict cleanup.** Only after no business reference remains and compatibility/rollback/readback gates pass can a redundant MINIO object enter the existing exact-version cleanup service. It still needs real named identity, fresh NAS proof, terminal provenance and an approved immutable manifest. No exception is added for an object merely because a source is marked NAS. Any audit/provenance table introduced later must have an explicit reviewed retention classification, not an unrecognized reference loophole.

For B/C, the canonical reserve is a separately proven immutable snapshot/archive instead of a retained MINIO copy. The same read-resolver and retirement transaction boundaries apply.

## Required Gates

- Preserve file/revision/version IDs, permissions, audit history, fixed-version public shares and all still-valid model/content references.
- Current NAS changes create a new version after stable full-content observation; they do not rewrite old version bytes or turn old history into the new path.
- All three clients use the same backend resolver. No client stores NAS/MinIO locations or invents fallback rules.
- Complete GET/hash, HEAD/Range, preview and representative ordinary employee workflows must pass before and after canary retirement. Metadata equality alone is not acceptance.
- Duplicate/concurrent retirement, revoked authority, source replacement, partial migration, receipt failure and unknown outcome must be atomic/fail-closed.
- No NAS writes/deletes, no business-version deletion, no automatic BIM activation and no batch scope growth.
- Before physical deletion, rollback can restore the previous private binding while its exact object is retained. After exact-version deletion, the old physical version cannot be promised restorable; regeneration creates a new audited object/version identity. Retain a compatible rollback application and a reversible canary interval before deletion approval.

## Product Decision Needed Later

Choose whether historical versions are guaranteed for a defined lifetime, and whether a verified immutable NAS snapshot service exists. Until that is confirmed, use A and retain the minimum durable reserve; hot copies may be optional, the only immutable copy is not. The next authorized batch should begin with read-only duplicate/reserve classification and the additive resolver design, not a bulk MINIO purge or clearing MySQL.
