# NAS initialization P2B project preparation

Date: 2026-10-23
Status: PROJECT_PREPARATION_ISOLATED_PASS / NOT_RELEASED
Parent: 3ddece7261eda4d27ed77b7d9f672e357bf926e1

## Scope

- Added a server-owned project provisioning port and application adapter. New NAS roots use the existing DataHub project, sequence allocator, grants, directory workspace, event/audit and Collab space/team/discussion services. No new file ledger or object-store marker is created.
- A selected owner must be a live COMPANY employee. Their PROJECT_ADMIN grant is additive and has independent MANUAL provenance. Existing frozen SUPER_ADMIN grants are retained; no company-wide grant is added. Without an owner, only the frozen super-admin set receives project access.
- Existing project metadata and memberships are retained. Existing Collab roles and permissions are not reseeded; only entirely missing default roles are initialized. Disabled roles remain disabled.
- Initialization coordinates fresh NAS proof, admission, project preparation and one durable QUEUED run in a READ COMMITTED transaction. A late source change or infrastructure/audit/event failure rolls the transaction back. Exact request replay skips provisioning; changed owner/mode/request scope is rejected.
- The operation prepares an initialization run only. It does not inventory files, objectify, publish a generation, or claim HEALTHY.

## Candidate migration

`V110__nas_project_owner_reference.sql`

SHA-256: `11566f26c30a0edbc6d94c44041eb7eec940d7b701e2c1e08ef1d35f9821f8ed`

- Optional `core_projects.project_manager_user_id` references the real employee. Free-text manager fields are not inferred or backfilled.
- Discovery admission retains a request digest for exact new-project replay.
- Formal remains V106. Future upgrade must validate V106 -> V107 -> V108 -> V109 -> V110; no candidate migration was applied to formal.

## Verification

Reproduce: `bash scripts/dev/check-nas-initialization-state-isolated.sh`.

MySQL 8.0.39 and 8.4: **58 tests each; failures 0, errors 0, skipped 0**:

- State core 13; progress policy 2; root scanner 11; root admission/coordination 17; controller 6; real project/Collab provisioning 8; adapter unit 1.
- Ten concurrent initializations yield one run and one infrastructure call.
- Real Collab space, owner membership, default roles and discussion are created. Missing-role repair preserves customized permissions and disabled roles.
- Event and discussion failures roll back DataHub and Collab changes; invalid owners cannot create projects/grants; storage service receives no calls.
- Fresh migration and V109 -> V110 preserve legacy rows/history; repeat migration executes zero changes; owner FK rejects missing users.
- Tests use disposable schemas and local temporary filesystem roots, not the live NAS. All runner-owned schemas, containers and volumes were cleaned.

Private evidence copy: `/Users/vc/.zhuoyu-delivery/acceptance/nas-initialization-p2b-20261023/project-preparation-isolated-run/`.

No new unified JAR/runtime HTTP/OpenAPI acceptance is claimed in this checkpoint. The previous V109 JAR fingerprint does not represent this change.

## Read-only formal comparison

Observed during this checkpoint: PID 17076, original V106 JAR command, health UP, MySQL 8.0.39, Flyway V106 / failed 0, Autopilot RUNNING, BIM jobs/attempts/artifact sets/READY 4/11/4/4. The four candidate initialization tables are absent from formal.

No production restart, migration, configuration or queue change; no NAS/MinIO/COS mutation. Normal pre-existing Autopilot/audit activity was not frozen, so this is not a whole-database zero-write claim.

## Remaining P2 work

- Guarded start/resume/rebind HTTP commands and recoverable preflight/current-run fields.
- Runtime OpenAPI and generated TypeScript contract, authenticated 18184 acceptance, full backend build.
- P3 inventory and P4-P8 remain pending. Nothing in this checkpoint authorizes formal deployment or full-project rebuilding.
