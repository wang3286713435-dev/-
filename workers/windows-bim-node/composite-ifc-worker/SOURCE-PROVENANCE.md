# Controlled source provenance

The two converter implementations in this candidate were mechanically copied
from the Git-tracked files at:

```text
source worktree: /Users/vc/.codex/worktrees/bim-lw-v67/数字化交付平台
source commit:   526c9e2c8d06d9dcc911981295495c8bd9abcda8
```

Tracked inventory:

- `workers/ifc-open-shell-worker/**`: 29 files;
- `workers/bim-fragments-worker/**`: 37 files;
- total: 66 files.

No `node_modules`, `dist`, cache, local virtual environment, or untracked
evidence file was copied. Before composition, the source checkout passed:

- IfcOpenShell Worker: 90 tests;
- Fragments Worker: 84 tests plus TypeScript typecheck.

The composite `Containerfile` bakes the source commit into an OCI label and
fails the build if a different `SOURCE_WORKTREE_COMMIT` is supplied.
