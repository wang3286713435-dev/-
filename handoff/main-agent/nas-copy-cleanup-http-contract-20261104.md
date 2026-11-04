# Exact-Version Cleanup HTTP Candidate

Status: source contract frozen; NOT_RELEASED. No formal migration, deletion, NAS mutation or Worker startup is authorized by this document.

Base: `/api/data-steward/storage-copy-cleanup`. The controller, application and cache filter exist only with `delivery.storage.nas-copy-cleanup.enabled=true` and outside `bim-worker-gateway`. Default is off. Every operation resolves the current company identity; the application requires current SUPER_ADMIN and current project access. Authorization is rechecked under the shared mutation locks before writes. All scoped responses, including early security/CSRF/maintenance failures, are `Cache-Control: no-store, private`.

| Operation | Method and suffix | Body / query |
| --- | --- | --- |
| prepareNasCopyCleanupPlan | POST `/plans` | `projectId`, unique positive `storageObjectIds` (1..100), `cutoffAt`, positive `maxDeleteBytes` |
| getNasCopyCleanupPlan | GET `/plans/{planHandle}` | optional positive `afterSequence` (1..4294967295), `limit` (1..100, default 50); omit cursor for first page |
| executeNasCopyCleanupPlan | POST `/plans/{planHandle}:execute` | `manifestSha256`, `expectedRowVersion`, `limit` (1..10) |
| pauseNasCopyCleanupPlan | POST `/plans/{planHandle}:pause` | `manifestSha256`, `expectedRowVersion` |
| retryNasCopyCleanupPlan | POST `/plans/{planHandle}:retry` | same bounded body as execute; original DELETE_REQUESTED/OUTCOME_UNKNOWN intent only |

All POST operations require an `Idempotency-Key` of 1..128 printable non-whitespace ASCII characters. Replays bind actor/project/plan/request; they do not authorize another batch. Handles are `ncp_<canonical lowercase UUID>` / `nci_<canonical lowercase UUID>`. Requests are wrapped in the existing ApiResponse envelope on return, not on input.

The generated consumer file is `packages/platform-contracts/src/generated/nas-copy-cleanup-contracts.ts`. It contains only safe plan/item/status/count/receipt information. A preparation readback failure returns `RELOAD_REQUIRED` and the committed plan handle, not a false rollback claim. Physical tuples, storage keys, versions, NAS paths, provider configuration and private command IDs are not response fields.

Generation gate: `pnpm generate --nas-copy-cleanup-only` and `pnpm check:generated --nas-copy-cleanup-only`, with `PLATFORM_OPENAPI_URL` set to the owned runtime. The generic generator checks cleanup when those conditional routes are present; it does not demand them from a default-off server.

Evidence for this increment: controller red missing class -> green; read/command routing red 404 -> green; malformed-request cache red -> green; enabled context missing Clock red -> explicit production constructor green; downstream maintenance cache replacement red -> scoped wrapper green. Focused entry suite 10/10. OpenAPI record-field/operation/privacy gate passed. Platform-contract suite 74/74 with the actual backend unit export; typecheck passed. These are not a substitute for runtime HTTP, real SDK deletion or full union acceptance, which remain pending at this checkpoint.

Preserved resources: the retained F3 JVM on 18184 and its MySQL/MinIO/ClamAV are not owned by this increment and must not be stopped or reused. Use a new owner/schema/bucket and random loopback runtime port. V111 SQL and the exact core drain implementation remain unchanged. Do not treat historical NULL object versions as deletion candidates.
