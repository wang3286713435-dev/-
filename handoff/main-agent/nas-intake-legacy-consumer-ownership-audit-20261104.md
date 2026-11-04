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

## Adjacent Writer Reachability During New-Project Intake

The absence of an intake-owner predicate alone is not a demonstrated concurrent write defect and is not a reason to add a new global stop or safety framework. The following narrows the earlier audit to the actual newly created project path. It does not establish equivalent behavior for rebuilding an existing project with historical jobs.

1. **Checksum jobs:** `AssetJobRepository.findPending()` and `BimAssetRepository.updateChecksum()` have no intake fence, but intake registration/publication never creates `CHECKSUM_CALC` jobs. `ChecksumApplicationService.createSingleFileChecksum()` rejects an existing checksum and calls `StorageService.ensureReadable()` before job admission. A new inventory draft has no active OBJECT_STORED object and is rejected before the INSERT; successful intake publication atomically writes its checksum, after which that command rejects it as already calculated. Batch selection excludes CONTENT_VERIFICATION_PENDING and again requires readability. Thus missing fence code is not proof that a checksum writer can enter this new-project window. Previously admitted jobs on existing projects remain a different operational case.
2. **Integrity sweep:** before first publication the new project has no active OBJECT_STORED version and cannot be selected. After a file publishes, a globally enabled sweep with an Autopilot RUNNING operator may inspect that published object, even while other files remain in intake. Its writes bind exact objectVersion/file/storageObject and require active/deleted/storage_state predicates; they update verification time or, after at least two failed observations, repair state. No harmful source/path/revision overwrite has been demonstrated by this source review. This is not a claim that the sweep is globally idle or that a simultaneous runtime test passed.
3. **Directory projection:** automatic scheduling defaults false. If enabled, the new LEGACY_HYBRID workspace defaults FALLBACK and can acquire a projection job. Both intake and projection reuse the project's canonical directory records and relative paths. Projection's file binding requires exact project/path/rowVersion, and explicitly does not UPDATE an already identical directory binding. It may maintain its own projection job/workspace state, but no incorrect directory rewrite has been demonstrated for the new intake path. Its global flag is not a project exclusion, and is not proposed as the default rollout mechanism.
4. **Governance/reclassification:** auxiliary checksum enrichment requires a pre-existing SUCCEEDED legacy `data_asset_scan_tasks` row plus a pending governance item/candidate. Failure reclassification selects legacy objectification FAILED/RETRY_WAIT items. New intake creates neither that legacy scan/governance chain nor objectification queue items: its publication reuses `publishMirroredObject()` directly in the fenced intake transaction. No newly admitted side writer is established by merely finding these selectors elsewhere in the codebase.

Source anchors: `ChecksumApplicationService.createSingleFileChecksum()/createBatchChecksum()`, `StorageService.ensureReadable()`, `NasIntakeCanonicalPublisher.register()`, `StorageMigrationApplicationService.publishProjectIntakeMirror()/publishMirroredObject()`, `LegacyDirectoryProjectionRepository.bindFileIfUnchanged()`, `StorageObjectIntegritySweepService.loadCandidates()/markVerified()/markRepairRequired()`, `StorageHighConfidenceSourceGovernanceApplicationService.pendingChecksumScan()`, and `StorageObjectificationFailureReclassificationService` legacy item selector. This clarification is documentation only; none of those product paths was modified.

No formal queue/state query was made to measure these risks. The nineteen `NasLegacyIntakeFenceMysqlIntegrationTest` cases exist, but they were conditional skips in the current clean-package log. The new U runtime had legacy consumers disabled; its PASS is not a simultaneous real-legacy-consumer race test. Historical independent evidence may be reused only after its source/SQL identity is matched.

## Smallest Reviewable Rollout Shape

For a later approved controlled cohort, preserve the existing legacy properties for unrelated projects and rely on the reviewed project handoff for the principal scan/migration paths. Prepare the following only in an unreferenced candidate overlay, not the running formal configuration:

```properties
delivery.nas.initialization.enabled=true
delivery.nas.initialization.worker.enabled=true
delivery.storage.nas-copy-cleanup.enabled=false
```

This fragment is not a complete executable configuration: pinned NAS authority/FileStore/helper/Python identities, temporary directory/capacity, content safety and exact existing queue/maintenance values must also be admitted. Do not add invented `legacy.project-exclude-ids` or intake concurrency properties. Root must authorize exact runs through the management API; the consumer polls eligible runs globally rather than an approved-project property.

Before each target-project start, account for actual admitted legacy work and the trigger/selection/write conditions above. A demonstrated harmful concurrent writer would justify a separately reviewed narrow fence; simply failing to find a shared fence does not. Do not globally pause unrelated projects by default. Runtime overlap/performance evidence remains distinct from this source-level reachability review, and no universal "all metadata writers mutually excluded" claim is made.

Old V109 b350 does not contain this new ownership fence or maintenance API. Application rollback must first safely drain/stop the new runtime and preserve its task/intent history; an old service cannot be told to honor a new state-file gate by assertion. The separate owned old-JAR/V115 compatibility rehearsal is still required. The audit does not authorize old/new writer JVMs against the same database at the same time.
