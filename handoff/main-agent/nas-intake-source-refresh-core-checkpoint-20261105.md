# New-Project Intake: Source Refresh Core Checkpoint

Status: SOURCE_READY_FOR_REVIEW / DATABASE_NEGATIVE_GATES_PENDING / NOT_RELEASED.

## Scope And Backport Boundary

The user's latest target is a clean empty platform followed by user-selected NAS project initialization. The old current-NAS/history-retirement work is sealed at `541e699771585f21bcc9fa1ab229eb2a1a9417d9` and is not a dependency for this change. Do not cherry-pick that old chain for this worker fix.

This checkpoint changes only ordinary initialization worker source-refresh behavior, its existing private inventory/run repositories, failure classification and tests. No migration, DTO, OpenAPI, public NAS reader, history retirement or storage deletion is added. Existing object-storage read boundaries remain unchanged.

Before these changes, the five affected production files were byte-identical between frozen C `e33af35d2ecfed0822a0f30fc8ac4055a04b9556` and sealed R `541e6997` (`git diff --name-only` restricted to those paths returned empty). The new single commit is intended to be cherry-picked by itself onto C/M integration; not the R ancestry. Its SQL test has a standalone ownership guard and migrates only through V115, with no R/V116 class or table dependency.

## Behavior

- Opt-in key: `delivery.nas.initialization.worker.source-refresh.enabled`, default **false**. Existing initialization + worker enablement is still required. No runtime flag was enabled by this checkpoint.
- During OBJECTIFY, only `STORAGE_CONTENT_SOURCE_CHANGED`, `STORAGE_CONTENT_SOURCE_NOT_READY`, and `STORAGE_SOURCE_NOT_STABLE` may request a fresh inventory. Scanner outages, malware and capacity failures are not relabeled as changed source.
- Recheck the exact live run/lease/epoch/token/row version, file/project, frozen entry and admitted root/mapping before committing a reset.
- Start a new private `scan_epoch` and root-bound binary checkpoint, reset current scan totals to unknown, and persist a 30-second backoff. The next worker quantum goes through the existing root/FileStore admission and pinned inventory reader again.
- Preserve old inventory entries, canonical file identities, published versions/objects and operation history. No old file or successful object is deleted or unpublished by the reset.
- Inventory reset and run reset occur in the same owner transaction. There is no new scan task or second project run.
- Reuse existing `restart_count`, sharing the existing maximum of three restarts with directory-instability restarts. Do not reset this budget on repeated failures.
- After exhaustion, persist an explicit `NAS_INTAKE_SOURCE_CONTINUOUSLY_CHANGING` file problem through the existing file-failure path; do not loop forever or replace it with an unactionable project-only failure. Existing final project/problem handling remains unchanged.
- Disabled source-refresh retains prior per-entry behavior. Existing maintenance pause and source/SDK safety fences remain in place.

## Verification Actually Completed

Durable evidence directory (0700):
`/Users/vc/.zhuoyu-delivery/acceptance/nas-intake-source-refresh-20261105`

1. Fresh disposable **MySQL 8.0.39**, full V1->V115 chain, exact owned container identity verified before CREATE/Flyway:
   - one new scan epoch, one event, zero loss/change of old entries or canonical file row;
   - three prior restarts reject with the explicit bounded-failure code and preserve evidence;
   - **2 tests, zero failure/error/skip** before host reboot.
   - The earlier combined run initially found a fixture bug: different projects reused one physical-root digest. Fixture roots were corrected to distinct deterministic digests; the subsequent 2-test run passed. No production uniqueness constraint was weakened.
2. Worker terminal-problem RED is retained as `terminal-worker-red.txt`, SHA-256 `e8de214ff8fb6131b11aa65edb486634e0b78d8d1c17cc8d8503b9f73cbbc5ae`: after the third rescan, the old implementation did not call `fileFailure` and only failed the project. The worker now routes that explicit terminal code through the existing per-file failure policy.
3. Post-reboot focused reactor regression: **44 tests, zero failure/error/skip**. It includes six worker source-refresh cases (three changed-source codes, disabled behavior, scanner outage, exhausted budget), failure policy, maintenance fencing, controller/query regressions and 25 local content-safety tests.
   - `focused-green.log`, SHA-256 `a7b6955b9498975be2525cb6e97f8571ceafdfd190531136818a7400623ec861`.
   - Command from this worktree's `backend`:

```sh
env JAVA_HOME=/Users/vc/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
  ./mvnw -o -pl delivery-data-steward -am \
  '-Dtest=NasProjectIntake*Test,NasGenerationIntakeContentSafetyVerifierTest,NasIntakeFailurePolicyTest' \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

The pre-reboot MySQL report was recovered from Surefire into `pre-reboot-mysql8039-positive-and-budget.txt`, SHA-256 `83b2cebd7f03369d357ea2caa627fd7e11276962a89775fa111481cfb90999f6`. Earlier `/private/tmp` stdout logs were cleared by the host reboot; do not refer to them as still-readable artifacts.

## Pending, Not Passed

Three additional real-MySQL tests are implemented but have **not** run after the reboot:

- failure between inventory reset and run reset rolls back both;
- concurrent stale workers can commit only one new scan epoch;
- an expired lease cannot reset inventory.

Docker daemon was unavailable after reboot; root explicitly instructed this chat not to start Docker Desktop because shared restart-policy containers may start. No Docker or formal-service restart was attempted here. MySQL 8.4 execution, full backend regression/package, integrated application/HTTP and actual NAS->SDK->MinIO body readback of this exact change remain pending. Controlled SQL metadata fixtures and mocked worker collaborators are not a replacement for that end-to-end proof.

When root restores and authorizes isolated Docker use, the test command is:

```sh
env JAVA_HOME=/Users/vc/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
  NAS_CURRENT_MYSQL_URL='jdbc:mysql://127.0.0.1:<exact-owned-inspected-port>/mysql?allowPublicKeyRetrieval=true&useSSL=false' \
  NAS_CURRENT_MYSQL_CONTAINER='<exact-owned-CID>' \
  NAS_CURRENT_MYSQL_SERVER_UUID='<verified-owned-server-UUID>' \
  NAS_CURRENT_MYSQL_VERSION='<8.0.39-or-8.4.10>' \
  ./mvnw -o -pl delivery-app -am -Dtest=NasIntakeSourceRefreshMysqlTest \
  -Dsurefire.failIfNoSpecifiedTests=false -DargLine=-Xmx512m test
```

Use only the exact owned CID/image/label/loopback port, bounded readiness and total 180-second test budget, and independent finally-stop. The test guard accepts only the two already owned image digests. Every random schema is dropped by test cleanup. Before reboot, both owned containers were confirmed stopped; current daemon unavailability is not a fresh container-state attestation. Do not touch other containers/volumes or formal MySQL.

## Integration Limits

- This fixes stale snapshots **during an active intake**. It does not yet implement periodic discovery after a generation has completed, unique move/confirmed absence reconciliation, or the complete new-project product flow.
- Whole-project rescanning is bounded and safe but can be expensive under frequent edits. No throughput/completion-time claim for a heavily edited production project is made.
- Root owns creation intents, automatic project numbering, `项目属性.json`, registered system-document exclusion, unified employee permissions, Office preview and eventual empty-platform cleanup. Do not globally ignore a same-named unknown file, weaken authorization, or add those functions here.
- No formal database, NAS, MinIO/COS, queue, LaunchAgent, public static site or BIM Worker was modified. No storage copy was deleted and no new JAR was built.
- This checkpoint is not a formal release, full worker acceptance or permission to reset the platform. Root remains the unique deployment/cleanup owner.
