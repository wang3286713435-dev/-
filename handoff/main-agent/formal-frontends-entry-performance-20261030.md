# Formal Frontend Baseline: Entry Performance

Status: `RELEASED_STATIC_ONLY_WORKER_NOT_ENABLED` as reported by the frontend
owner. Main independently verified the public index bytes and staged files
below. This receipt does not accept Worker health or actual model rendering.

## Source and Ownership

Both frontend product trees use
`19607c70489601607f077f3c1c77983f14d9f246`, branch
`codex/collab-entry-performance-20261030`, worktree
`/Users/vc/Projects/zhuoyu-collab-entry-performance-20261030`.

Base: `2bd16b913a96fdae9a5badfb95de0804bcf6cc0e`, including the already released
DataHub project-navigation isolation product `e8b7064f`.

Complete source sequence after that base:

1. `1211686` scope/design.
2. `a314f66` lazy entry/static warmup and reconstructed formal frontend features.
3. `e0344ba` binary static-backup handling.
4. `b6a8b80` SPA canary selection.
5. `19607c7` formal Viewer build flag/receipt gate.

Later `3749270` and `18d010e` are evidence/documentation, not runtime dependency.
No backend, Flyway or shared business-table change is in the product range.
The 56-file range includes reconstructed existing Collab Viewer, automation and
download functionality, not just lazy-loading imports. Do not cherry-pick only
the final release-script fix and assume the source is complete.

The maintenance branch holding this receipt has NOT merged these frontend
product commits. Their objects are accessible, but object existence is not an
ancestry or integration claim. Future frontend builds must first adopt/review
the complete sequence or prove an equivalent semantic union. Do not build old
maintenance Collab source and deploy it over the new formal static package.

Main reviewed the narrow DataHub delta: connection hints and intent-driven
public static warmup, no new ticket/API preissue and no replacement of the
previous project-navigation request isolation. This is consistent with DataHub
as project entry and Collab as the single-project workspace, not duplicate UI.

## Exact Formal Artifacts

Release directory:
`/Users/vc/.zhuoyu-delivery/releases/collab-entry-performance-20261030`.

| Surface | Entry | Public Index SHA-256 | Candidate Tree SHA-256 |
| --- | --- | --- | --- |
| Collab | `app-CerWF5RK.js` | `c2ba5f578978bab61bf5d66394d3ebe1a490ff85e5717f31100f0c3f2a89a815` | `eb465ac243367c6cca84e6dd70dbb67ff61387495d94073407cc608a252f2999` |
| DataHub | `app-CcWzxr_t.js` | `7e3941aa83ffdb54b7f0e514a446485255d616cd26f9ce6f754d07a7cdca2682` | `2372b41c88d6891c8d990fedbfaa7944e8744f045973240d03c5f94e080cb74a` |

Remote roots are `/opt/zhuoyu-collab/releases/entry-performance-20261030` and
`/opt/zhuoyu-datahub/releases/entry-performance-20261030`.

Main fetched both public default indexes after promotion: HTTP200, exact expected
index hashes and entry references all matched. Main also checked each staged
candidate/deployed file's byte count and SHA: Collab48/75, DataHub116/281. The
deployed sets include retained old chunks for open tabs and rollback; they must
not be confused with just the new candidate tree hashes.

Private main receipt:
`/Users/vc/.zhuoyu-delivery/acceptance/bim-worker-recovery-readiness-20261030/frontend-formal-release-receipt.json`.

The owner's full remote/public evidence is in the release directory:
`release-manifest.json`, `evidence/formal-hash-gates.json` and
`evidence/formal-browser.json`. Main's check did not independently repeat every
remote-file fetch or authenticated browser action.

## Acceptance Boundaries

The owner reports Collab600/600, DataHub144/144, typechecks/builds, entry2/2 and
releaseguards4/4. Real fresh-ticket C塔 SSO and overview/team/messages/files/models
reads passed. One earlier invalid/expired ticket attempt is retained as an
unexplained failed observation, not silently removed from acceptance history.

Startup JS decreased from448349 to115395 bytes (74.3%); this is not a claim of
74.3% end-to-end login/navigation speedup. Warmup is advisory, credentials-omit,
public static only. It does not create a login ticket or model task.

The formal Viewer menu must remain enabled through `pnpm build:formal` and its
build receipt. A generic build that omits the formal flag previously hid the
menu during canary and must not be promoted.

The embedded Viewer is blank in both the previous baseline and new candidate.
Its iframe/parent are not zero-height. Public HTML/JS/CSS and embedding-policy
reads pass, but these are not rendering proof. Root cause remains open; do not
fix it by broadening CSP or changing existing READY objects without a separate
diagnosis. `viewer-embed-security-triage.json` retains the main static-only check.

### Later Shared Viewer Worker MIME Finding

On 2026-10-30 the Collab owner reported that the same-origin Shared Viewer for
existing project505/model74/file18497 remains at geometry loading. Main
independently confirmed a public HEAD request to
`https://collab.zhuoyusmart.top/assets/worker-Cq9BMH_c.mjs` returns HTTP200,
`Content-Type: application/octet-stream`, `X-Content-Type-Options: nosniff`,
and immutable cache headers. The owner reports this resource is used directly
as a module Worker, not wrapped in a Blob. This is an actionable MIME defect,
not proof that the previous cross-origin iframe blank has the same cause.

The owner has requested human approval for a scoped static MIME correction;
approval and browser rendering acceptance are not yet reported. Main performed
only the public HEAD check and this documentation update. No Nginx/static,
backend, database, gateway, certificate, Worker or READY object change occurred.
After approval, require the actual module Worker response and real model
rendering acceptance, including cached-resource behavior; do not weaken
nosniff/CSP/CORS as a workaround or describe this finding as a completed fix.

## Rollback and Later Backend Releases

Static-only rollback:
`/Users/vc/.zhuoyu-delivery/releases/collab-entry-performance-20261030/scripts/rollback.sh`.
It is owner-only executable (0700), shell syntax checked by main, and delegates
to the frozen static release module. It was not executed in this receipt batch.

Do not use it for backend/certificate repair. Ordinary subsequent backend-only
releases must not re-upload older frontend packages. If a backend change does
require static changes, start from this exact product baseline, preserve formal
Viewer/automation/download/navigation behavior and create a new static backup.

Backend remains separately V109/PID65806 in the owner's final release evidence,
with BIM counts4/11/4/4/0 and Worker Stopped. This receipt batch issued no formal
database/configuration/object/Worker changes or static deployment commands.
