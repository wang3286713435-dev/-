# V106 Backend Reconstruction Acceptance

Date: 2026-10-18

Verdict: BACKEND_ARTIFACT_EQUIVALENCE_VERIFIED / NOT_RELEASED.
The historical Git ancestry is not restored. Adoption of this newly audited
recovery repository as the next development baseline requires a separate
decision. The existing source-baseline gate is not bypassed or changed.

## Repository

- Independent repository:
  `/Users/vc/.zhuoyu-delivery/recovery/v106-source-20261015/reconstructed-source-candidate`.
- Branch: `codex/v106-source-reconstruction-20261018`.
- Verified starting snapshot: historical V102 `c812e980` (3,125 entries).
- Recovery commits through V105: `d9b9253 -> 0780d4a -> c547e4d -> 8140221 -> e229de2 -> 1c9b412`.
- These are new recovery commits, not recreated historical commit identities.
- The shared dirty main, Collab frontend, miniapp source and production remain
  outside the write scope. This is a backend/contract reconstruction, not proof
  that every historical frontend, Worker, document or deployment script is restored.

## Recovery Method

The private August patch catalog was hash-verified before each batch. Reported
failed historical tool calls were excluded. Only reviewed source-root prefixes
were translated into this independent repository; mixed patches were narrowed
to the selected backend, shared-contract or isolated-test-script sections.
No historical shell, SQL, deployment or maintenance command was replayed.

The final five backend class families were reconciled against the formal class
files using read-only `javap` output. Restored changes are: the 12M properties
JSON budget; authenticated idempotent upload-create replay; paused-node access
to existing attempts; exact READY publication reconciliation; and terminal READY
cleanup fencing. Statement wrapping was also restored to match formal debug
line tables. One old SQL assertion was updated to the formal ACTIVE/PAUSED and
non-revoked-node rule. No new product behavior was introduced by this recovery.

## Byte-Level Verification

The formal V106 JAR is:
`/Users/vc/.zhuoyu-delivery/releases/bim-lw-v106-ready-cleanup-fence-20260830-194223/staged/delivery-app-v106-ready-cleanup-fence-9816261a.jar`.

- Formal SHA-256: `5da4d44f6758f458b05d0933044a20f568133a698cedadb6bafeb64cfc981b72`.
- Reconstructed JAR SHA-256: `d1bc3f39e88ff294434a8c9e3df9fde7a8e350b59785d472f9b78f05dc33428a`.
- Company class files: 2,989 formal / 2,989 reconstructed; SHA-256 differences 0.
- Application resources, including migration SQL: 105; differences 0.
- External dependency JARs: 110; differences 0.
- Full ZIP/JAR hashes differ. The rebuilt ZIP is not claimed to be the original
  archive or original source commit.

Intermediate class matches were verified against retained release JARs:
V102 `df3c1098`: 2,882/2,882; V104 `aeb43141`: 2,915/2,915;
V104 `81889e89`: 2,920/2,920; V105 `91003fcd`: 2,956/2,956.

## Tests And Shared Contract

- Offline `clean package`: all 10 modules SUCCESS.
- Backend: 3,416 total; 0 failures; 0 errors; 160 conditional skips.
- Real MySQL, MinIO, COS, NAS synchronization and three-client end-to-end
  acceptance are not claimed by this batch.
- Shared contracts: 67/67; typecheck PASS; runtime generated-contract check PASS.
- Formal OpenAPI was retrieved read-only; SHA-256:
  `06bfa94c5f61d6f8715efc4a63d913de67e918b4421482d4d3235091e9982640`.
- Dependencies were installed with the frozen existing lockfile and lifecycle
  scripts disabled into this private recovery directory; the lockfile did not change.
- `git diff --check`: PASS.

Initial recovery test failures were retained rather than hidden: an old
ACTIVE-only assertion and a missing V105 isolated-script file were restored,
then the complete suite and final clean package were rerun successfully.
The recovered isolation scripts were not executed against any environment.

## Migration Hashes

- V103: `d5f96bc09908110022fc2d55baf7eeebe153ac7709c0b5d4e177168dc8e0fb87`.
- V104: `c2e7be413346344214806219f7a814d61d92507698092f262f5b4f38eac0addf`.
- V105: `7f57b3e0c468d99cb5f8a015642d3a83dcd861e0d05625a6d462b0855a5b86f4`.
- V106: `b694726a391ce4694b2d68cc36f6c96d8edd965bdc3a5d7251233226f11e0bf3`.

No migration was executed. No new migration version is allocated here.

## Private Evidence

Directory: `/Users/vc/.zhuoyu-delivery/recovery/v106-source-20261015`.

- `v106-recovered-final-class-comparison.json`.
- `v106-resource-comparison.json`.
- `v106-recovery-clean-package.log`.
- `formal-v106-current-openapi.json`.
- `recovered-platform-contracts-tests-isolated-deps.log`.
- `historical-patch-output-status.json`.
- `v106-final-class-review/` (read-only class disassembly evidence).

## Production Boundary

Read-only observations: 8080 PID 17076, health HTTP 200/UP, original formal
JAR path and SHA unchanged; NAS project root readable. Raw root listing has
34 directories and is not represented as a completed project reconciliation.

No database, NAS file, MinIO/COS object, queue, Worker, project policy, service
configuration, deployment or public static site was changed. NAS P1-P8 product
work remains gated until the recovered-baseline decision. No full NAS/MinIO
alignment or completed initialization is claimed.
