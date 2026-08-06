import { writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';

import {
  assertCollaborationMessagingOperations,
  assertMobileMessagingOperations,
  assertMobileUnifiedFileAccessOperations,
  assertProjectContractQueryOperations,
  renderCollaborationContracts,
  renderProjectContractContracts,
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
assertCollaborationMessagingOperations(document);
assertMobileMessagingOperations(document);
assertProjectContractQueryOperations(document);
const unifiedFileContracts = renderUnifiedFileContracts(document);
const collaborationContracts = renderCollaborationContracts(document);
const projectContractContracts = renderProjectContractContracts(document);
await Promise.all([
  writeFile(
    resolve('src/generated/unified-file-contracts.ts'),
    unifiedFileContracts,
    'utf8'
  ),
  writeFile(
    resolve('src/generated/collaboration-contracts.ts'),
    collaborationContracts,
    'utf8'
  ),
  writeFile(
    resolve('src/generated/project-contracts.ts'),
    projectContractContracts,
    'utf8'
  )
]);
