# Single-file read repair A: formal release

## Verdict

**RELEASED** at 2026-10-31 00:43:54 Asia/Shanghai. This is the release of the
administrator capability, not acceptance of the ten repaired files or all
company project content. The human explicitly approved controlled backend
and DataHub release and handoff to content governance.

The release used the owned clean branch
`codex/nas-content-governance-prerequisites-20261030`, not the dirty shared
main checkout. Product source is
`57073f5fdbe6ee1f46d80ef3de6d0459c87387df`; release-operations source is
`0e4b2b816aed7088b1e4d79211232f0d78e1cf99`.

Order after candidate evidence `01b7cd2`:

1. `7bc5a1f` exact release, static deployment and rollback operations.
2. `35010fc` allow staging while a scan runs; switching still requires idle.
3. `0e4b2b8` application rollback preserves later legitimate domain repairs.

No migration, Collab/miniapp release, new project import, content repair,
NAS/MinIO byte write, BIM task or Worker/strategy change was performed by
this release.

## Exact runtime and artifacts

- LaunchAgent: `com.zhuoyu.datahub.backend.v109.readrepair.57073f5.20261031`.
- Managed PID = 8080 listener PID = actual JAR process: **72572**.
- JAR: `/Users/vc/.zhuoyu-delivery/releases/nas-read-repair-v109-20261031-002851/staged/delivery-app-v109-read-repair-57073f5.jar`.
- JAR SHA-256: `b350cc3422a399f6fdee8c51c0d933165dc9e77838517a1dee379669aa873b70`.
- Five consecutive health probes: UP; elapsed 9/9/7/7/4 ms.
- Flyway: V109, 106 successful records, zero failed; full history hash unchanged.
- Runtime OpenAPI SHA-256: `ac0a14973eebf18264b75ee5fa96285cff77b2f5111a84a5510c6fb2387df742`.
- Canonical OpenAPI SHA-256 excluding servers: `3cba0578101460a1fe58d98d95b6999246acdda2f4b1c4271251b136e5fae19c`.
- DataHub candidate tree SHA-256: `3ab90ad5b48a8bd8fff272401287a4b525eedca500947560673a466c03f7dffa`, 118 candidate files.
- Deployed tree additionally retains old content-addressed chunks: 337 files, each checked against its staged SHA.
- Public index SHA-256: `7c30e5f188d5646986a4522d2b7adaa770e4977ec82cc4a77cd4b8566cba42dc`.
- Nginx config SHA-256: `7dafd82a790601bfb20c0376af872940af017904eb1ff5a0192c7ff875b1fc59`.
- Public static root: `/opt/zhuoyu-datahub/releases/read-repair-57073f5-20261031`.

The 2,989 existing application/module classes are byte-identical to the
current CORS package; 20 maintenance classes are added. All 106 migration SQL
resources are byte-identical. The JAR was not rebuilt for documentation or
operations-only commits.

## Gates and actual scope of testing

Candidate evidence remains under
`/Users/vc/.zhuoyu-delivery/acceptance/read-repair-1793377057876-2c61d0/evidence`:

- Backend clean package: 3,501 tests, zero failures/errors, 187 pre-existing conditional skips.
- Focused Java 42/42; source-reader helper 3/3.
- DataHub 147/147, typecheck/build; contracts 67/67 and typecheck.
- Isolated runtime: 16 parent groups, including one browser aggregate; browser 10/10. These are not 26 independent parent groups.
- Fresh MySQL 8.4 V1 through V109: 106 successful, zero failed.
- Candidate containers, credentials and 18184/15175 listeners were removed.

Additional release gates:

- Five operations tests passed, including wrong authorization, partial drain,
  static-root drift and preserving legitimate later content repairs.
- Read-only rollback rehearsal verified exact current CORS JAR/plist/config
  backups and rejected an incorrect approval; no interruptive rollback was
  performed as a test.
- Original scan 9618/project517 was allowed to finish naturally. No scan or
  objectification job was running at the switch gate. No queue was paused or
  rewritten to manufacture a release window.
- Bootout waited for the old PID to disappear, 8080 to have no listener and
  the old health endpoint to become unreachable before bootstrap.
- Managed/listener/ps/plist identity and candidate SHA were checked before
  static deployment and again after deployment.
- Both local and public anonymous maintenance calls were denied; valid exact
  Viewer origins remained allowed, the lookalike origin remained denied.
