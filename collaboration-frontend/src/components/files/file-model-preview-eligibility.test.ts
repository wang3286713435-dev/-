import assert from 'node:assert/strict';
import test from 'node:test';

import { isIfcModelPreviewCandidate } from './file-model-preview-eligibility';
import type { FileBrowserFile } from '@/types/file-manager';

test('recognizes an objectified MODEL by IFC filename when MIME is generic', () => {
  assert.equal(isIfcModelPreviewCandidate(file({
    name: 'CT-MEP.ifc',
    fileKind: 'MODEL',
    mimeType: 'application/octet-stream'
  })), true);
});

test('recognizes normalized IFC MIME without relying on filename case', () => {
  assert.equal(isIfcModelPreviewCandidate(file({
    name: 'CT-MEP.IFC',
    mimeType: 'model/ifc'
  })), true);
});

test('does not route a PDF, non-model or unavailable object into BIM preview', () => {
  assert.equal(isIfcModelPreviewCandidate(file({ name: 'plan.pdf' })), false);
  assert.equal(isIfcModelPreviewCandidate(file({
    name: 'plan.ifc',
    fileKind: 'DOCUMENT'
  })), false);
  assert.equal(isIfcModelPreviewCandidate(file({
    name: 'plan.ifc',
    storageState: 'NAS_ONLY'
  })), false);
});

function file(overrides: Partial<{
  name: string;
  fileKind: string;
  mimeType: string | null;
  storageState: 'OBJECT_STORED' | 'NAS_ONLY';
}> = {}): FileBrowserFile {
  return {
    access: {
      projectId: '503',
      resourceType: 'FILE',
      identity: {
        directoryId: null,
        parentId: 'ldh_parent',
        fileId: 'lfh_ifc',
        revisionId: 'lrh_current',
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      },
      rowVersion: 1,
      lifecycleState: 'ACTIVE',
      storageState: overrides.storageState ?? 'OBJECT_STORED',
      availabilityReason: 'AVAILABLE',
      allowedActions: ['PREVIEW']
    },
    name: overrides.name ?? 'plan.rvt',
    fileKind: overrides.fileKind ?? 'MODEL',
    mimeType: overrides.mimeType ?? 'application/octet-stream',
    sizeBytes: 1024,
    updatedAt: null
  };
}
