# C2 formal-release preparation, not approval

Status: **PREPARED / NEW_HUMAN_APPROVAL_PENDING / NOT_RELEASED**.
This work is on the separate
`codex/nas-generation-c2-release-preflight-20261031` branch. The C2 product
and sealed acceptance package remain unchanged.

## Candidate and independent review

- Product `d358ba01efdebd68cb30b69413c9bf762ce5584d`;
  fixed C2 handoff `978c5aa16e6bd9589654e4f7a8b92a220296bf31`.
- JAR SHA `68f3e8227492385e38981587b43d50136c2d766c8fde67208597b8f4b98c7913`.
- Independent final report SHA
  `d8914f6ed67760afa8cbdd0616293a2419867df65e5c483411a3a9d8a1001980`:
  GO_FOR_FORMAL_RELEASE_REVIEW / NOT_RELEASED / FORMAL_C3_NOT_ACCEPTED.
- The rejected C1 JAR c778 and original reports remain retained. No C1
  approval or earlier GO wording may be used to ship C1.
- No new migration; same V109. No DataHub/Collab static change, miniapp,
  Worker, gateway, BIM-policy or physical cleanup change.

## Local preparation directory

`/Users/vc/.zhuoyu-delivery/releases/nas-generation-c2-v109-preflight-20261031-035905`

The directory contains the fixed C2 JAR, both pinned helpers, protected
scanner replay directory, unreferenced safety properties, staged unique-label
LaunchAgent, previous application/LaunchAgent/configuration copies, review
copy and guarded scripts. Configurations/backups are0600, native helpers and
candidate JAR0400, directories0700. No credentials or private-key values
were added to Git or the manifest.

Preparation manifest SHA after tightening the public-read approval guard:
`d56090a6a046dbfb5b08e1588baa160cbca69c2c0681998860528c105da8c123`.
The initial manifest remains in the evidence directory. Operations script
SHA: `ef14ea0d0fabb955b37462b17bbcc6f664618f44f9764247a3a0defa9cbe38e9`.
The product JAR did not change during this script-only update.

Paths:

- `preparation-manifest.json`: identity, protected-file hashes and baseline.
- `approval.template.json`: **humanApproved=false**, not authorization.
- `scripts/preflight-readonly.sh`: reads state and writes local receipts.
- `scripts/database-backup.sh`: requires new exact C2 approval.
- `scripts/release.sh`: requires approval, completed backup and safe window.
- `scripts/post-release-smoke.sh`: application identity/health/schema receipt.
- `scripts/rollback.sh`: guarded, idempotent application rollback only.

**approval.json does not exist; no formal database backup has been made by
this preparation.** The release/backup/rollback entrypoints were executed
without approval and correctly rejected before operating. A real application
rollback or formal stop/start rehearsal was not performed.

## Read-only formal observations

03:36:55 China time: managed/listener PID72572, actual A JAR SHA b350,
health UP, Flyway109:0:106, BIM4/11/4/4/0, node2PAUSED, AutopilotRUNNING.
All referenced private configurations had0600 permissions. Free disk was
30,612,090,880 bytes. C3 source gates were complete/applied and source
versions were173/172/172. A formal project506 scan9627 was running, so this
was not a release window.

The preparation's real read-only check subsequently passed identity,
configuration/helper/Python/mount fingerprints and ClamAV PING. It records
PREPARED_NO_SWITCH, not all release gates satisfied: scan9627 still running,
AutopilotRUNNING, no active queue, no paused Autopilot job and no active C3
migration. It does not alter those states.

Seven other legacy migration rows remain RUNNING with unchanged June/July
startedAt/updatedAt and no completed target. They are not C3. Fresh03:51:19
bounded observation captures the actual read-only session flag, query text,
hash and per-file queue/lease counts0. Migration count1 includes the legacy
row itself. These remain HOLD, not proven safe to clear and not proof of
global writer exclusivity. No statuses were changed.

Receipts are under
`/Users/vc/.zhuoyu-delivery/acceptance/nas-generation-recovery-20261031/evidence/`:
`c2-formal-preparation-readonly.json`, `c2-inflight-ledger-readonly.json`,
`c2-legacy-inflight-receipt-readonly.json`, and
`c2-queue-status-inventory-readonly.json`. Independent governance classified
the seven records separately and is not asked to repeat queries.

## Guards and planned sequence

Operations tests: **8/8**, including missing/C1/wrong-scope/oversized grants,
PID+listener+health drain, exact JAR command matching, streamed backup hash,
preservation of successful domain changes and BIM/control/gateway rejection,
and real CLI denial before process access. Red/green logs are retained.
The CLI test also exposed and fixed macOS /var realpath entrypoint handling.
These are guard tests, not a live rollback rehearsal.

After new human approval only:

1. Record that approval with exact C2 SHA/cohort/budgets; never copy the
   false template as a true grant without a real human response.
2. Coordinate with governance, wait for its current short metadata batch and
   the formal scan to end naturally. Recheck current identities/configs,
   fresh impact/CAS evidence, all relevant inflight work and exclusive C3
   writer scope; do not rely on this dated snapshot.
3. Complete the streamed full MySQL backup, verify gzip completion/hash and
   sufficient disk. This verifies backup readability, not full restore.
4. Via the existing authenticated administrator action, briefly pause
   Autopilot only when no active queue exists. Before and after pausing,
   require no paused historical Autopilot jobs: the existing resume action
   otherwise could requeue unrelated old paused jobs. Do not hand-update
   the database or create a new activation workaround.
5. Strict preflight requires no RUNNING scan, no active queue, no C3
   PENDING/RUNNING migration, AutopilotPAUSED, matching fingerprints and a
   validated backup. Stop the old unique label and wait for old PID gone,
   no8080 listener and old health unreachable before bootstrap.
6. Start the unique staged label; require managed PID=listener PID, actual
   argv/JAR/hash/plist consistent, health UP and unchanged V109 history/BIM
   controls. The script records APPLICATION_SWITCHED_PENDING_AUTHENTICATED_
   RESUME_AND_C3_ACCEPTANCE, never a false whole-batch RELEASED.
7. Restore Autopilot through the authenticated audited UI action, verify
   original operating state and no unintended historical job revival.
   Process only the approved C3 scope and stop/pause on the first failure
   or budget risk. Do not run unlimited ticks/retries or expand roots.
8. Governance separately verifies actual old/new fixed content, permissions,
   Range and source alignment before any C3 acceptance claim. Do not infer
   all-file or minimum-role/preview/stability acceptance from C2 tests.

The requested read authorization is NAS2GiB / MinIO3GiB, public Range at
most3MiB and **no COS transfer**. These are operator/measurement limits,
not newly implemented platform-wide network quotas. Count reads and retries
and stop before exceeding them; 100MiB per file is not unlimited traffic
authorization. Do not invoke a large-file endpoint that implicitly prepares
COS under a COS0 budget.

## Rollback and remaining boundary

Rollback accepts only its approved C2 identity or an already restored A
identity; it never kills an unknown listener. It drains C2 before starting
the previous label, restores the old application/configuration references,
keeps V109 and all successful C3/A10 domain data, and rechecks BIM/control/
gateway fingerprints. It never restores the full database over later
business writes or deletes NAS/MinIO content. If Autopilot is paused, the
receipt explicitly requires authenticated restoration; application UP alone
is not a fully restored operational state.

Formal cutover and C3 acceptance remain unauthorized. B224, seven historical
records, D archives and remaining root/project coverage are not closed by
this package. Main will continue the separate B manual-governance candidate
while waiting, without editing C2 sealed artifacts or issuing formal writes.
