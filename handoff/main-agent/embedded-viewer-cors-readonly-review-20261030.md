# Embedded Viewer CORS Read-Only Review

Date: 2026-10-30, Asia/Shanghai.

Status: `P1_CONFIRMED / RESTORATION_PROPOSAL_ONLY / NOT_IMPLEMENTED`.
No formal configuration, product code, service, database, object or Worker change.
This is not release authorization.

## Reproduced Evidence

The Collab owner observed the existing READY file18497 embedded Viewer sending
requests from `https://viewer.zhuoyusmart.top` to the Collab session-artifact API.
Its browser error and original diagnosis are retained at:

`/Users/vc/.zhuoyu-delivery/acceptance/collab-embedded-viewer-cors-20261030/diagnosis.json`

Main independently sent four anonymous OPTIONS probes to the registered route
shape, using a deliberately nonexistent artifact handle, not a real session or
artifact capability:

`/api/collaboration/projects/505/bim-lw/viewer-session/artifacts/cors-readonly-probe/content`

Each probe requested method GET and header `x-zhuoyu-bim-viewer-session`.

| Destination | Origin | HTTP | Access-Control-Allow-Origin |
| --- | --- | --- | --- |
| Local formal 8080 | `https://viewer.zhuoyusmart.top` | 403 | absent |
| Local formal 8080 | `https://collab.zhuoyusmart.top` | 200 | exact Collab origin |
| Public Collab HTTPS | `https://viewer.zhuoyusmart.top` | 403 | absent |
| Public Collab HTTPS | `https://collab.zhuoyusmart.top` | 200 | exact Collab origin |

Both 403 bodies were `Invalid CORS request`. Allow-Credentials was absent for
the session-artifact preflights. These checks establish CORS routing behavior,
not authorization to read any artifact. No real token, cookie or file bytes were
used, and no Viewer launch/share/task was created by main.

## Source Cause

`backend/delivery-core/src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java`
uses the same `configuredBimLwViewerOrigin` for both:

1. Internal session-artifact paths for DataHub, Collab and Mobile: GET/HEAD,
   session header and Range, no credentialed CORS.
2. `/api/public/bim-lw/**`: public preview exchange/resources with credentialed
   Cookie CORS and a different header/method set.

The loaded formal property is reportedly set to the Collab origin, consistent
with all four live probes. Changing it alone back to the independent Viewer
origin would move the breakage to the already deployed same-site/public path.
The current CORS contract tests exercise one configured origin at a time, not
coexistence of both rendering surfaces.

## Recommended Minimal Candidate, Awaiting Approval

Separate internal artifact-reader origins from the public Cookie Viewer origin.
Suggested new configuration names are proposals, not frozen contracts:

- `delivery.bim-lw.viewer.resource-allowed-origins`: a validated exact-origin
  list used only by the existing three session-artifact route patterns.
- `delivery.bim-lw.public-viewer.origin`: one validated exact origin used only
  by `/api/public/bim-lw/**`.

Retain the old single-origin property as a backward-compatible fallback when
each new setting is absent. Do not change the existing production origin
property globally. For this deployment, explicitly configure artifact readers
as the exact Viewer and Collab HTTPS origins, and the public Cookie origin as
exactly `https://collab.zhuoyusmart.top`.

Keep all existing route, method, header and credential scopes. Do not add `*`,
suffix matching, `null` origins, global private-API access, credentials on
internal artifact CORS, an Nginx authorization proxy or disabled browser
protections. Existing session/project/revision/artifact checks remain mandatory
on every actual GET/HEAD. Keep public URL/base origin and launch/exchange
bindings unchanged. No new Flyway, DTO or object mutation is expected.

Alternative: migrate all embedded callers to the same-origin Shared Viewer.
That is a larger frontend/entry compatibility change and is not the recommended
incident patch. A single-property swap is rejected because it does not preserve
both current surfaces.

## Required Gates Before Release Review

1. TDD for both exact artifact-reader origins, three internal route patterns,
   public exact Collab Cookie origin, backward-compatible defaults, invalid
   configuration and malicious/similar/null origins.
2. GET/HEAD/Range preflight success; disallowed methods and headers rejected.
   Public Cookie CORS must not inherit the internal session-header policy.
3. Real isolated 18184 security-chain checks: CORS success does not make an
   absent/expired/replayed/wrong-project/wrong-revision session valid.
4. Full affected backend/context tests and complete package. No migration or
   OpenAPI semantic drift is expected; verify rather than assume it.
5. After separately approved release, use only an existing READY model to
   verify embedded Viewer and same-site Shared Viewer rendering, plus fixed
   public preview exchange/resource behavior. Preserve the accepted exact
   module Worker MIME patch and check cached resource behavior.
6. Back up the prior JAR/configuration and retain an executable application
   rollback. No Worker, certificate, gateway, policy or model-conversion action.

The same-site module Worker MIME incident is separate: the owner reports that
its approved static-only repair and real model demonstration passed. That does
not prove this independent-domain embedded path is fixed. Main has not rerun
that browser demonstration or accepted this embedded path.
