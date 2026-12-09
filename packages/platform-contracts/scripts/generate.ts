import { writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { parseArgs } from 'node:util';

import {
  assertCollaborationMessagingOperations,
  assertMobileMessagingOperations,
  assertMobileUnifiedFileAccessOperations,
  assertCollaborationFileManagerM1Operations,
  assertCollaborationFileManagerM2Operations,
  assertCollaborationFileSupplementalOperations,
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
if (values['nas-copy-cleanup-only']) {
  assertNasCopyCleanupOperations(document);
  await writeFile(resolve('src/generated/nas-copy-cleanup-contracts.ts'), renderNasCopyCleanupContracts(document), 'utf8');
  process.exit(0);
}
if (values['nas-initialization-only']) {
  assertNasInitializationOperations(document);
  await writeFile(resolve('src/generated/nas-initialization-contracts.ts'), renderNasInitializationContracts(document), 'utf8');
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
if (document.paths?.['/api/data-steward/storage-copy-cleanup/plans']) {
  assertNasCopyCleanupOperations(document);
  await writeFile(resolve('src/generated/nas-copy-cleanup-contracts.ts'), renderNasCopyCleanupContracts(document), 'utf8');
}
if (document.components?.schemas?.['TemporaryWorkspace']) {
  await writeFile(resolve('src/generated/temporary-workspace-contracts.ts'), renderTemporaryWorkspaceContracts(document), 'utf8');
}
const unifiedFileContracts = renderUnifiedFileContracts(document);
const collaborationContracts = renderCollaborationContracts(document);
const projectContractContracts = renderProjectContractContracts(document);
const resumableUploadContracts = renderResumableUploadContracts(document);
const fileDeliveryContracts = renderFileDeliveryContracts(document);
const bimLwViewerContracts = renderBimLwViewerContracts(document);
const nasInitializationContracts = renderNasInitializationContracts(document);
await Promise.all([
  writeFile(resolve('src/generated/nas-initialization-contracts.ts'), nasInitializationContracts, 'utf8'),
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
  ),
  writeFile(
    resolve('src/generated/resumable-upload-contracts.ts'),
    resumableUploadContracts,
    'utf8'
  ),
  writeFile(
    resolve('src/generated/file-delivery-contracts.ts'),
    fileDeliveryContracts,
    'utf8'
  ),
  writeFile(
    resolve('src/generated/bim-lw-viewer-contracts.ts'),
    bimLwViewerContracts,
    'utf8'
  )
]);
