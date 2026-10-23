# NAS P2B Management Surface: Development Checkpoint

Date: 2026-10-23. Base: `c4feca2f40119dc14c6fa5a8aa8ea77603ce5381`.
Status: PARTIAL_P2B / NOT_RELEASED. Approved development continues after this
checkpoint without another routine user confirmation.

## Added And Verified

Implemented real controller operations, all using the authenticated company
actor and the existing authorization/application services:

- `POST /api/data-steward/nas-initialization/discoveries`
- `POST /api/data-steward/nas-initialization/candidates/{candidateHandle}:preflight`
- `GET /api/data-steward/nas-initialization/projects/{projectHandle}/runs/{runHandle}`
- `POST /api/data-steward/nas-initialization/projects/{projectHandle}/runs/{runHandle}:cancel`

Cancellation requires `NasInitializationVersionRequest.expectedRowVersion`.
Missing/negative/non-numeric versions fail before the application command.
Success, business rejection and malformed/invalid request responses use private
no-store. No actor, physical root path or proof digest is taken from a client.
The feature remains OFF by default. There are no placeholder start/resume or
project-creation routes in this checkpoint.

Additional root-admission review gates:

- A project directory on a different mount, or one with a different canonical
  physical location, is not admitted merely because its path appears under the
  authority directory.
- A mapping containing traversal components is blocked instead of being trusted
  after lexical path normalization.
- NAS reads have a 5,000 ms default/maximum budget. A separate bounded reader
  has at most two daemon threads and no waiting queue. It starts no threads or
  reads when the feature is disabled. A timed-out uninterruptible read cannot
  create more readers or persist a late result; it only performs read-only
  observations. Shutdown cancels readers.
- A timeout during the final source recheck rolls back the already-prepared
  anchor, candidate update and admission audit in their original transaction.

No SQL migration was added or changed by this checkpoint. V109 remains
`218e19d56b609d6938e24a86f7b3674e51842ff9876d43952cc6c3dca5cb36ba`.
V106->V107->V108->V109 remains the required candidate sequence.

## Tests And Evidence

The updated isolated runner passed on MySQL 8.0.39 and 8.4, each with zero
failures/errors/skips:

- P2A real DB: 13 cases.
- Root admission real DB: 12 cases.
- File-system discovery/timeouts: 11 cases.
- Controller: 6 cases.
- Progress policy: 2 cases.

Total: 44 per engine. The runner verified schema cleanup and removed only its
own containers/volumes. Evidence:
`/Users/vc/.zhuoyu-delivery/acceptance/nas-initialization-p2b-20261023/management-isolated-run/`.
Additional red/green logs are in the parent directory.

The prior complete 3,465-test build and preserved v109 JAR belong to c4feca2's
root-admission product tree, not this later controller/timeout tree. They must
not be presented as a new full build or runtime acceptance of this checkpoint.
The next complete integration build is still required.

## Real NAS Observation

A separate read-only JDK NIO metadata probe observed 35 raw first-level
directories on the specified SMB authority root. The authority and all 35
directories supplied file keys and creation timestamps; none reported a
different store name/type. No file contents were read and no names/file keys
were exported. Private result:
`/Users/vc/.zhuoyu-delivery/acceptance/nas-initialization-p2b-20261023/nas-root-readonly-metadata.json`.

This is a current metadata/readability observation, not project admission,
full inventory, content stability, NAS/MinIO alignment or objectification proof.
It does not replace P3/P4/P7 verification.

## Remaining P2B

New-project real-employee ownership/admin-only onboarding, idempotent shared
directory/Collab/default-role provisioning, source-revalidated initialize/resume
coordination, final OpenAPI/generated TypeScript contracts and authenticated
18184 acceptance remain pending. These partial routes are not yet an externally
frozen consumer backport or a formal release approval.

Formal 8080 remains the original V106 PID/JAR; no formal migration, restart,
queue command, NAS mutation, object-store write or consumer frontend edit was
performed. Existing normal Autopilot activity was not frozen. The remaining
explicitly owned disposable MySQL container is for the next isolated work only;
it is not the formal `delivery-mysql` container.
