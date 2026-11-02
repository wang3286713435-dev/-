# Unified NAS Mirror Safety Gate

Status: LOCAL_IMPLEMENTATION / ISOLATION_ONLY / NOT_RELEASED.
Baseline: `5b7cac246420d8d27fd3f062be435bf6f7e623af`.

This necessary local batch follows the human instruction to continue file
usability repair without redundant development approvals. It does not
authorize formal stop/start, schema changes, source reads or object writes.

## Decision and Scope

Make already-verified immutable content mandatory at the NAS mirror
boundary, regardless of whether the file has a FAILED migration history.
Normal migration, generation changes, object reuse and integrity repair
must prepare the same pinned/source-bound payload before any mirror action.
Remove the integrity repair's size-only object-adoption shortcut; verified
same-project reuse remains available through the existing mirror service.

The two-argument mirror method remains source-compatible but fails closed
before provider/database/source operations. Its three-argument counterpart
also refuses null content. There is no fallback to hashing/reopening the NAS
file without safety proof. No consumer API or database schema changes.

Use the existing verifier, source reader, object-reuse and publication
services, not parallel ledgers or repositories. Ordinary prepare continues
to require a stable NEW_CONTENT_READY/CONTENT_CHANGE_READY source. A named
repair preparation can additionally inspect an IN_SYNC source. Only this
explicit repair capability or an existing active-object-repair condition
can enter that state at the mirror boundary; an IN_SYNC repair must also
match the authoritative file size/checksum. Ordinary-generation proof does
not grant this capability. All target/project/source-row checks remain.

Audit verification before mirroring, close replay/FD on audit failure, and
complete proof/source/object checks and FD close before publishing. A scanner,
source or proof failure must not create an object/revision or change current.
Failure task/audit records remain allowed and historical records preserved.

## Deliberate Limits

This batch does not claim all-file usability. The existing positive-size and
100 MiB verifier/native-reader capacity remain; unsupported capacity stays
explicitly blocked. No attempt to make arbitrary formats or zero-byte data
pass the mobile detector. Those rules require their own subsequent coherent
NAS profiles. No mobile upload-size change, automatic Worker start or policy
enablement. No bypass flag reinstates an unverified mirror path.

## Incremental TDD Plan

1. No-FAILED-history migration still prepares safety content; missing scanner
   fails before mirror/publication. Preserve recovered-generation tests.
2. Null/unverified mirror requests fail before provider/DB/source access;
   verified same-project reuse and no-overwrite rules stay intact.
3. Integrity repair prepares repair content, cannot adopt a size-only object,
   and never publishes after scanner/proof/audit failure.
4. Pinned IN_SYNC repair works only through the explicit repair preparation;
   ordinary prepare rejects it before body reads. Keep project/mapping guards.
5. Full backend/contract regression plus fresh MySQL8.4/owned storage/ClamAV
   and 18184 normal/no-history malware/source-change cases. Keep fixed old
   versions and exact current/Range bytes, then clean all owned resources.

Any newly discovered source/version race or API incompatibility is recorded
and resolved within this isolated candidate, not patched in formal tables.
