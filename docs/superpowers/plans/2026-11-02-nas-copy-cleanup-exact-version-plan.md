# NAS Copy Cleanup Implementation

Candidate baseline: `3e9f1af570831eb2b1ed5326f9d85acfae96551b`. Owner: main, backend only. Independent root owns evidence `copy-cleanup-plan/revision2` and new black-box fixtures. No formal environment changes.

- [x] Discover current/historical cleanup scope, reference metadata and original authorized requirements.
- [x] Freeze the minimal application contract and proof/fence boundaries in the paired design.
- [ ] P1: incremental pure policy/manifest red-green; DTO/controller contract with default-off semantics.
- [ ] P2: candidate V114 durable plans/items/commands/key fences and actual SQL race/rollback tests.
- [ ] P3: schema-complete conservative reference inspector and current-source proof adapter.
- [ ] P4: shared-config exact MinIO transport, uncertain outcome recovery and explicit bounded execution/pause/retry.
- [ ] P5: independent new-schema/new-bucket HTTP acceptance, full backend/contract regressions and cleanup receipts.
- [ ] P6: establish the minimal enforced legacy Autopilot/intake drain boundary; report any remaining rollout gap rather than claiming coexistence.
- [ ] P7: final hashes/commit sequence/NOT_RELEASED report, with no formal migration or object deletion.

Each policy/state increment starts with a single failing behavior test. Keep first failure evidence and do not weaken old assertions. Real MinIO tests must delete only through the new product capability, never an unversioned helper. New test resources must have exact ownership and cannot stop the shared MySQL or retained 18184/18185 environment.
