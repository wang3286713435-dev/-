import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { parseArgs } from 'node:util';

import {
  assertCollaborationMessagingOperations,
  assertCollaborationFileManagerM1Operations,
  assertCollaborationFileManagerM2Operations,
  assertCollaborationFileSupplementalOperations,
  assertMobileMessagingOperations,
  assertMobileUnifiedFileAccessOperations,
  assertProjectContractQueryOperations,
  assertResumableUploadOperations,
  assertFileDeliveryOperations,
  assertBimLwViewerOperations,
  assertNasInitializationOperations,
  assertNasCopyCleanupOperations,
  renderCollaborationContracts,
  renderProjectContractContracts,
  renderResumableUploadContracts,
  renderFileDeliveryContracts,
  renderBimLwViewerContracts,
  renderUnifiedFileContracts,
  renderNasInitializationContracts,
  renderNasCopyCleanupContracts,
  renderTemporaryWorkspaceContracts,
  type OpenApiDocument
} from './openapi-generator.js';

const sourceUrl = process.env.PLATFORM_OPENAPI_URL ?? 'http://127.0.0.1:18184/v3/api-docs';
const response = await fetch(sourceUrl);
if (!response.ok) {
  throw new Error(`OpenAPI request failed with HTTP ${response.status}`);
}
const document = await response.json() as OpenApiDocument;
const { values } = parseArgs({ options: {
  'nas-initialization-only': { type: 'boolean', default: false },
  'nas-copy-cleanup-only': { type: 'boolean', default: false }
} });
async function checkCleanup(): Promise<void> {
  assertNasCopyCleanupOperations(document);
  const current = await readFile(resolve('src/generated/nas-copy-cleanup-contracts.ts'), 'utf8');
  if (current !== renderNasCopyCleanupContracts(document)) throw new Error('Generated NAS copy cleanup contract is stale');
}
if (values['nas-copy-cleanup-only']) {
  await checkCleanup();
  process.exit(0);
}
if (values['nas-initialization-only']) {
  assertNasInitializationOperations(document);
  const current = await readFile(resolve('src/generated/nas-initialization-contracts.ts'), 'utf8');
  if (current !== renderNasInitializationContracts(document)) throw new Error('Generated NAS initialization contract is stale');
  process.exit(0);
}
assertMobileUnifiedFileAccessOperations(document);
assertCollaborationFileManagerM1Operations(document);
assertCollaborationFileManagerM2Operations(document);
assertCollaborationFileSupplementalOperations(document);
assertCollaborationMessagingOperations(document);
assertMobileMessagingOperations(document);
assertProjectContractQueryOperations(document);
assertResumableUploadOperations(document);
assertFileDeliveryOperations(document);
assertBimLwViewerOperations(document);
assertNasInitializationOperations(document);
if (document.paths?.['/api/data-steward/storage-copy-cleanup/plans']) await checkCleanup();
if (document.components?.schemas?.['TemporaryWorkspace']) {
  const currentTemporary = await readFile(resolve('src/generated/temporary-workspace-contracts.ts'), 'utf8');
  if (currentTemporary !== renderTemporaryWorkspaceContracts(document)) {
    throw new Error('Generated temporary workspace contract is stale');
  }
}
const [
  currentFileContracts,
  currentCollaborationContracts,
  currentProjectContractContracts,
  currentResumableUploadContracts,
  currentFileDeliveryContracts,
  currentBimLwViewerContracts,
  currentNasInitializationContracts
] = await Promise.all([
  readFile(resolve('src/generated/unified-file-contracts.ts'), 'utf8'),
  readFile(resolve('src/generated/collaboration-contracts.ts'), 'utf8'),
  readFile(resolve('src/generated/project-contracts.ts'), 'utf8'),
  readFile(resolve('src/generated/resumable-upload-contracts.ts'), 'utf8'),
  readFile(resolve('src/generated/file-delivery-contracts.ts'), 'utf8'),
  readFile(resolve('src/generated/bim-lw-viewer-contracts.ts'), 'utf8'),
  readFile(resolve('src/generated/nas-initialization-contracts.ts'), 'utf8')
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
if (currentResumableUploadContracts !== renderResumableUploadContracts(document)) {
  throw new Error('Generated resumable upload contract is stale');
}
if (currentFileDeliveryContracts !== renderFileDeliveryContracts(document)) {
  throw new Error('Generated file delivery contract is stale');
}
if (currentBimLwViewerContracts !== renderBimLwViewerContracts(document)) {
  throw new Error('Generated BIM-LW Viewer contract is stale');
}
if (currentNasInitializationContracts !== renderNasInitializationContracts(document)) {
  throw new Error('Generated NAS initialization contract is stale');
}
