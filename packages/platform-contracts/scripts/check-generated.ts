import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';

import {
  assertMobileUnifiedFileAccessOperations,
  renderUnifiedFileContracts,
  type OpenApiDocument
} from './openapi-generator.js';

const sourceUrl = process.env.PLATFORM_OPENAPI_URL ?? 'http://127.0.0.1:18184/v3/api-docs';
const response = await fetch(sourceUrl);
if (!response.ok) {
  throw new Error(`OpenAPI request failed with HTTP ${response.status}`);
}
const document = await response.json() as OpenApiDocument;
assertMobileUnifiedFileAccessOperations(document);
const target = resolve('src/generated/unified-file-contracts.ts');
const current = await readFile(target, 'utf8');
if (current !== renderUnifiedFileContracts(document)) {
  throw new Error('Generated unified file contract is stale');
}
