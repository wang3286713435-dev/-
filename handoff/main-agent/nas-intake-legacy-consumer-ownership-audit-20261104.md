# NAS Intake / Legacy Consumer Ownership Audit

Source review only, based on C product `61e1327` and unchanged core `d3ecc2a00e4e5c3d4b29ba9461c3ae420e403ed8`. No process, property, database, queue or source content was changed. This is not an effective-production-configuration receipt or a new concurrency test.

## Main Finding

The union already has project-level transactional handoff for its principal NAS scanning/objectification paths. Earlier F3 wording that ownership had not been integrated is historical, not an accurate statement about this union. Conversely, no reviewed property globally means "disable legacy only for this project". Global disable flags pause the same consumer for other projects too.

`V110__nas_project_initialization_runs.sql:52` generates `active_project_id` for QUEUED/RUNNING/PAUSING/PAUSED, with a unique key. `NasLegacyExecutionFence.java:19-102` acquires the actual project row before run/task/queue/source locks, checks active ownership using locking current reads and distinguishes admission from already admitted legacy continuation. This is not a process-local mutex or just a selector hint.

## Covered Principal Paths

All following paths are under `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/`:

| Path | Current protection |
| --- | --- |
| `asset/repository/AssetPathMappingRepository.java:183,235` | Both patrol selectors exclude a project's active intake owner. |
| `asset/application/DynamicNasSourceBindingService.java:43,98,159,202` | Legacy source writes recheck project admission under the shared transactional fence. |
| `asset/repository/NasSourceStateRepository.java:93` | Source-state changes require legacy admission. |
| `asset/application/AssetApplicationService.java:1193` | Candidate confirmation checks legacy admission before mutation. |
| `storage/StorageAutopilotMigrationScope.java:9` | Migration selection includes the same project-owner predicate. |
| `storage/StorageMigrationApplicationService.java:343,2794` | New legacy task/queue admission rechecks the project fence. |
| `storage/StorageMigrationApplicationService.java:2932,2954,3021,3054` | Queue selection, locked job admission and actual item claim avoid owned projects. A mixed-project queue can continue other admitted projects. |
| `storage/StorageMigrationApplicationService.java:6961` | Publication verifies the exact task and queue lease; it rejects executing intake ownership rather than trusting an earlier selection. |
| `storage/reconciliation/StorageHighConfidenceSourceGovernanceApplicationService.java:2414,3007` | Governance item/recovery mutations enter via the project fence. This does not prove every auxiliary checksum/evidence path is covered. |
| `nas/initialization/NasInitializationRepository.java:321,343,378,410` | Intake claim/checkpoint/lease validation require legacy work drained; candidate selection checks actual busy task/item rows. |
| `storage/StorageMigrationApplicationService.java:278` | Intake publication again requires legacy drain. |

The handoff is: QUEUED intake blocks new legacy admissions for that project; already admitted legacy work may finish while intake waits. Intake cannot claim until legacy task/batch/running-item work drains. RUNNING/PAUSING intake rejects stale legacy publication. Paused intake retains its owner. Terminal intake releases that transient owner; it is not a permanent project migration/exclusion policy.

## Actual Properties And Their Scope

| Actual property | Source / scope |
| --- | --- |
| `delivery.nas.initialization.enabled` and `delivery.nas.initialization.worker.enabled` | Both must be true to create `NasProjectIntakeWorkerConfiguration`. Default-off API/consumer activation is separate from a project run. |
| `delivery.nas.initialization.worker.poll-ms`, `.page-size`, `.temporary-directory` | Poll/page/local temporary settings. The poller has a hardcoded maximum of two threads; there is no reviewed project allowlist or concurrency=1 property. One admitted run is an operational cohort limit, not a configured single-thread guarantee. |
| `delivery.storage.objectification.queue-worker.enabled=false` | Globally removes the independent scheduled-executor queue worker. Defaults true; does not block manual migration APIs or scan events. |
| `spring.task.scheduling.enabled=false` | In this code it conditionally removes the Autopilot scheduler bean, including its integrity/governance substeps. It is not a universal stop for all custom executors or all other `@Scheduled` components. |
| `delivery.asset.nas-scan-patrol.enabled=false` | Globally returns before patrol work. Defaults true; no project-specific exclusion property. The active-run SQL/fence supplies project isolation instead. |
| `delivery.asset.job-worker.enabled=false` | Globally removes the independent asset-checksum executor; defaults true. Pauses unrelated project checksum jobs too. |
| `delivery.directory.projection.enabled=false` | Globally disables the automatic projection scheduler, default false. Direct project-batch methods still exist; this is not a universal projection API lock. |
| `delivery.storage.objectification.integrity-sweep.enabled=false` | Globally disables automatic object-integrity sweeping, default true. It otherwise requires an Autopilot RUNNING operator, but has no reviewed intake-project exclusion. |
| `delivery.storage.high-confidence-governance.auto-apply-enabled` / `.auto-apply-project-ids` | Real auto-apply enable/allowlist for that governance service, not a general scan/queue/checksum exclusion. `enrichPendingChecksumBatch()` is separately invoked and does not simply return on auto-apply=false. |
| `delivery.storage.nas-copy-cleanup.enabled=false` | Keeps physical cleanup off. It is not an intake/legacy ownership setting. |

