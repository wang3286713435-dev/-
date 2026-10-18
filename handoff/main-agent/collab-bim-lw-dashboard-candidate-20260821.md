# Collab BIM-LW dashboard and idempotent preview candidate

Date: 2026-08-21

## Verdict

- `GO_FOR_INTEGRATION`
- `NOT_RELEASED`
- `NO_GO_WORKER`
- No Flyway migration is required; the formal database remains V102.

The dashboard, unified project display code, queued preview response, and
idempotent submission path are ready to integrate. The formal conversion path
must remain disabled because port 18443 is not listening, the only registered
Windows node is `PAUSED`, and one expired remote binding is still marked
`ACTIVE`.

## Candidate

- Base: `091b03d7b704b782f3937c444f0a3727d3c2b2e6`
- Product HEAD before this report: `6d38ae053f90a2a28fb167f93340f58de0aef948`
- Unified JAR SHA-256:
  `ace5af69935255c000941f05a56bd2448de822536313555ef9e8d65d97fdb9b1`
- Runtime OpenAPI SHA-256:
  `8017607ee7fbe4a80ee38f3e4f662d00cdab9d813dea15a2f139b9a7a2e101a6`
- Collab dist SHA-256:
  `57767278e83d0e506f46f5cb20cb5947b2ccb0702e8f9a1e1c51a7799a24a203`
- Collab index SHA-256:
  `e21871d4c17107a92144a2a0ab4ef9fbc1b6840f03d8900912f081ebfaf45d8c`

## Verification

- Backend `clean package`: 3,275 tests, 0 failures, 0 errors, 147 skipped.
- Focused lock retry: 4/4.
- MySQL 8.4 admitted-job concurrency: 1/1, skipped 0.
- Earlier candidate database gate: fresh V1 to V102 and isolated V102 fixture
  migration passed with no failed Flyway row.
- Platform contracts: 67/67, typecheck and generated drift gate passed against
  the running final JAR.
- Collab: 563/563, typecheck and production build passed with the formal
  DataHub URL.
- Final 18184 HTTP gate: 10 simultaneous open-preview requests returned
  10 `200/QUEUED` responses and one shared opaque job.
- Final isolated ledger: 1 job, 1 admission, 1 admission decision, 0 attempts,
  0 artifact sets, 0 READY pointers.
- Dashboard changed truthfully from `notLightweighted=1` to `queued=1`; the
  status route returned `QUEUED`, `phase=QUEUED`, and no Viewer launch.

The final concurrency fixes preserve an already claimable IFC MIME type, avoid
locking during readiness probes, and retry only a MySQL transient lock failure
by replaying the complete admission transaction with a bounded short jitter.
Business rejection, binding drift, or any non-lock failure is never retried.

## Formal read-only state

- PID 98334, health `UP`.
- JAR SHA-256:
  `fa77a88521ea25653727f2526dcdb037c153bc860ba59fe3a309f690274fa5fb`.
- Flyway V102, failed 0.
- Viewer enabled; submission and remote gateway disabled. Activation
  worker/retry use their disabled defaults and were not changed.
- Port 18443 is free; the registered Windows node is `PAUSED`.
- One active certificate is currently valid, but one expired binding remains
  marked `ACTIVE` and must be closed through its lifecycle flow.
- File 18514 still has 0 formal jobs. Project 505 still has only the existing
  completed READY job; this candidate created no formal job or admission.

## Release boundary

Do not publish or enable submission in the current node state. Before a later
release, provision and verify the dedicated 18443 mTLS gateway, close the stale
binding, prove the Windows service heartbeat and concurrency=1, then repeat one
project-505 isolated claim gate. Activation, retry, RVT, and every project other
than 505 remain out of scope.
