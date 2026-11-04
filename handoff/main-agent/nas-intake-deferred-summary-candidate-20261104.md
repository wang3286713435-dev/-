# NAS Intake Deferred Work: Minimal Source Checkpoint

NOT_RELEASED. No new JAR or runtime acceptance is claimed by this checkpoint.

## Approved Scope

Follow-up to C source `8ef0c8239495b47c741acd297ec4ab0f563041ca`, authorized by the NAS governance owner on 2026-11-04. Keep V110 waiting counters, the 32 GiB default intake limit, current source/lease/publication gates, all migration SQL and formal runtime unchanged. No side-writer fence, BIM change, table rewrite or limit increase is included.

## Defects And Changes

1. Exact `NAS_INTAKE_LARGE_FILE_BUSY` previously fell through the ordinary retry policy and became FAILED at two previous failures. RED reproduced FAILED instead of WAITING. The dedicated branch now returns WAITING, 30 seconds, consumeFailure=false. Genuine content failures retain the existing budget.
2. Eligible WAITING files were invisible in the V110 source-stability counter, whose disjoint-set semantics cannot safely be changed. `NasInitializationRun.deferred` is therefore optional/nullable and separate. It reports availability, nullable count, four allowlisted reason groups and persisted retry times. Old clients may ignore it; old responses may omit it.
3. The reader joins each requested run to its current inventory scan epoch and includes only non-excluded WAITING FILE entries. Old epochs, other runs, directories and VERIFIED rows do not contribute. One parameterized query handles up to 50 runs; a history page of 100 is split into at most two batches, not one query per run. Predicates align with existing `idx_nas_intake_entry_work(run_handle,scan_epoch,publication_state,entry_sequence)`.
4. A 1500 ms MySQL execution hint, two-second JDBC statement timeout and 201-row sentinel bound the optional query. A timeout produces available=false/count=null/reasons=[]; it never means zero. Actual MySQL query-plan/deadline behavior remains a runtime gate, not a unit-test claim.
5. Employee read-only copies preserve the safe reason/count/retry summary while removing administrator capacity detail. Existing pre/post project authorization and management capability stripping remain in place. Administrator detail contains only the configured processing key/limit and largest deferred file size, never source/object locators.
6. DataHub distinguishes source-stability waiting from processing deferrals, explains capacity/resource reasons, and shows persisted retry time. Unknown/malformed summaries show an unknown count rather than zero or false completion. Administrator configuration is shown only in the existing management panel's details.

## Executed Checks

- RED/GREEN policy regression: 2/2.
- Related `NasInitialization*Test,NasIntake*Test,NasProjectIntake*Test`: 85 tests, zero failures/errors/skips. Includes current-epoch SQL fixture, all four repository read surfaces, ordinary-member capacity stripping, timeout unknown, parameterized 50-run query/statement budgets and production constructor/configuration injection.
- OpenAPI record/schema/privacy test: 2/2. Export: `/private/tmp/nas-deferred-openapi-20261104.json`, SHA-256 `2d6686356006c1fc125e90b3b186a27f1c5f05bdda83b8ff16245df35220a328`.
- Generated NAS contract derives from that backend unit export, SHA-256 `e2268d1c2e99f38c8cf72aed0b80b53fafabd4382d067e7322d536df6f7ccadc`. No manual generated-file edit.
- Platform contracts: 74/74 with the previously frozen cleanup OpenAPI fixture; that unchanged cleanup fixture is reused explicitly, not presented as a new combined live runtime. Contracts typecheck passes.
- DataHub configured test suite: 255/255. Explicit `vue-tsc --noEmit -p tsconfig.nas-initialization.json`: zero diagnostics. This is not a claim that the known unrelated full-app type debt disappeared.
- No migration file diff. No full backend clean/package, new binary, server restart, container start or browser acceptance in this checkpoint.

Logs:

- `/private/tmp/nas-deferred-related-nas-20261104.log`, SHA-256 `a073a8aeb08d488537db4af617925fe0316713ccf9c187631fcac9a8d7b0a1b3`.
- `/private/tmp/nas-deferred-datahub-tests-20261104.log`, SHA-256 `6d45edae01d36cb374a4fef8fd6b33d844bd1f3e68b399538ac349908b01d172`.
- `/private/tmp/nas-deferred-contracts-20261104.log`, SHA-256 `f51d1d49c6b7ebd178766615cffb266e36b93cc5dac9c9ec6c85917b45f26ef6`.

## Formal And Remaining Gates

Final read-only HTTP/port check: formal 8080 still listener PID 39371, health UP. No login, formal SQL, SDK, source-body access, NAS/MinIO mutation, policy/Worker change or root-owned U/F3 lifecycle action was performed. The existing frozen d16f1ecb JAR predates these source changes and must not be used as evidence that this fix is running.

Independent source review comes next. Only after that review should one new unified candidate JAR be built. Remaining checks include actual MySQL indexed execution/timeout, combined live OpenAPI generation, controlled employee/admin HTTP summary and browser display. Existing old-V109/V115 compatibility rehearsal and full release prerequisites remain separate and incomplete until their owner reports otherwise.

## Independent Review Correction

The initial product commit is `299a9ff392555dd9e81d203687cd7e15b53857ed`. Independent review found a real P2: its shared internal `run()` path enriched presentation data during lease/checkpoint validation, and non-timeout database failures escaped instead of leaving the optional summary unknown. Do not use that intermediate source as the final candidate.

The narrow follow-up restores lightweight internal `run()`. Only explicit `runView()` used after `ApplicationService.get()` scope authorization, current/current-batch query methods, and authorized history reads enrich the summary. Worker claim/requireLease/checkpoint and management transitions do not aggregate it. Command responses may therefore omit the optional summary until the next explicit status query. Existing project authorization is not bypassed or broadened.

All `DataAccessException` failures of this optional query now become unavailable/count=null; programming/invalid-result errors are not caught. RED reproduced a non-timeout database failure and an unwanted reader call from actual `requireLease()`; the final focused suite is 87/87, no failure/error/skip. The lease test verifies zero interaction with the presentation reader while retaining legacy drain/latest/lease checks.

- Non-timeout RED log: `/private/tmp/nas-deferred-read-failure-red-20261104.log`, SHA `e7307f7589e12dec7eccce454f9d45229ba5d4a7f9be01d1975d2c9a557dbb1c`.
- Non-timeout GREEN log: `/private/tmp/nas-deferred-read-failure-green-20261104.log`, SHA `dc77b7aee3c53eb311f17e1414e6f46e9f51cf8ccd06ee6e0840db2d83250d9c`.
- Worker-boundary RED log: `/private/tmp/nas-deferred-worker-boundary-red-20261104.log`, SHA `9f77ba81ef0890b3a3325f21e84cd2d63ac79ddc2259718d88700bbfba6de2a1`.
- Final focused GREEN log: `/private/tmp/nas-deferred-presentation-boundary-green-20261104.log`, SHA `3fdd27d5cf197bc54f0d7d6975d5e0ca4902aed56d39574970a0bbdeda47a748`.

OpenAPI/generated contracts/frontend source are unchanged by this follow-up. No migration, JAR build, runtime restart or formal operation occurred. Independent re-review still precedes a unified build.
