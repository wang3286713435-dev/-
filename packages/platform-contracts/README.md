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
truth; clients consume the generated TypeScript file.
