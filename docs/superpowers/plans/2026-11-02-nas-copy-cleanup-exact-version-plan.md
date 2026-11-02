# NAS Copy Cleanup Implementation

Candidate baseline: `3e9f1af570831eb2b1ed5326f9d85acfae96551b`. Owner: main, backend only. Independent root owns evidence `copy-cleanup-plan/revision2` and new black-box fixtures. No formal environment changes.

- [x] Discover current/historical cleanup scope, reference metadata and original authorized requirements.
- [x] Freeze the minimal application contract and proof/fence boundaries in the paired design.
- [ ] P1: incremental pure policy/manifest red-green; DTO/controller contract with default-off semantics.
- [ ] P2: unfrozen candidate V115 durable plans/items/commands/key fences and actual SQL race/rollback tests. Large-file V114 is owned separately; this C slice skips the absent V114, and full fresh acceptance must be rerun after its integration.
- [ ] P3: schema-complete conservative reference inspector and current-source proof adapter.
- [ ] P4: shared-config exact MinIO transport, uncertain outcome recovery and explicit bounded execution/pause/retry.
- [ ] P5: independent new-schema/new-bucket HTTP acceptance, full backend/contract regressions and cleanup receipts.
- [ ] P6: establish the minimal enforced legacy Autopilot/intake drain boundary; report any remaining rollout gap rather than claiming coexistence.
- [ ] P7: final hashes/commit sequence/NOT_RELEASED report, with no formal migration or object deletion.

Each policy/state increment starts with a single failing behavior test. Keep first failure evidence and do not weaken old assertions. Real MinIO tests must delete only through the new product capability, never an unversioned helper. New test resources must have exact ownership and cannot stop the shared MySQL or retained 18184/18185 environment.

## C P2 Slice, 2026-11-02

- [x] Rename the unapplied cleanup candidate to V115; historical SQL unchanged.
- [x] Deterministic multi-reference key ordering/deduplication, frozen physical tuples and current rereads.
- [x] Real two-connection swapped-attempt/deferred-fence/version-drift tests and same-key alias deduplication.
- [x] Existing raw storage URI/key, mobile artifact, inventory manifest and delivery-reference writer guards.
- [ ] Integrate W3's real V114 `data_file_content_evidence.storage_object_id`; main adds V115 INSERT/UPDATE guards, inspector retention and complete fresh/catalog acceptance. The current 22-FK expectation must not be kept after this merge.
- [ ] Repository/API/cleanup SDK orchestration and release gates remain main-owned; not part of this slice.

Evidence: `../evidence/2026-11-02-nas-copy-cleanup-c-p2-slice.md`. V115 remains unfrozen and NOT_RELEASED.
