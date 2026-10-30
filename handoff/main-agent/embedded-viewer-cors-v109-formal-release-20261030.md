# Embedded Viewer CORS V109 Formal Release

Date: 2026-10-30, Asia/Shanghai.

Decision: `RELEASED` for the approved narrow backend CORS repair.
Real embedded Viewer color/rotation/component browser acceptance remains with
the Collab owner; this report does not claim that browser acceptance is done.

## Source and Exact Scope

Branch: `codex/viewer-cors-v109-20261030`.
Worktree: `/Users/vc/.codex/worktrees/existing-project-usability-20261029/数字化交付平台`.
The protected shared dirty main was not modified, built or deployed.

Product commit: `6a15660350eba60a145944c3c4686d72c2b621b3`.
Source/operations archive at switch: `b082c9835796db66ca629c0663159a785133e516`.
Subsequent documentation commits do not change runtime bytes. The release
manifest records the final archive ref separately from the product ref.

Ordered commits after approved review `435a008`:

1. `6a15660350eba60a145944c3c4686d72c2b621b3`: separate exact resource-reader/public Cookie origins and regression tests.
2. `f98a5e38465a4b3984f9a30aae9aca7e6d29797c`: isolated origin settings.
3. `94441c33e146360cce7ccf18e98b78ecc5c0680d`: fenced release/rollback tooling.
4. `135b7924d4dee4798cf8793f5f2270e959848395`: use actual policy primary keys in read-only fingerprints.
5. `9ce0f88b2b0a35fa48584acccfc379431cd76b0b`: retained HTTP/session/Range gate.
6. `dd0192c3a68ac82b3a5cc39080b41605979cfc84`: bounded cold-start window and release manifest.
7. `d67fce8714400cf6b98905abad0d2a96804b2dcc`: assert actual fresh V109 migration boundary.
8. `b082c9835796db66ca629c0663159a785133e516`: exact launch-delta and cleanup gates.

Only `SecurityConfig.class` differs across 3,336 flattened runtime entries
between the old and new unified JARs. All other application classes, libraries,
DTOs, resources and migration SQL are byte-identical. No Flyway was added or
changed, no frontend was built/deployed, and no consumer backport is required.

## Formal Runtime

- LaunchAgent: `com.zhuoyu.datahub.backend.v109.viewercors.6a15660.20261030`.
- Managed PID = 8080 listener PID = actual JAR process PID: **2228**.
- JAR: `/Users/vc/.zhuoyu-delivery/releases/viewer-cors-v109-20261030/staged/delivery-app-v109-viewer-cors-6a15660.jar`.
- SHA-256: `edd347746f65773fd5c4710b1c4c528b80fddd7100b0ffc9955b776a13245c71`.
- Health UP, repeated checks passed.
- Flyway V109, 106 successful records, 0 failed; complete migration-history
  fingerprint unchanged. No maintenance/Flyway-disabled mode was introduced.
- Runtime OpenAPI raw SHA-256: `44cb22cac9659a447b50769b76197a6a97106d3a3e6c0e14a239627342fcb123`.
- Canonical OpenAPI SHA-256, excluding environment-specific `servers`:
  `45a6dc4cc0fe88853386d8eaa63996198fea91f45a20dcdfe5f398e904629888`,
  identical to the prior formal runtime and isolated candidate.

## Origin and Authorization Results

Only existing DataHub/Collab/mobile `/projects/*/bim-lw/viewer-session/**`
patterns use `delivery.bim-lw.viewer.resource-allowed-origins` with the exact
Viewer and Collab HTTPS origins. Methods remain GET/HEAD/OPTIONS; headers remain
Accept/Range/X-Zhuoyu-BIM-Viewer-Session. No internal credentialed CORS was added.

`delivery.bim-lw.public-viewer.origin` remains exactly the Collab HTTPS origin
for `/api/public/bim-lw/**`, preserving its existing Cookie/method/header policy.
The old single-origin setting is unchanged and remains the fallback when either
new setting is absent. Wildcards, paths, userinfo, query/fragment, invalid ports
and malformed new settings fail closed during configuration.

- Formal local/public GET preflight matrix: 18/18 passed across three surfaces,
  the two exact origins and a lookalike attacker origin.
- Public Cookie origin separation: 2/2 passed; Viewer origin remains denied.
- Additional public HEAD preflights: 6/6 passed.
- Actual invalid-session request from the Viewer origin returns 401 with
  `BIM_LW_VIEWER_SESSION_INVALID` and the exact ACAO, not model data.
