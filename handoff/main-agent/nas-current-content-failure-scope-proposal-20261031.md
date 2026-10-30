# C content generation recovery: source review and proposed boundary

Status: **NARROW_IMPLEMENTATION_IN_PROGRESS / NOT_RELEASED**.
The human subsequently directed main not to remain overly conservative and
to complete availability repairs promptly. Main is proceeding with the
recommended narrow rule rather than requesting the same scope again.

Base: `51cc0ab53251a9d46a3b092f7af263a36edfaaab`, the completed A release
archive. Work stays on the separate branch
`codex/nas-content-generation-recovery-20261031` in the owned checkout.
The shared main checkout and all formal processes/configuration remain out
of scope. The A governance window must not drift.

## Existing approved objective

`docs/superpowers/specs/2026-10-08-nas-authoritative-project-initialization-design.md`
requires new immutable versions for NAS content changes, historical audit
preservation, and current-version-scoped failure management. The C finding
violates this objective; the implementation must not clear old failures or
use a one-off objectification to disguise a continuing discovery defect.

The governance source audit identifies project512/files103588,103589,103590
as stable CONTENT_CHANGE_READY with respectively 4/3/2 old FAILED migration
rows followed by a COMPLETED row. These are dated observations, not fresh
formal content/byte verification by main.

## Confirmed source defect

Both authoritative candidate paths require changes together:

1. `StorageMigrationApplicationService.autopilotCandidateStats` uses
   NOT EXISTS over every undeleted PENDING/RUNNING/FAILED migration for a file.
2. `autopilotCandidateRows` independently aggregates all migration history
   into pending_or_failed/failed and excludes any match.

A fix only to one path would either hide the candidate from scheduling or
give statistics that cannot be executed. Existing queue-failure/circuit,
project authorization, complete scan, stable source and publication CAS
guards must remain effective.

Migration history (`data_object_migration_tasks`, V28/V29) records file,
project, source path/URI digests, providers, status, target object, and
timestamps. It does **not** record a complete immutable source-generation
snapshot on every row. A blanket comparison of migration timestamps to
binding.updated_at or row_version cannot prove different content generations.

Queue items have source_binding_id plus size/mtime/path/row-version snapshots
since V60. Their `migration_task_id` references a **batch** in
`data_object_migration_task_batches`, not the per-file migration ID. Any
lineage join must include batch, project and file; direct item-to-migration-ID
joins would be incorrect. V60 also backfilled legacy item snapshots from
the then-current binding, so that backfill alone is not proof of the original
historical attempt's source content.

## Proposed narrow approach

No history update, deletion, retry counter reset, or changed status is proposed.
Candidate selection should distinguish unresolved work from a failure that
has been positively superseded by a later verified publication.

- PENDING/RUNNING migrations remain file-wide blockers to avoid concurrent
  publications, even when their source metadata looks old.
- A FAILED migration can stop blocking only when same-project/file/provider/
  source-identity lineage proves that a later successful migration published
  the content represented by the existing verified object/revision binding.
  A newer timestamp or maximum migration ID alone is insufficient.
- The later success must have non-null, consistent verification evidence and
  exact object/version/current revision ownership. Deleted, failed,
  unverified, ambiguous or cross-project targets do not prove resolution.
- Legacy rows without sufficient lineage remain blocked with an explicit
  unresolved reason; do not manufacture a snapshot or silently guess.
- Current failures, queue failure-pool/circuit decisions, security quarantine,
  source instability, incomplete scans and missing source remain blockers.
- Selection statistics and executable rows must use exactly the same rule.
- Processing continues through the existing full-source verification,
  publication transaction and immutable revision projector. Old fixed
  revisions keep their own bytes and must remain independently readable.

This may be implementable without migration if existing successful publication
lineage is sufficient for the C fixtures. If it is not, stop this narrow patch
and propose explicit generation recording with an additive migration. Do not
reserve V110 or invent legacy values before that decision.

Alternative: introduce an explicit generation ledger/snapshot on every future
migration and queue decision, with a conservative legacy compatibility path.
It provides clearer future provenance but has a larger schema/ownership and
upgrade surface. Neither alternative authorizes a formal migration or release.

No full generation-ledger redesign is included. Legacy failures with missing
path digests can be resolved at file-history level only by a later verified
publication of that same file/project/provider, uniquely bound to current
READY with matching source objectified metadata. This does not fabricate an
exact snapshot of the original failed attempt. Known mismatching historical
paths/providers and unknown completion order remain blocked.

## Security prerequisite discovered during source review

Neither `StorageService` nor `StorageMigrationApplicationService` directly
references the current ClamAV/content-safety scanner. Their full-SHA/size
verification proves byte consistency, not malware safety. The isolation plan
must trace the complete call graph and prove safety coverage before it can
claim a new current revision is safe. Do not treat the A repair's ClamAV path
as evidence for the separate normal objectification path.

If the existing publication path lacks this required safety gate, report a
separate P1 and incorporate only a reviewed, fail-closed integration; do not
silently process the real C files to get a green result. D's much larger ZIP
budget is a separate workstream, not permission to raise C limits.

## Required TDD and isolated evidence

1. Reproduce FAILED -> verified COMPLETED -> stable NAS content change while
   retaining all history; old behavior must reject and corrected behavior
   must select exactly once in both scheduling and executable selection.
2. Current generation FAILED, incomplete/unknown legacy lineage, success on
   another file/project/provider/source, success without verification, and
   failure newer than the proven successful publication must still reject.
3. Any PENDING/RUNNING work, failure pool/circuit, quarantine, project/member
   withdrawal, source drift and incomplete scan must still reject.
4. Repeated or concurrent scheduler attempts cannot create two active jobs;
   publication CAS must keep the old current version intact on source drift.
5. After successful new publication, current and old fixed revision reads
   return their separate exact full hashes; unchanged replay creates no
   duplicate object version/revision or rewritten historical audit.
6. Real MySQL 8.0.39 (formal software version) and MySQL8.4 must exercise the
   actual SQL, not just Mockito string assertions or an H2 approximation.
7. Isolated NAS fixture, MinIO and ClamAV only; full backend, focused query/
   generation tests and runtime contract drift checks before any GO claim.
8. Return exact source/JAR/SQL fingerprints, bounded query evidence, fixture
   identity, failure injection, cleanup and formal PID/JAR/config unchanged
   proof. No formal objectification, source mutation, Worker or policy change.

## Operations handoff still to define after the product proof

Use existing shared application/queue/audit ownership. Do not introduce a raw
SQL maintenance shortcut. Any exact C operation must have fresh source scope,
proof/expiry, live authorization, idempotency and source CAS, and preserve old
fixed reads. If the existing audited API cannot address exact approved files,
document the missing narrow command boundary before proposing an endpoint.

A has been released and governance is executing its independent whitelist.
That does not approve C formal writes or any rollout. D and nineteen unmapped
root directories remain separate and are not acceptance deductions for C.
