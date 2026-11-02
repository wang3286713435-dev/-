# NAS Large-File Integrity and Scan State

## Approved Product Decision

NAS is the internal source of truth. Every NAS-intake file whose non-malicious
scan is incomplete (capacity, encryption, unavailable/unqualified scanner,
timeout, incomplete consumption) may be published after complete source/object
integrity verification, but is explicitly `NOT_SCANNED`, never `SAFE`. This state alone
does not prohibit authorized internal preview, parsing or download. Existing
processor isolation, file-format restrictions and project/action permissions
remain in force. A real malicious verdict is still rejected. This change does
not relax mobile uploads or authorize external/public sharing of unscanned data.

DataHub presents only a small gray warning triangle with the exact accessible
tooltip `未完成安全扫描，请注意文件安全`. It must also work with keyboard focus and screen readers.

## Implementation Boundary

The independent candidate starts at core V113 product `bf27926`. The frozen P6
HTTP candidate is not modified. V114 records immutable, revision-bound content
evidence. The unexecuted cleanup migration is reserved as V115 instead; no
formal history is rewritten. Neither candidate is a formal deployment.

Small files keep the complete scanner attempt + retained descriptor path. A
configured, reachable but unqualified scanner is still attempted within its
bounded capacity to detect malware; its clean response cannot attest SAFE.
Only a complete qualified clean scan of the exact hashed bytes yields SAFE.
Large files use the same admitted NAS authority, project root,
inventory identity and pinned native reader. They are hashed completely with a
bounded buffer, without creating a full local replay. The one-use upload stream
rehashes and counts the exact pinned bytes; partial reads and drift fail closed.
MinIO's full object SHA-256 and source revalidation must succeed before the
canonical revision and its evidence are committed in the owner's transaction.
Newly written but unpublishable bytes must never become a current file version.

The NAS-intake maximum defaults to 32 GiB, configurable within the provider's
single-object limit. This is an input capacity bound, not scanner coverage. One
large payload may be held per JVM at a time; the slot survives through upload
and is released on every failure/close. Buffers remain bounded; there is no
13-GiB temporary replay or whole-file heap allocation.

## Shared Contract

`ResourceAccess.contentSafety` and legacy DataHub file responses expose only:

- `integrityState`: `VERIFIED` or `UNKNOWN`.
- `scanState`: `SAFE`, `NOT_SCANNED`, `REJECTED` or `UNKNOWN`.
- `scannedAt`: nullable timestamp, present only for a completed scan.

Directories have no summary. Files without exact current-version evidence are
`UNKNOWN`; historical metadata is never used to manufacture a safe verdict.
The evidence is bound to project/file/revision/revision object/object version/
storage object/checksum/size and server-generated NAS source proof. Current
version or project drift cannot reuse the evidence. Existing clients remain
source-compatible through overloads. No physical locator or scanner credential
is returned.

## Acceptance and Non-Goals

TDD covers no-spool oversized intake, full hash equality, one-use streams,
same-size/mtime mutation, replacement identities, partial upload, slot release,
strict small-file malware rejection, legacy/mobile invariance, evidence binding,
cross-project/version drift and query batching. MySQL fresh and V113-to-V114
tests must use disposable instances. A real isolated multipart/HEAD/Range/hash
check is required before a release recommendation. No formal DB, MinIO, NAS,
Worker or 8080 changes are authorized by this candidate.

Cleanup APIs, periodic synchronization, automated project rebuilding and a new
antivirus engine are separate work and are not silently included here.
