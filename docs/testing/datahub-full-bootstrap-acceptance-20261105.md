# Full packaged DataHub acceptance — 2026-11-05

Final N scenario: **PASS**, no findings. This is isolated application acceptance, not production deployment or platform reset.

## Candidate binding

- Parent backend reference: `887575dc`.
- Tested source commit: `9c018d7aa67845a386c64dc9162ce177e3ab204a`.
- Backend tree: `5555b64345797f89ffe7b1a2de9a6de96b07c2bd` (identical to the parent's candidate backend).
- JAR SHA-256: `8a24c43fb661f2f1cdc43f8e230fdf438b93f1be61e8337a6f92a3a48e8f7679`.
- JAR: `/Users/vc/.codex/worktrees/datahub-full-bootstrap-20261105/数字化交付平台/backend/delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar`.
- Receipt: `/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/full-bootstrap-build-20261105/final-receipt.json`.

The ten-module reactor package passed with **114 selected Java tests**: catalog mapping 4, admin file actions 2, verified metadata proof 13, actual Spring repository proxy 1, Office versioning diagnostics 6, Office intent 10, collaboration application service 78. This was not a skipped-test package. Three additional real process-cleanup tests passed.

## Actual HTTP results

Fresh disposable MySQL 8.0.39 ran all migrations, including V117/V118. The executable JAR booted with the real application context and returned health 200. MinIO bucket versioning was explicitly enabled and read back before import. All authority files were created in a new private local directory.

Using a real administrator login, the fixture archived its migration samples and observed an empty active project list. Discovery → preflight → attributes → initialize → repeated identical idempotency key retained the same project/run. The automatic Worker completed two files (TXT and DOCX), `verified=2`, `verifiedBytes=856`; the root metadata intent was `VERIFIED`. Both DataHub and collaboration exposed the business directory tree without mislabeling the verified system metadata as an unregistered business file.

A separate collaboration password login supplied the actual HttpOnly cookie. CSRF bootstrap and project entry succeeded. The fixed-revision DOCX preview returned HTTP 202 while pending, then a ticket and authenticated PDF 200 (13,197 bytes). The preview artifact became `AVAILABLE`, and its object intent `PUBLISHED`.

The normal employee was created through the administrator API and logged in through both actual authentication flows. Membership changes also used the administrator API:

| Employee state | DataHub explicit project files | Catalog collection | Collaboration entry | Collaboration files-v2 root |
| --- | --- | --- | --- | --- |
| Not joined | 403 | 200, empty | 403 `CORE_PROJECT_PERMISSION_FORBIDDEN` | 401, no bound workspace |
| Joined | 200 | 200, two files | 200 | 200 |
| Removed | 403 | 200, empty | 403 `CORE_PROJECT_PERMISSION_FORBIDDEN` | 401, no bound workspace |

After these checks, the fixture appended a newline to its own metadata text. The catalog then displayed that changed file; the read-only proof did not rewrite it. Foreign or externally changed metadata is not hidden by a filename-only rule.

## Evidence and cleanup

All final runtime evidence is under:
`/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/full-bootstrap-20261105-n/`

Key files: `manifest.json`, `configuration-redacted.json`, `migrations.txt`, `project-progress.json`, `project-file-tree.json`, `collaboration-root.json`, `collaboration-entries.json`, `employee-membership.json`, `office-preview-history.json`, `office-preview.pdf`, `office-artifact-state.txt`, `office-object-intent-state.txt`, `office-source-pins.txt`, `external-metadata-edit-visible.json`.

Cleanup recorded the exact owned process group 92366: SIGTERM to its live JVM, no remaining group members. Both labeled container IDs were removed; the private directory and credentials were deleted. A final Docker label query returned no fixture containers. No formal DataHub/P6 process, shared database/MinIO, or NAS original was modified.

Earlier failed attempts remain recorded; they are not promoted to final success. They exposed the final repository CGLIB issue, physical metadata overlay issue, and collaboration denial fallback issue, all corrected before N. They also identified fixture schema collation, SQL-function/binlog and bucket-versioning prerequisites.

## Limits

- Before import, active projects were zero, but two archived migration sample rows physically remained. This does not prove the requested formal physical zero-project/zero-object reset.
- This used a local authority directory, not a real SMB NAS mount.
- The end-to-end preview sample was one generated DOCX; there was no genuine staff-browser acceptance or six-format full-application claim.
- Formal storage credentials/versioning, deployment and cleanup remain separate acceptance steps.
- Persistent maintenance startup was independently observed as `QUIESCENT` in earlier case F on backend tree `9361ad226ce540e060144513eb90217ae518603e`; final N exercised the default nonpersistent new-instance gate. No manual gate opening was used to make the Worker appear automatic.
