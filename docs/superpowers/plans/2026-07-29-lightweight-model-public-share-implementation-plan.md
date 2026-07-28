# Lightweight Model Public Share Implementation Plan

## Goal

Provide a controlled public Viewer link for an exact immutable lightweight model revision. The feature reuses existing READY artifacts and does not create a second conversion queue or copy model bytes.

## Scope

- Add `VISUALIZATION_LIGHTWEIGHT_SHARE` to the project permission catalog.
- Add project-scoped share status, create/copy, and revoke APIs.
- Add anonymous exchange, refresh, and short-lived asset streaming APIs.
- Bind every share to the exact project, file, revision, source object version, provider, and READY target.
- Support current `NATIVE_GLTF`, `BLENDER`, and exact-provenance `GLANDAR_LEGACY` READY outputs.
- Add a standalone `/model-share/:publicId` Viewer page and model context-menu actions.
- Keep future BIM-LW V2 integration behind the same READY target resolver contract.

## Security Model

- Public URL format: `/model-share/{publicId}#{secret}`. The fragment secret is never sent in the initial HTTP request.
- Store only SHA-256 hashes of share secrets and session tokens.
- Re-copying an active share rotates its secret; previously copied links stop working.
- Exchange creates a short-lived opaque session. Refresh and each asset read revalidate the creator account, project access, share permission, model view permission, file/revision lifecycle, and exact READY target.
- Reject expired, revoked, superseded, cross-project, NAS-only, repair-required, stale revision, stale object version, and missing artifact requests.
- Do not expose NAS paths, storage locations, bucket names, object keys, database IDs, or signed storage URLs.
- Public assets support HTTP Range. No NAS fallback is allowed.

## Backend Tasks

1. Add V72 migration for permission, share ledger, and session ledger.
2. Add a provider-neutral READY target resolver.
3. Add share repository and application service with create/rotate/revoke/exchange/refresh/open semantics.
4. Add precise internal and public controllers plus narrow Spring Security allow-list rules.
5. Add MinIO-backed range reads for stored derivative objects.
6. Add rate limiting and safe audit events.

## Frontend Tasks

1. Add typed API methods for status, create, revoke, exchange, and refresh.
2. Add model context-menu actions for copying and stopping a share.
3. Add a standalone public Viewer page without application navigation or download actions.
4. Extend the Glandar Viewer canvas with a public-session mode while preserving authenticated behavior.
5. Support desktop and 390px mobile layouts.

## Validation

- Migration contract and MySQL fresh V1-V72 validation.
- Permission defaults and ordinary-user denial.
- Exact revision/object/provider binding and stale-target refusal.
- Secret rotation, revoke, expiry, creator revocation, and session refresh.
- Native and Glandar Viewer asset access, including Range.
- Cross-project, NAS-only, recycled-file, and sensitive-field negative tests.
- Frontend typecheck/build and existing visualization/file-access regressions.
- Candidate runtime only on port 18184 with isolated database/object storage.

## Release Boundary

This batch may be merged to `main` after isolated acceptance, but it does not authorize migration of the formal V61 database, replacement of formal 8080, or public activation. Formal release requires a separate migration and rollback gate.
