# V106 Development Baseline Adoption

Date: 2026-10-20
Decision: USER_APPROVED_RECONSTRUCTED_DEVELOPMENT_BASELINE / NOT_RELEASED.

The user explicitly confirmed adoption after reviewing the 2026-10-18 recovery
result. Development continues from recovered commit
`07705abda55a55e1b07dd8b1fe9d530319fdd3e1`, not old shared main V102.
Historical formal Git ancestry remains unavailable; no historical commit identity
is recreated or claimed. The original reconstruction receipt is unchanged.

Before adoption, all 1,895 receipt source-file hashes were rechecked against the
adopted Git tree; differences: zero. The immutable reconstructed JAR and recovery
bundle hashes also match the receipt. Existing proof covers 2,989 identical
company classes, 105 identical resources and 110 identical dependency JARs.
The complete backend test result remains 3,416 / 0 failures / 0 errors /
160 conditional skips, not a claim of live NAS synchronization acceptance.

The new development worktree is independent of the protected dirty shared main:
`/Users/vc/.codex/worktrees/nas-authoritative-v106-20261020/数字化交付平台`,
branch `codex/nas-authoritative-v106-20261020`.

## Scope

The approved 2026-10-08 NAS initialization design and plan now continue at P1.
P0 is satisfied by explicit adoption plus independently verified reconstruction,
not by pretending the original formal commit is an ancestor. The source gate
must validate the pinned adoption record, original receipt, adopted tree,
source-file inventory, immutable reconstructed JAR and formal migration bytes.
The original exact-formal-ancestry path remains supported.

No production deployment, database reset/migration, NAS mutation, object-store
business write, queue mutation or BIM execution is authorized here. P8 still
requires separate formal release approval. Existing accounts, project setup,
contracts, shares, file/version identities and READY artifacts are preserved.

## Read-Only Runtime Observation

2026-10-20: 8080 listener PID 17076; health HTTP 200, UP. No service was restarted.
This observation is not a fresh Flyway, queue or full NAS/MinIO reconciliation.

The approved historical spec/plan are imported unchanged. Their old P0/blocker
statements describe the then-current state and are superseded by this dated
decision only for the recovered development-baseline gate.