Source locations: `storage/StorageObjectificationQueueWorker.java:17`, `storage/StorageObjectificationAutopilotScheduler.java:16`, `asset/application/AssetNasScanPatrolWorker.java:48`, `asset/application/AssetJobWorker.java:26`, `directory/LegacyDirectoryProjectionScheduler.java:10`, `storage/StorageObjectIntegritySweepService.java:36`, `nas/initialization/NasProjectIntakeWorkerConfiguration.java:19`.

## Uncovered Adjacent Writers

1. `AssetJobRepository.findPending()` selects global checksum jobs without the intake-owner predicate. `AssetJobWorker` reads a file then `BimAssetRepository.updateChecksum():1280` writes its checksum without this project fence. A shared FileWorkGate helps maintenance drain but is not per-project ownership.
2. `StorageObjectIntegritySweepService.loadCandidates()/markVerified()/markRepairRequired()` have no reviewed intake-owner exclusion. They can update verification or repair state for active object versions. This is not proof of corruption, but it prevents claiming that all metadata writers are mutually excluded.
3. `LegacyDirectoryProjectionJob/Repository/Service` use their own workspace/lease/CAS controls; no intake-owner predicate or `NasLegacyExecutionFence` was found. Their global auto flag cannot pause only the target project.
4. Failure reclassification and auxiliary governance hash/evidence paths are not all proven covered by the principal admission fence. Do not infer complete subsystem coverage from the fenced `requireItem()` path.

No formal queue/state query was made to measure these risks. The nineteen `NasLegacyIntakeFenceMysqlIntegrationTest` cases exist, but they were conditional skips in the current clean-package log. The new U runtime had legacy consumers disabled; its PASS is not a simultaneous real-legacy-consumer race test. Historical independent evidence may be reused only after its source/SQL identity is matched.

## Smallest Reviewable Rollout Shape

For a later approved controlled cohort, preserve the existing legacy properties for unrelated projects and rely on the reviewed project handoff for the principal scan/migration paths. Prepare the following only in an unreferenced candidate overlay, not the running formal configuration:

```properties
delivery.nas.initialization.enabled=true
delivery.nas.initialization.worker.enabled=true
delivery.storage.nas-copy-cleanup.enabled=false
```

This fragment is not a complete executable configuration: pinned NAS authority/FileStore/helper/Python identities, temporary directory/capacity, content safety and exact existing queue/maintenance values must also be admitted. Do not add invented `legacy.project-exclude-ids` or intake concurrency properties. Root must authorize exact runs through the management API; the consumer polls eligible runs globally rather than an approved-project property.

Before each target-project start, the release plan must explicitly account for its pending/running checksum, projection, integrity/reclassification and in-flight legacy tasks. If an adjacent writer cannot be proven idle/excluded and prevented from re-admission for the bounded window, do not claim a no-impact single-project activation. Available global disable flags would affect other projects, so that tradeoff needs a separately authorized maintenance window or a narrow follow-up fence implementation. No such change is made by this audit.

Old V109 b350 does not contain this new ownership fence or maintenance API. Application rollback must first safely drain/stop the new runtime and preserve its task/intent history; an old service cannot be told to honor a new state-file gate by assertion. The separate owned old-JAR/V115 compatibility rehearsal is still required. The audit does not authorize old/new writer JVMs against the same database at the same time.