- DataHub login validation still returns its expected 400 for an empty request.
- New formal process log contained no ERROR at the final check; active smoke
  requests produced no 5xx. This is not a claim about every possible business request.

## Test and Isolation Evidence

- Full backend clean package: 3,459 tests, 0 failures, 0 errors, 187 conditional
  skips (3,272 executed). All ten reactor modules succeeded.
- New configuration/security-chain tests: 8 executed, no skips/failures/errors.
- Platform contracts 67/67; typecheck and runtime `check:generated` passed.
- Real READY IFC package in disposable MySQL 8.4/MinIO: existing shared Viewer
  gate 19/19 plus additional dual-origin gate 14/14.
- Fresh migration actually reached V109 / 106 success / 0 failed. The inherited
  V105 harness has an older fixed success label; the additional gate checks the
  actual complete version rather than relying on that label.
- Real DataHub, Collab and Mobile launch/exchange/catalog/HEAD/64-byte Range
  reads passed for both exact origins, using isolated sessions and real geometry.
- Malicious origins, invalid/expired sessions, cross-project handles and fixed
  READY pointer drift were denied. Public exchange/Cookie/Range, revocation,
  project deactivation and member-removal semantics passed in isolation.
- First isolated cold start exceeded the original readiness window. Its failure
  log is retained; owned resources were cleaned. A bounded larger startup window
  was then used and all gates rerun. No formal switch occurred on that failed run.
- Both isolated attempts' owned containers/processes are gone; ports 18184,
  13328 and 19097 are released. Temporary credentials, response tokens and Cookie
  files were removed. Sanitized result files and private startup logs remain.

Known pre-existing limitation: a completely missing required Viewer session
header follows the generic exception mapping and returns 500, still without
artifact access. The new security test records this unchanged behavior rather
than claiming it became 401. It is a separate error-mapping follow-up, not a
reason to weaken session checks or include unrelated controller changes here.

## Preserved Boundaries

Jobs/attempts/artifactSets/READY/activeBindings remain **4/11/4/4/0**. Full job,
attempt, READY, node and persisted policy fingerprints match the pre-release
snapshot. Node2 stays PAUSED. Existing persisted enabled policies were not
rewritten; runtime discovery/submission/worker/retry/gateway/activation and
maintenance switches remain false, with Viewer enabled as before.

Independent 18443 PIDs 17223/85682 and 18444 PIDs 27433/77601 and their command
fingerprints are unchanged. No certificate work or Windows command was run;
Worker remains stopped per its owner's latest receipt. Expired certificate
health is not accepted or repaired by this batch.

Autopilot RUNNING, MinIO readiness HTTP200 and ClamAV healthy were checked.
These are infrastructure checks, not a NAS/MinIO content-alignment acceptance.
No model object or queue mutation was issued. The accepted Collab static MIME
fix remains application/javascript plus nosniff; both public frontend index
hashes matched the existing release. No Nginx/static configuration was changed.

## Backup, Evidence and Rollback

Release directory:
`/Users/vc/.zhuoyu-delivery/releases/viewer-cors-v109-20261030`.

- `release-manifest.json`: exact runtime/source/configuration boundary.
- `backup/delivery_platform_v109_before_viewer_cors.sql.gz`: 2,290,545,943 bytes;
  SHA-256 `7b4faebe5069cddb32f9054e65ff5f008c5832c4b86909b9756273d22b560edc`.
  Consistent dump, gzip traversal and completion marker verified; no full restore
  rehearsal was performed. Formal database schema/data were not rolled back.
- `backup/previous.jar`, `backup/previous.plist`, `backup/config-*.properties`:
  private backups of the original runtime and all referenced configurations.
- `scripts/rollback.sh`: owner-only executable, syntax checked; authorized
  no-op rollback passed while the original service was still running. It drains
  the exact new PID/listener/health before restarting the original LaunchAgent.
- Invalid release/rollback approval arguments were rejected before operations.
- `evidence/before.json`, `post-release.json`, `full-tests.json`,
  `artifact-comparison.json`, `isolated-cors.json`, `final-http-smoke.json`,
  `formal-head-preflights.json`, `contracts-*.log`, `backup.json` and release logs.

The rollback is application/configuration-only; no database downgrade is needed.
The release does not authorize Worker activation, another conversion or any
change to existing READY objects. Collab should now retest its normal embedded
file-preview entry and separately report actual colors, rotation, zoom and
component interactions.
