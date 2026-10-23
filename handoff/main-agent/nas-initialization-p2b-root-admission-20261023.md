# NAS Initialization P2B: Root Discovery And Admission

Date: 2026-10-23.
Base: `f9900030618612b0b6ead28b8b3e3b23b71e03b4`.
Scope: the root-discovery/admission part of approved P2B, not all of P2.
Status: INTERNAL_CANDIDATE / NOT_RELEASED.

## Behavior

The scanner reads only first-level entries of a server-configured canonical
authority root. Both the expected file-store name and type must match. Missing
configuration and the default-OFF feature do not access the file system.
There is no scheduler, upload, deletion, startup scan or physical NAS write.

All ordinary first-level directories are retained, including Chinese names,
directories without a number and duplicated numeric prefixes. Only the
explicit system directories `#recycle`, `.snapshot`, `@eaDir` and
`.delivery-quarantine`, non-directories and symbolic links are excluded.
The reader refuses more than 5,000 first-level entries instead of truncating
the observation. I/O failures are translated without leaking physical paths.

Identity combines the configured/observed authority store, authority directory
identity, directory file key and creation timestamp. Missing creation evidence
or file key is not synthesized from a name. Duplicate physical identities fail
closed. A directory rename retains its identity in the isolated real file
system; replacing a directory does not. Real SMB identity stability still needs
qualification in P7; this is not a claim that an arbitrary NAS always provides
durable file keys.

Two immediate complete observations must agree before a discovery is accepted.
This detects an incomplete/changing root listing; it is NOT the two independent
file-stability observations required later by P3.

Discovery creates actor-bound opaque candidates with a database-clock ten-minute
expiry. Physical paths and proof digests stay private. Preflight reobserves the
server root and checks current account/role, mapping and project status. It does
not modify project data, files, memberships or storage workspaces. Mapping
ambiguity, replacement identities and disabled projects/mappings fail closed.
Unmapped directories require the still-pending project-creation coordinator;
they are not automatically adopted using a numeric prefix or project name.

Existing-project admission is transactional and idempotent. It reuses P2A's
project anchor, creates no initialization run and starts no worker. A native
unique constraint prevents two projects from claiming one physical root.
Core audit failure rolls back both anchor and admission proof.

An independently rediscovered unique directory identity may explicitly rebind
the same existing project after a rename. The old mapped path must not be
occupied by another observed project directory. The caller supplies only
opaque handles and row versions, never a path or proof digest. Rebinding uses
the shared path-mapping repository's exact compare-and-swap; it cancels active
initialization runs, clears/increments their leases and advances the anchor
generation to fence the old run. Its phase/counters/history are retained.
Mapping, anchor, cancellation events, candidate and core audit commit together.
Injected audit failure was verified to restore every prior row exactly.

## Candidate Migration

`V109__nas_root_discovery_admission.sql`:
`218e19d56b609d6938e24a86f7b3674e51842ff9876d43952cc6c3dca5cb36ba`.

It adds a physical-root unique index to V108 anchors and one discovery-proof
table referencing existing accounts/projects. It neither copies the file ledger
nor rewrites project/file data. Existing V107/V108 SQL is unchanged.
Formal remains V106. Integration must retain the complete consecutive
V106->V107->V108->V109 sequence. These versions must be rechecked at release.
MySQL DDL is not transactional; metadata-lock/partial-DDL recovery admission
remains a P7/P8 gate, not authorization to repair any formal schema.

## Reproduction

```bash
/bin/bash scripts/dev/check-nas-initialization-state-isolated.sh
```

The existing isolated runner now includes both P2A and root-admission suites.
It requires already-present MySQL 8.0.39 and 8.4 images, creates only labeled
disposable containers on random loopback ports, and does not read production
credentials. Each test class uses its own random schema. EXIT cleanup removes
only containers created by that invocation and their disposable volumes.

Both engines passed, with zero failures/errors/skips:

- P2A real-database state/lease/authorization/rollback suite: 13 tests.
- Root admission real-database suite: 10 tests, including fresh V1->V109 and
  V108->V109 checksums, project preservation, exact admission, stale proof,
  revocation, ambiguity, ten concurrent admissions, audit rollback, directory
  rename/fencing, occupied old path and the actual native unique constraint.
- Real temporary-file-system discovery suite: 9 tests.
- P2A progress policy: 2 tests.

Total per engine: 34 tests. All runner schemas/containers were cleaned.
Private combined evidence:
`/Users/vc/.zhuoyu-delivery/acceptance/nas-initialization-p2b-20261023/combined-isolated-run/`.
Red/green logs and a separate 8.4 combination run are preserved in the parent
directory. The test source package matches its directory; no test fixture uses
real NAS paths or formal storage credentials.

## Still Pending

There is no externally callable controller, generated OpenAPI/TypeScript
consumer contract, authenticated 18184 acceptance or DataHub UI in this part.
The shared records remain provisional; consumers must not assume these routes
are released or frozen. New-project creation with a real employee owner or
admin-only onboarding, idempotent shared root/Collab/default-role provisioning
and the management routes are the remaining P2B work.

P3 inventory/reconciliation, P4 objectification/manifest switch, P5 ongoing
sync/repair/problem pool, P6 UI and P7/P8 sustained acceptance/release remain
open. No all-project initialization, objectification completion, problem-pool
cleanup or formal deployment is claimed.

## Formal Read-Only Evidence

8080 PID 17076, original V106 JAR SHA-256
`5da4d44f6758f458b05d0933044a20f568133a698cedadb6bafeb64cfc981b72`,
health UP; Flyway V106/failed=0; Autopilot RUNNING;
BIM jobs/attempts/artifactSets/READY = 4/11/4/4.
Formal P2A/P2B table count is zero. No formal restart, migration, configuration
change, queue command, NAS mutation or object-store write/delete was performed.
Normal pre-existing platform activity was not frozen or called zero writes.

## Complete Regression

Complete offline `clean package`: all 10 reactor entries SUCCESS, 3,465 tests,
failures=0, errors=0, conditional skips=160; elapsed 6 minutes 33 seconds.
P1 locator/real-scale, P2A and root-admission database tests were enabled together
against the owned MySQL 8.0.39 container. Conditional external-service skips are
not represented as NAS/MinIO/ClamAV or authenticated HTTP acceptance.

Candidate JAR SHA-256:
`a3d050c4118ea508c16729d03d5277ecb9883dfa2d497a29de6b9b1d87914122`.
Preserved read-only artifact:
`/Users/vc/.zhuoyu-delivery/acceptance/nas-initialization-p2b-20261023/nas-root-admission-v109.jar`.

P1 real-scale equivalence remained intact: old full-statistics probe timed out
under its unchanged three-second bound; new query 936 ms, 1,000-file workload
735/652/630 ms, exact membership/count/priority equality. It does not mean the
real NAS is fully objectified.

All additional owned test schemas were verified absent, and the two separately
created disposable engines were removed with their own volumes after use.
The formal `delivery-mysql` container was not removed or altered. There are no
remaining candidate Maven/application processes for this evidence checkpoint.
The next approved development step continues independently; this checkpoint is
not an application-level or formal release approval.
