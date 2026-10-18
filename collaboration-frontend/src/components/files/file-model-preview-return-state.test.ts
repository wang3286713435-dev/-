import assert from 'node:assert/strict';
import test from 'node:test';

import {
  readFileModelPreviewReturnState,
  saveFileModelPreviewReturnState,
  takeFileModelPreviewReturnState
} from './file-model-preview-return-state';

test('stores only project-scoped file browser context and never a Viewer launch', () => {
  const storage = memoryStorage();
  saveFileModelPreviewReturnState(storage, {
    projectId: 503,
    fileId: 'lfh_ifc',
    fileName: 'CT-MEP.ifc',
    query: {
      projectId: 503,
      directoryId: 'ldh_deep',
      page: 3,
      pageSize: 50,
      keyword: '机电',
      searchScope: 'CURRENT',
      fileKind: 'MODEL'
    },
    location: {
      directoryId: 'ldh_deep',
      breadcrumbs: [
        { directoryId: null, name: '项目文件' },
        { directoryId: 'ldh_deep', name: '机电模型' }
      ]
    },
    scrollY: 420,
    savedAt: 1000
  });

  const raw = storage.values().join('');
  assert.doesNotMatch(raw, /launchCode|sessionHandle|artifactHandle/);
  assert.equal(readFileModelPreviewReturnState(storage, 503, 1500)?.query.page, 3);
  assert.equal(readFileModelPreviewReturnState(storage, 504, 1500), null);
});

test('take is single-use and expired state is removed', () => {
  const storage = memoryStorage();
  saveFileModelPreviewReturnState(storage, {
    projectId: 503,
    fileId: 'lfh_ifc',
    fileName: 'CT-MEP.ifc',
    query: {
      projectId: 503,
      directoryId: null,
      page: 1,
      pageSize: 50,
      keyword: '',
      searchScope: 'CURRENT',
      fileKind: ''
    },
    location: {
      directoryId: null,
      breadcrumbs: [{ directoryId: null, name: '项目文件' }]
    },
    scrollY: 0,
    savedAt: 1000
  });

  assert.equal(takeFileModelPreviewReturnState(storage, 503, 1500)?.fileId, 'lfh_ifc');
  assert.equal(takeFileModelPreviewReturnState(storage, 503, 1500), null);

  saveFileModelPreviewReturnState(storage, {
    projectId: 503,
    fileId: 'lfh_ifc',
    fileName: 'CT-MEP.ifc',
    query: {
      projectId: 503,
      directoryId: null,
      page: 1,
      pageSize: 50,
      keyword: '',
      searchScope: 'CURRENT',
      fileKind: ''
    },
    location: {
      directoryId: null,
      breadcrumbs: [{ directoryId: null, name: '项目文件' }]
    },
    scrollY: 0,
    savedAt: 1000
  });
  assert.equal(readFileModelPreviewReturnState(storage, 503, 31 * 60 * 1000), null);
});

function memoryStorage(): Storage & { values(): string[] } {
  const values = new Map<string, string>();
  return {
    get length() { return values.size; },
    clear: () => values.clear(),
    getItem: (key) => values.get(key) ?? null,
    key: (index) => [...values.keys()][index] ?? null,
    removeItem: (key) => { values.delete(key); },
    setItem: (key, value) => { values.set(key, value); },
    values: () => [...values.values()]
  };
}