- `/` and `/admin/file-read-repairs` returned the exact new public index.
- `PLATFORM_OPENAPI_URL=http://127.0.0.1:8080/v3/api-docs pnpm --dir packages/platform-contracts check:generated` passed against formal runtime.
- A normal existing SUPER_ADMIN browser session opened the actual formal
  route. Asset Governance > Single-file read repair, exact-target form,
  preview button and receipt rollback form were visible. No form was
  submitted; no browser credential was extracted.
- New logs had zero ERROR, Exception, HTTP-5xx or credential-assignment
  markers at the check. This bounded marker scan is not full request or
  sensitive-data coverage proof.

## Configuration and preserved state

The maintenance entry is enabled by the new 0600 private configuration;
local-test filesystem acceptance is false. The immutable source reader is
0400 within a 0700 directory, with its hash and the canonical Python hash
pinned. The live SMB mount type and identity digest were rechecked.

Configuration path:
`/Users/vc/.zhuoyu-delivery/releases/nas-read-repair-v109-20261031-002851/private/application-read-repair.properties`.

No new secret was required. Existing private references and their hashes
were preserved. The application also retains both exact Viewer origins and
the public Viewer origin from the released CORS fix.

BIM jobs/attempts/artifact sets/READY/active bindings stayed **4/11/4/4/0**.
Node, job, attempt, READY and policy hashes were unchanged; node2 remains
PAUSED. Runtime discovery/submission/gateway/worker/retry/activation switches
remain false, Viewer remains true. Persisted global/project505 policies are
still enabled=1 but dormant; they were not changed and must not be described
as disabled policies.

18443/18444 PID/command fingerprints were unchanged. This release does not
claim fresh mTLS/certificate health or repair their prior certificate issue.
Autopilot remains RUNNING. MinIO readiness returned 200, ClamAV PING returned
PONG, and the NAS mount identity matched. Successful A bindings were still
unchanged immediately after release.

## Backup and rollback

Release directory:
`/Users/vc/.zhuoyu-delivery/releases/nas-read-repair-v109-20261031-002851`.

- Manifest: `release-manifest.json`.
- Full database backup: `backup/delivery_platform_v109_before_read_repair.sql.gz`.
- Backup bytes: 2,292,270,817.
- Backup SHA-256: `59f06e24b7bd1979e47f4eb777ca451ea03874c24a38d63ac39d2a58a9410bd3`.
- Gzip stream and completed-dump footer checked; full DB restore rehearsal was not performed.
- Old JAR, plist, all referenced private configuration copies, Nginx config
  and static archive are in `backup/`, protected by the private release directory.
- Executable rollback: `scripts/rollback.sh`.
- Immediate release smoke: `scripts/post-release-smoke.sh`.
- Guarded release: `scripts/release.sh`.

Rollback restores the immediately preceding **Viewer CORS** package
`delivery-app-v109-viewer-cors-6a15660.jar` and entry-performance static site,
not the pre-CORS package. It requires no database downgrade or whole-database
restore, and it does not roll back successful content repairs. Initial staged
operations and before snapshots were retained when the domain-preservation
guard was strengthened, with an `ops-refreeze.json` audit record.

The immediate smoke compares the original A binding fingerprint to prove the
release itself did not repair content. Do not interpret a changed A
fingerprint after the governance handoff as an application failure or blindly
rerun this immediate-release baseline smoke after authorized repairs.

## Governance handoff and remaining boundary

The RELEASED evidence was sent to chat
`01a18cc4-dd29-7662-b85d-f0379195eaa3` under explicit human authorization.

First canary: project505/file13198/revision17, target objectVersion84759.
Governance must capture fresh before state, use the normal administrator UI,
perform one preview/confirmed execution, and verify ordinary-employee current
and fixed-version complete downloads and exact hashes. Only after success
may the other nine frozen A mappings proceed, using the existing three
sub-50,000,000-byte logical HTTP-body batches and retaining receipts.

Formal Range acceptance remains **NOT_TESTED** until a legitimate bounded
application/managed-credential path exists. Isolated Range success is not
formal proof; no cookie/token extraction or console fetch is authorized.

At handoff main had executed zero formal repairs. B identity ambiguity, C new
revisions/continuous-sync failure, D large archive safety coverage, the other
problem files and nineteen unmapped directories are not included in this
release. A capability release is not all-project content acceptance.
