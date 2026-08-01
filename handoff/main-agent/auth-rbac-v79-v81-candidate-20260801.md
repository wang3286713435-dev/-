# AUTH-RBAC V79-V81 Candidate Handoff

## Conclusion

`GO_FOR_ISOLATED_ACCEPTANCE` / `NOT_RELEASED`.

DataHub now owns one unified authorization conclusion for DataHub, Collaboration,
and mobile consumers. This candidate has not migrated the formal database, replaced
formal `8080`, or changed MinIO, NAS, Autopilot, or business files.

## Product Scope

- Direct `SUPER_ADMIN` with platform-wide authority and resource-integrity limits.
- Direct or department-inherited `COMPANY_MANAGEMENT` for all active and future projects.
- Multiple project roles per employee and project; effective permissions are a union.
- Default project roles: `PROJECT_OWNER`, `BIM_LEAD`, `DELIVERY_MEMBER`,
  `PARTICIPANT`, and `OBSERVER`.
- Project and permission denials that only subtract authority.
- DataHub-owned reusable custom role templates.
- Server preview token followed by commit, optimistic conflict detection, audit, and
  immediate cross-terminal session revocation.
- Management-center tabs for employee authorization, role templates, and management
  departments, with mobile and iPad layouts.
- Employee department is bound to the authoritative organization unit and cannot be
  changed through self-service profile editing.

## Migration Chain

- V79: unified system roles, multi-role assignments, denials, and authorization version.
- V80: organization-management concurrency fence.
- V81: reusable project-role-template concurrency fence.

MySQL 8.4 evidence:

- fresh `V1 -> V81`: PASS
- upgrade `V78 -> V81`: PASS
- upgrade `V79 -> V81`: PASS
- upgrade `V80 -> V81`: PASS

No formal Flyway migration was executed.

## Verification

- Backend clean package: `1371` tests, `0` failures, `0` errors, `62` conditional skips.
- Migration gate: PASS; focused MySQL/contract suite `9/0` and core authorization suite `82/0`.
- Runtime/API/browser gate: `PASS=27 FAIL=0` on `18184` and a disposable MySQL 8.4 database.
- Frontend: `62/62`, typecheck PASS, production build PASS.
- Browser viewports: `375x812`, `820x1180`, and `1440x900`; no horizontal overflow.
- Candidate unified JAR SHA-256:
  `8623a12230614c0046337f8745fae7851fcb815b2ad1600e0010fc040694290e`
- Screenshots:
  - `tmp/auth-rbac-v81/mobile-375.png`
  - `tmp/auth-rbac-v81/tablet-820.png`
  - `tmp/auth-rbac-v81/desktop-1440.png`

## Formal Environment Boundary

During the final runtime gate, formal `8080` remained healthy and its PID, JAR path,
and SHA-256 were unchanged. Candidate port, disposable database, restricted account,
and temporary credentials were cleaned.

Formal release still requires a separate backup, `V78 -> V81` release rehearsal,
controlled backend/static switch, and three-client smoke test. The existing Vite chunk
size warning remains a non-blocking P2.

## Product Commits

- `0d6bf237a0e67010896f816442a1f4f05cd38116` - unified authorization decision baseline.
- `01f7c02d` - completed backend authority, migrations, and cross-client gateway use.
- `bdd1707f` - redesigned DataHub role and authorization center.

Queued miniapp messaging-context, Collaboration sidebar, and legacy-directory work was
not included in this candidate.
