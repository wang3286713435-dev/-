# Platform Contracts

This package contains generated, provider-neutral contracts shared by DataHub,
Collaboration Web, and the WeChat mini program.

Generate or verify contracts only against an isolated unified backend:

```bash
PLATFORM_OPENAPI_URL=http://127.0.0.1:18184/v3/api-docs corepack pnpm generate
PLATFORM_OPENAPI_URL=http://127.0.0.1:18184/v3/api-docs corepack pnpm check:generated
```

Do not point generation at the formal `8080` service. The Java definitions in
`delivery-shared` and the OpenAPI customizer in `delivery-app` are the source of
truth; clients consume the generated unified-file and collaboration TypeScript
files. Generation fails closed when the project member directory or a frozen
messaging route, operation ID, request DTO, response envelope, response DTO, or
session-security binding drifts. Public collaboration responses and messaging
requests are scanned through local recursive OpenAPI references, so a referenced
wrapper or nested schema cannot expose a storage locator, credential, or
database identifier.
