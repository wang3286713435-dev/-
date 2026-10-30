# DataHub single-file read repair

## Approved scope

The user approved the SUPER_ADMIN-only single-file maintenance page on
2026-10-30. It uses the existing DataHub login, HTTP client and live backend
authorization; operators never copy browser tokens or cookies.

This is the operation surface for the separately audited same-content binding
repair, not a bulk reconciliation console. No migration, object writes, NAS
writes, Worker controls or automatic repair is introduced.

## Interface and safety

- Route: `/admin/file-read-repairs`, accessible only to SUPER_ADMIN.
- Target: exact positive project, file and replacement object-version IDs.
- Preview displays the fixed revision, old/new object versions, current
  binding, file/source row versions, size, checksum, expiration and source
  observation watermark. It is not an atomic guarantee against later SMB writes.
- Execution requires an unexpired preview and a separate confirmation dialog.
  A failed network request retains its command UUID for safe retry.
- Rollback has a separate confirmation and explains that it restores only the
  old mapping, not old physical readability or revoked tickets. The backend
  rejects later mutations and rollback beyond 24 hours.
- The execution receipt UUID remains visible. An exact project + execution
  UUID recovery form can request rollback after a page reload, still using the
  current operator's identity and the backend receipt/CAS checks.
- Target changes invalidate preview state. Late results cannot attach to a
  different target. Writes cannot be started twice by double clicking.
- Page controls do not enable the server feature. Backend default remains OFF.

## Existing endpoints

All POSTs are under `/api/data-steward/projects/{projectId}`:

- `/file-read-repairs:preview`
- `/file-read-repairs:execute`
- `/file-read-repairs:rollback`

Responses are no-store and contain no physical locator. HTTP errors remain
visible; an uncertain result is not represented as a successful repair.

## Verification and delivery

Use red/green tests for route/payload validation and command replay/state
isolation, then all DataHub tests, typecheck and production build. Browser
acceptance uses only isolated 18184/MySQL/MinIO/ClamAV fixtures with a temporary
SUPER_ADMIN. Verify preview, execution, replay, rollback and ordinary-account
denial; inspect desktop and narrow layouts. Formal deployment and the real
file 13198 canary remain separate controlled gates after backup and rollback
preparation. The other nine files must wait for that canary's real read pass.
