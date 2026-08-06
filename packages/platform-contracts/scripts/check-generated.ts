import { readFile } from 'node:fs/promises';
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
const [
  currentFileContracts,
  currentCollaborationContracts,
  currentProjectContractContracts
] = await Promise.all([
  readFile(resolve('src/generated/unified-file-contracts.ts'), 'utf8'),
  readFile(resolve('src/generated/collaboration-contracts.ts'), 'utf8'),
  readFile(resolve('src/generated/project-contracts.ts'), 'utf8')
]);
if (currentFileContracts !== renderUnifiedFileContracts(document)) {
  throw new Error('Generated unified file contract is stale');
}
if (currentCollaborationContracts !== renderCollaborationContracts(document)) {
  throw new Error('Generated collaboration contract is stale');
}
if (currentProjectContractContracts !== renderProjectContractContracts(document)) {
  throw new Error('Generated project contract is stale');
}
