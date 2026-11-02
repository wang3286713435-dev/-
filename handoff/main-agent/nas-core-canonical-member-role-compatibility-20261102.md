# Canonical Project Member Role Compatibility

## Revocation and Safe Replacement

The automatic fallback repair described below was withdrawn after independent
review found P1: the old management endpoint silently no-ops when an owner saves
the same OBSERVER role, without changing authVersion or recording an audit. The
historical proof therefore cannot distinguish an explicit restriction from an
untouched automatic fallback. `f25fa77` and its JAR are REVOKED_P1 / NOT_RELEASED.
Its automatic repair code and associated tests have been removed from the next
candidate. The text below is retained as historical evidence, not approval.

The replacement retains only `0eaa939`'s canonical mapper. Existing assignments
are never automatically upgraded. Acceptance must demonstrate a fresh ordinary
canonical member's correct default, then use the existing project-owner role
API to explicitly confirm PARTICIPANT for the same isolated historical member,
including session invalidation/audit. That explicit action is not represented
as an automatic backfill. No maintenance route or new role inference is added.

Candidate only. No migration, formal restart, permission seed or business SQL.

## Actual Failure

The V66 active DataHub role templates include PROJECT_OWNER, BIM_LEAD,
DELIVERY_MEMBER, PARTICIPANT and OBSERVER. The old Collab mapper recognized
only the legacy PROJECT_ADMIN, DELIVERY_ENGINEER and PROJECT_VIEWER names.
The root's actual P6 employee had DataHub PARTICIPANT but was initialized as
Collab OBSERVER and could not read/download through its project workspace.

## Narrow Changes

`0eaa939` recognizes all five canonical templates while preserving legacy names,
unknown-role observer fallback and owner/BIM/participant priority. An ordinary
PARTICIPANT is not made an administrator.

The follow-up repairs an existing member only if all these facts agree while
holding the existing Core/project/member/role locks:

- INTERNAL, ACTIVE and initial authVersion=1.
- Exactly one active SYSTEM OBSERVER role.
- Current Core inputs are recognized and map to a non-observer default.
- In a bounded 256-row project audit window, the latest event for that member is
  an actor-null `UNKNOWN_CORE_ROLE` from `SYSTEM_RECONCILIATION`, with mappedRole
  OBSERVER and exactly the same Core role input.

The existing role replacement transaction increments authVersion, invalidates
old sessions and records `CANONICAL_CORE_ROLE_REALIGNED`. An explicit assignment,
custom/multiple roles, changed auth version, missing/malformed/old audit or
changed Core input is never overwritten. This is not a global role backfill.
An unproven older member still requires normal project-admin review.

## Evidence So Far

The actual existing P6 user/member provenance is owned by the root acceptance
chat and has not been modified here. The source spelling above was read from
that real receipt, not inferred.

To avoid concurrent writes to another worker's Maven output, these three actual
JUnit suites were compiled into `/tmp/nas-role-mapper-evidence/classes` with the
repository's locked Surefire/JUnit dependency classpath and run with the JUnit
Platform launcher: mapper 3/0, project audit 18/0, reconciliation 16/0. Behavioral
red receipts show PARTICIPANT mapped to OBSERVER and an existing provable member
remaining UNCHANGED before the fixes. These isolated 37 tests do not replace
the required clean reactor or real same-member HTTP acceptance.

Receipts: `/tmp/nas-role-mapper-evidence/`. A clean role-only build and the same
P6 member's runtime re-entry/download must pass before any release verdict.
The large-file V114 and cleanup V115 candidates are not dependencies of these
two role compatibility commits.
