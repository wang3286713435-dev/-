# Collab IFC double-click model preview M0-M4 candidate

Status: `GO_FOR_INTEGRATION / NOT_RELEASED`

## Baseline and scope

- Baseline: `main@6d0610853e1d9b50856684da9fedaaab095f5a5e`
- Candidate branch: `codex/collab-ifc-model-preview-m0-m4-20260819`
- Flyway: no migration; source and formal database remain at V100
- Modified ownership areas are limited to `delivery-shared`, `delivery-collaboration`,
  `delivery-visualization-adapter`, `delivery-app`, `packages/platform-contracts`, tests,
  and this handoff.
- `collaboration-frontend/**` and `miniapp/**` were not modified.

## Commit order

1. `d6793b14` - freeze the provider-neutral file preview intent contract
2. `a48e806a` - resolve the exact current file/revision/object version/checksum source
3. `aeca75f8` - orchestrate READY/open/status/retry without duplicate jobs
4. `0cc8417c` - expose the three Collab file preview intent routes
5. `11e34878` - admit only the exact routes through the outer security chain
6. `4416d2bc` - publish the generated TypeScript contract and encoded paths

`4416d2bc` is the narrow consumer backport for the Collab frontend. It does not
contain backend implementation, Flyway changes, or runtime configuration.

## Frozen routes and behavior

- `POST /api/collaboration/projects/{projectId}/files-v2/files/{fileId}:open-model-preview`
- `GET /api/collaboration/projects/{projectId}/files-v2/files/{fileId}/model-preview-status`
- `POST /api/collaboration/projects/{projectId}/files-v2/files/{fileId}:retry-model-preview`

States are `READY`, `QUEUED`, `RUNNING`, `FAILED`, `SOURCE_NOT_READY`,
`UNSUPPORTED`, and `QUEUE_PAUSED`. Independently typed actions are `VIEW_MODEL`,
`SUBMIT_LIGHTWEIGHT`, and `RETRY_LIGHTWEIGHT`. The V1 authorization adapter maps
the existing BIM view permission to those actions in one place so the DTO remains
ready for later permission separation.

- `READY`: returns a one-time `ViewerLaunch` for the exact object version and does
  not create a job.
- No READY and no active job: `open` uses the existing submission service to create
  or reuse exactly one job when submission is enabled.
- `QUEUED`/`RUNNING`: returns the existing opaque job and polling delay.
- `status`: read-only; it never creates jobs and never signs a Viewer launch.
- `FAILED`: `open` does not retry. Only the explicit retry route enters the existing
  admission and retry fence.
- Submission disabled: existing READY still opens; a new source returns
  `QUEUE_PAUSED` without a fake job.
- Cross-project handles, stale revisions, recycled/quarantined/NAS-only sources,
  non-MODEL resources, non-IFC resources, incomplete objectification, and changed
  object version/checksum fail closed.

All public identities are opaque. Responses contain no NAS path, MinIO bucket or
object key, storage URI, database identifier, engine credential, or stack trace.

## Verification

- Shared contract tests: 66 passed, 0 failed; TypeScript typecheck passed.
- Full backend `clean package`: 3,235 tests, 0 failures, 0 errors, 142 environment
  skips; all 10 Maven modules succeeded.
- Candidate JAR SHA-256:
  `8814bd19e863256aa9c1b50ee7ef24f2fddc5d56eabdfbac26d5e733ab80dff5`
- Runtime OpenAPI SHA-256:
  `6c87892e79d3aefdffb64e55bad913f9b63ad167b64401747c44188e9e53f584`
- Generated BIM Viewer contract SHA-256:
  `df4476eff2258141435aab444aacbf1c9ebc148c0b061931a945f42c05635467`

The 18184 gate used disposable MySQL 8.4, MinIO, and an isolated 8+1 READY fixture:
`PASS=21`, `FAIL=0`. It proved fresh V1 to V100 migration, READY launch and Range
206, status zero-write/no-launch, idempotent single PENDING job creation, queued
reuse, failed no-auto-retry, explicit retry admission fail-closed, cross-project
rejection, membership revocation, and all three OpenAPI operations. All isolated
resources and credentials were removed after the run.

## Formal environment evidence

Before and after the isolated gate, formal port 8080 remained PID 8834 on the same
V100 JAR, health `UP`, and Flyway `V100` with zero failed migrations. Formal BIM
Worker, Retry, Remote Gateway, and Submission switches remained false; the existing
Viewer switch remained true. This candidate did not operate the formal database,
MinIO, job queue, or runtime configuration.

## Frontend integration notes

- Double-click calls `open-model-preview`.
- When state is `READY`, consume `viewerLaunch` using the existing exchange flow.
- For `QUEUED` or `RUNNING`, poll the status route no faster than `pollAfterMs`.
- Show a retry command only for `FAILED` when `RETRY_LIGHTWEIGHT` is present.
- Treat `SOURCE_NOT_READY`, `UNSUPPORTED`, and `QUEUE_PAUSED` as explicit terminal
  UI states; do not fabricate a task or launch.
- Never use the global current project in place of the route project, and never
  decode opaque file/model/revision/job handles.

Formal integration and release require separate authorization. This candidate has
not been merged to shared main, deployed, migrated, or enabled in production.
