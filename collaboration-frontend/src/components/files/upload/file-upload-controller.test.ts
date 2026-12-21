import assert from 'node:assert/strict';
import test from 'node:test';

import { UnifiedFileUploadController } from './file-upload-controller';
import type { UnifiedFileCommandPort } from '@/api/unified-file-command-port';
import { ApiError } from '@/lib/api';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const workspace = {
  projectId: 503,
  projectName: '测试项目',
  roleCode: 'PROJECT_OWNER',
  roleName: '项目负责人',
  targetPath: '/p/503/files',
  expiresAt: '2099-08-16T00:00:00Z'
} satisfies ActiveCollaborationWorkspace;

function uploadSession(state = 'UPLOADING') {
  return {
    sessionId: 'ufs_test',
    projectId: '503',
    state,
    expiresAt: '2099-08-16T01:00:00Z',
    entries: [{
      entryOrdinal: 1,
      requestedRelativePath: '',
      originalName: '现场记录.pdf',
      contentType: 'application/pdf',
      state,
      sizeBytes: 8,
      chunkSizeBytes: 4,
      partCount: 2,
      receivedPartNumbers: [],
      targetDirectoryId: 'ldh_target',
      declaredChecksum: null,
      receivedParts: [] as Array<{ partNumber: number; sizeBytes: number; checksum: string }>
    }]
  };
}

/** Each scenario declares only the HTTP operations it may actually exercise. */
function uploadPortDouble(port: Partial<UnifiedFileCommandPort>): UnifiedFileCommandPort {
  return port as UnifiedFileCommandPort;
}

test('hashes, prepares, chunks and finalizes one file with visible progress', async () => {
  const partCalls: Array<{ part: number; checksum: string; size: number }> = [];
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async (_workspace, request) => {
      assert.deepEqual(request.entries, [{
        targetDirectoryId: 'ldh_target',
        expectedTargetRowVersion: 4,
        requestedRelativePath: '',
        originalName: '现场记录.pdf',
        contentType: 'application/pdf',
        declaredSizeBytes: 8,
        declaredChecksum: 'hash-8'
      }]);
      return uploadSession();
    },
    uploadPart: async (_workspace, _session, _entry, part, blob, checksum) => {
      partCalls.push({ part, checksum, size: blob.size });
      return { partNumber: part, receivedBytes: blob.size, idempotent: false, state: 'UPLOADING' };
    },
    finalizeUpload: async () => ({ ...uploadSession('AVAILABLE').entries[0]!, state: 'AVAILABLE' })
  };
  const controller = new UnifiedFileUploadController(port as UnifiedFileCommandPort, {
    hashBlob: async (blob) => `hash-${blob.size}`,
    createIdempotencyKey: () => 'upload-key'
  });
  const file = new File(['12345678'], '现场记录.pdf', { type: 'application/pdf' });

  await controller.start(workspace, 'ldh_target', 4, [file]);

  assert.deepEqual(partCalls, [
    { part: 1, checksum: 'hash-4', size: 4 },
    { part: 2, checksum: 'hash-4', size: 4 }
  ]);
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
  assert.equal(controller.tasks[0]?.progress, 100);
  assert.equal(controller.running, false);
  assert.equal(controller.error, null);
});

test('browser bytes progress reports the in-flight part without counting it as acknowledged', async () => {
  let signalPartSent!: () => void;
  const partSent = new Promise<void>((resolve) => { signalPartSent = resolve; });
  let releaseAck!: () => void;
  const ack = new Promise<void>((resolve) => { releaseAck = resolve; });
  const controller = new UnifiedFileUploadController(uploadPortDouble({
    prepareUpload: async () => uploadSession(),
    uploadPart: async (_scope, _session, _ordinal, part, blob, _checksum, _type, _signal, reportProgress) => {
      if (part === 2) {
        reportProgress?.(2);
        signalPartSent();
        await ack;
      }
      return { partNumber: part, receivedBytes: blob.size, idempotent: false, state: 'UPLOADING' };
    },
    finalizeUpload: async () => uploadSession('AVAILABLE').entries[0]!
  }), { hashBlob: async () => 'hash' });
  const working = controller.start(workspace, 'ldh_target', 4, [new File(['12345678'], '现场记录.pdf')]);
  await partSent;
  const sending = controller.tasks[0];
  releaseAck();
  await working;
  assert.deepEqual([sending?.progress, sending?.sentBytes, sending?.confirmedBytes], [75, 6, 4]);
  assert.deepEqual([controller.tasks[0]?.sentBytes, controller.tasks[0]?.confirmedBytes], [8, 8]);
});

test('parallel multi-part uploads aggregate progress across concurrent parts before finalizing', async () => {
  const uploaded: number[] = [];
  let inFlight = 0;
  let peakInFlight = 0;
  const controller = new UnifiedFileUploadController(uploadPortDouble({
    prepareUpload: async () => ({
      ...uploadSession(),
      entries: [{
        ...uploadSession().entries[0]!,
        sizeBytes: 12,
        chunkSizeBytes: 4,
        partCount: 3,
        receivedPartNumbers: []
      }]
    }),
    uploadPart: async (_scope, _session, _ordinal, part, blob, _checksum, _type, _signal, reportProgress) => {
      inFlight += 1;
      peakInFlight = Math.max(peakInFlight, inFlight);
      reportProgress?.(blob.size);
      await new Promise((resolve) => setTimeout(resolve, 10));
      uploaded.push(part);
      inFlight -= 1;
      return { partNumber: part, receivedBytes: blob.size, idempotent: false, state: 'UPLOADING' };
    },
    finalizeUpload: async () => ({
      ...uploadSession('AVAILABLE').entries[0]!,
      sizeBytes: 12,
      chunkSizeBytes: 4,
      partCount: 3
    })
  }), { hashBlob: async () => 'hash', partConcurrency: 3 });
  await controller.start(workspace, 'ldh_target', 4, [new File(['123456789012'], 'large-doc.pdf')]);
  assert.ok(peakInFlight >= 2, `expected concurrent parts, got peak ${peakInFlight}`);
  assert.deepEqual([...uploaded].sort(), [1, 2, 3]);
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
  assert.equal(controller.tasks[0]?.progress, 100);
});

test('one rejected item keeps its accepted sibling in flight until it settles', async () => {
  let releaseSecond!: () => void;
  const second = new Promise<void>((resolve) => { releaseSecond = resolve; });
  const entries = ['前一份.pdf', '后一份.pdf'].map((originalName, index) => ({
    ...uploadSession().entries[0]!, originalName, entryOrdinal: index + 1
  }));
  const finalized: number[] = [];
  const controller = new UnifiedFileUploadController(uploadPortDouble({
    prepareUpload: async () => ({ ...uploadSession(), entries }),
    uploadPart: async (_scope, _session, ordinal, part, body) => {
      if (ordinal === 1) throw new ApiError('UPLOAD_PART_CHECKSUM_MISMATCH', '分片被拒绝', '', undefined, 400);
      await second;
      return { partNumber: part, receivedBytes: body.size, idempotent: false, state: 'UPLOADING' };
    },
    finalizeUpload: async (_scope, _session, ordinal) => {
      finalized.push(ordinal);
      return { ...entries[ordinal - 1]!, state: 'AVAILABLE' };
    }
  }), { hashBlob: async () => 'hash', concurrency: 2 });
  const handling = controller.start(workspace, 'ldh_target', 4, entries.map(({ originalName }) =>
    new File(['12345678'], originalName)));
  await new Promise<void>((resolve) => setImmediate(resolve));
  const before = [controller.running, ...controller.tasks.map((task) => task.state)];
  releaseSecond();
  await handling;

  assert.deepEqual(before, [true, 'FAILED', 'UPLOADING']);
  assert.deepEqual(controller.tasks.map((task) => task.state), ['FAILED', 'AVAILABLE']);
  assert.deepEqual(finalized, [2]);
  assert.equal(controller.running, false);
});

test('a revalidated same-scope workspace preserves the original File and session between parts', async () => {
  let continueSecondHash!: (checksum: string) => void;
  const secondHash = new Promise<string>((resolve) => { continueSecondHash = resolve; });
  let announceSecondHash!: () => void;
  const secondHashStarted = new Promise<void>((resolve) => { announceSecondHash = resolve; });
  let prepares = 0;
  const partScopes: ActiveCollaborationWorkspace[] = [];
  const finalScopes: ActiveCollaborationWorkspace[] = [];
  let originalSignal: AbortSignal | undefined;
  const file = new File(['12345678'], '现场记录.pdf');
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async () => { prepares += 1; return uploadSession(); },
    uploadPart: async (scope, sessionId, _ordinal, partNumber, body, _checksum, _type, signal) => {
      assert.equal(sessionId, 'ufs_test');
      partScopes.push(scope);
      originalSignal ??= signal;
      return { partNumber, receivedBytes: body.size, idempotent: false, state: 'UPLOADING' };
    },
    finalizeUpload: async (scope) => {
      finalScopes.push(scope);
      return { ...uploadSession('AVAILABLE').entries[0]!, state: 'AVAILABLE' };
    }
  };
  const controller = new UnifiedFileUploadController(port as UnifiedFileCommandPort, {
    hashBlob: async (blob) => {
      if (!(blob instanceof File) && await blob.text() === '5678') {
        announceSecondHash();
        return secondHash;
      }
      return 'hash';
    }
  });
  const uploading = controller.start(workspace, 'ldh_target', 4, [file]);
  await secondHashStarted;
  const renewed = { ...workspace, expiresAt: '2099-08-16T00:30:00Z' };

  assert.equal(controller.replaceRevalidatedWorkspace(renewed), true);
  assert.strictEqual(controller.tasks[0]?.file, file);
  assert.equal(controller.tasks[0]?.progress, 50);
  assert.equal(controller.sessionId, 'ufs_test');
  assert.equal(originalSignal?.aborted, false);
  continueSecondHash('hash');
  await uploading;

  assert.equal(prepares, 1);
  assert.deepEqual(partScopes, [workspace, renewed]);
  assert.deepEqual(finalScopes, [renewed]);
  assert.strictEqual(controller.tasks[0]?.file, file);
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
});

test('recoverExisting verifies and attaches the original session without preparing or writing', async () => {
  const file = new File(['12345678'], '现场记录.pdf');
  const original = {
    ...uploadSession(),
    entries: [{
      ...uploadSession().entries[0]!,
      receivedPartNumbers: [1],
      declaredChecksum: await digest(file),
      receivedParts: [{ partNumber: 1, sizeBytes: 4, checksum: await digest(file.slice(0, 4)) }]
    }]
  };
  const writes: string[] = [];
  let reads = 0;
  const controller = new UnifiedFileUploadController(uploadPortDouble({
    readUpload: async (scope, sessionId) => {
      assert.strictEqual(scope, workspace);
      assert.equal(sessionId, original.sessionId);
      reads += 1;
      return original;
    },
    prepareUpload: async () => { writes.push('prepare'); return original; },
    uploadPart: async (_scope, _sessionId, _ordinal, partNumber, body) => {
      writes.push(`part:${partNumber}`);
      return { partNumber, receivedBytes: body.size, idempotent: false, state: 'UPLOADING' };
    },
    finalizeUpload: async () => {
      writes.push('finalize');
      return { ...original.entries[0]!, state: 'AVAILABLE' };
    }
  }));

  const recovered = await controller.recoverExisting(workspace, original.sessionId, [{ entryOrdinal: 1, file }]);

  assert.deepEqual(recovered, { ok: true, state: 'ATTACHED' });
  assert.equal(reads, 1);
  assert.deepEqual(writes, []);
  assert.strictEqual(controller.tasks[0]?.file, file);
  assert.equal(controller.sessionId, original.sessionId);
  assert.equal(controller.tasks[0]?.entryOrdinal, 1);
  assert.equal(controller.tasks[0]?.progress, 50);
  assert.equal(controller.running, false);
  await controller.retry();
  assert.deepEqual(writes, ['part:2', 'finalize']);
  assert.equal(reads, 2);
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
});

async function digest(blob: Blob): Promise<string> {
  const bytes = await crypto.subtle.digest('SHA-256', await blob.arrayBuffer());
  return [...new Uint8Array(bytes)].map((byte) => byte.toString(16).padStart(2, '0')).join('');
}

test('retry observes a processing entry without resending its already accepted finalize', async () => {
  let finalizes = 0;
  let reads = 0;
  const completeParts = {
    ...uploadSession(),
    entries: [{ ...uploadSession().entries[0]!, receivedPartNumbers: [1, 2] }]
  };
  const controller = new UnifiedFileUploadController(uploadPortDouble({
    prepareUpload: async () => completeParts,
    uploadPart: async () => { throw new Error('stored parts must not be resent'); },
    finalizeUpload: async () => {
      finalizes += 1;
      return { ...completeParts.entries[0]!, state: 'SCANNING' };
    },
    readUpload: async () => {
      reads += 1;
      if (reads === 1) throw new TypeError('status response lost');
      return {
        ...completeParts,
        entries: [{ ...completeParts.entries[0]!, state: reads === 2 ? 'SCANNING' : 'AVAILABLE' }]
      };
    }
  }), { hashBlob: async () => 'hash' });
  await controller.start(workspace, 'ldh_target', 4, [new File(['12345678'], '现场记录.pdf')]);
  assert.equal(finalizes, 1);
  assert.equal(controller.tasks[0]?.state, 'AWAITING_CONFIRMATION');

  await controller.retry();

  assert.equal(finalizes, 1);
  assert.equal(reads, 3);
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
});

test('a lost finalize acknowledgement is checked against the same session before reporting success', async () => {
  const calls: string[] = [];
  const prepared = uploadSession();
  const stored = { ...prepared.entries[0]!, receivedPartNumbers: [1, 2] };
  const controller = new UnifiedFileUploadController(uploadPortDouble({
    prepareUpload: async () => ({ ...prepared, entries: [stored] }),
    uploadPart: async () => { throw new Error('stored parts must not be resent'); },
    finalizeUpload: async () => {
      calls.push('finalize');
      throw new TypeError('acknowledgement lost');
    },
    readUpload: async (scope, id) => {
      assert.equal(scope.projectId, workspace.projectId);
      calls.push(`read:${id}`);
      return { ...prepared, entries: [{ ...stored, state: 'AVAILABLE' }] };
    }
  }), { hashBlob: async () => 'hash' });

  await controller.start(workspace, 'ldh_target', 4, [new File(['12345678'], '现场记录.pdf')]);

  assert.deepEqual(calls, ['finalize', 'read:ufs_test']);
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
});

test('retry re-finalizes a RETRYING entry whose previous composition was not accepted', async () => {
  let finalizes = 0;
  let reads = 0;
  const completeParts = {
    ...uploadSession(), entries: [{ ...uploadSession().entries[0]!, receivedPartNumbers: [1, 2] }]
  };
  const controller = new UnifiedFileUploadController(uploadPortDouble({
    prepareUpload: async () => completeParts,
    uploadPart: async () => { throw new Error('stored parts must not be resent'); },
    finalizeUpload: async () => {
      finalizes += 1;
      if (finalizes === 1) throw new TypeError('composition failed before staging object was recorded');
      return { ...completeParts.entries[0]!, state: 'AVAILABLE' };
    },
    readUpload: async () => {
      reads += 1;
      return { ...completeParts, entries: [{ ...completeParts.entries[0]!, state: 'RETRYING' }] };
    }
  }), { hashBlob: async () => 'hash', wait: async () => {} });
  await controller.start(workspace, 'ldh_target', 4, [new File(['12345678'], '现场记录.pdf')]);
  assert.equal(finalizes, 1);
  assert.equal(controller.tasks[0]?.state, 'FAILED');

  await controller.retry();

  assert.equal(finalizes, 2);
  assert.equal(reads, 2, 'one read to reconcile the lost acknowledgement, another before retry');
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
  assert.equal(controller.error, null);
});

test('recoverExisting verifies a RETRYING entry and retries only its missing part before finalization', async () => {
  const file = new File(['12345678'], '现场记录.pdf');
  const original = { ...uploadSession(), entries: [{ ...uploadSession().entries[0]!, state: 'RETRYING',
    receivedPartNumbers: [1], declaredChecksum: await digest(file),
    receivedParts: [{ partNumber: 1, sizeBytes: 4, checksum: await digest(file.slice(0, 4)) }] }] };
  const writes: string[] = [];
  const controller = new UnifiedFileUploadController(uploadPortDouble({
    readUpload: async () => original,
    prepareUpload: async () => { writes.push('prepare'); return original; },
    uploadPart: async (_scope, _sessionId, _ordinal, partNumber, body) => {
      writes.push(`part:${partNumber}`);
      return { partNumber, receivedBytes: body.size, idempotent: false, state: 'UPLOADING' };
    },
    finalizeUpload: async () => { writes.push('finalize'); return { ...original.entries[0]!, state: 'AVAILABLE' }; }
  }));

  assert.deepEqual(await controller.recoverExisting(workspace, original.sessionId, [{ entryOrdinal: 1, file }]), { ok: true, state: 'ATTACHED' });
  assert.strictEqual(controller.tasks[0]?.file, file);
  assert.equal(controller.tasks[0]?.state, 'UPLOADING');
  assert.deepEqual(writes, []);
  await controller.retry();

  assert.deepEqual(writes, ['part:2', 'finalize']);
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
});

test('recovery rejects unverifiable, mismatched and non-resumable records without writes', async () => {
  const file = new File(['12345678'], '现场记录.pdf');
  const valid = {
    ...uploadSession(),
    entries: [{
      ...uploadSession().entries[0]!,
      declaredChecksum: await digest(file),
      receivedPartNumbers: [1],
      receivedParts: [{ partNumber: 1, sizeBytes: 4, checksum: await digest(file.slice(0, 4)) }]
    }]
  };
  const cases = [
    { ...valid, projectId: '504' },
    { ...valid, sessionId: 'ufs_other' },
    { ...valid, state: 'FAILED' },
    { ...valid, state: 'EXPIRED' },
    { ...valid, state: 'CANCELLED' },
    { ...valid, state: 'RETRYING' },
    ...['VERIFYING', 'SCANNING', 'COMMITTING', 'FAILED', 'CANCELLED'].map((state) => ({
      ...valid, entries: [{ ...valid.entries[0]!, state }]
    })),
    { ...valid, expiresAt: '2000-01-01T00:00:00Z' },
    { ...valid, entries: [{ ...valid.entries[0]!, declaredChecksum: null }] },
    { ...valid, entries: [{ ...valid.entries[0]!, declaredChecksum: '0'.repeat(64) }] },
    { ...valid, entries: [{ ...valid.entries[0]!, originalName: '其他.pdf' }] },
    { ...valid, entries: [{ ...valid.entries[0]!, sizeBytes: 9 }] },
    { ...valid, entries: [{ ...valid.entries[0]!, partCount: 3 }] },
    { ...valid, entries: [{ ...valid.entries[0]!, receivedPartNumbers: [1, 1] }] },
    { ...valid, entries: [{ ...valid.entries[0]!, receivedPartNumbers: [2] }] },
    { ...valid, entries: [{ ...valid.entries[0]!, receivedParts: [] }] },
    { ...valid, entries: [{ ...valid.entries[0]!, receivedParts: [{ partNumber: 1, sizeBytes: 3, checksum: '0'.repeat(64) }] }] },
    { ...valid, entries: [{ ...valid.entries[0]!, receivedParts: [{ partNumber: 1, sizeBytes: 4, checksum: '0'.repeat(64) }] }] },
    { ...valid, entries: [valid.entries[0]!, valid.entries[0]!] }
  ];
  for (const record of cases) {
    const writes: string[] = [];
    const controller = new UnifiedFileUploadController(uploadPortDouble({
      readUpload: async () => record,
      prepareUpload: async () => { writes.push('prepare'); return valid; },
      uploadPart: async () => { writes.push('part'); throw new Error('must not write'); },
      finalizeUpload: async () => { writes.push('finalize'); throw new Error('must not finalize'); }
    }));
    const result = await controller.recoverExisting(workspace, valid.sessionId, [{ entryOrdinal: 1, file }]);
    assert.equal(result.ok, false);
    assert.deepEqual(writes, []);
    assert.equal(controller.sessionId, null);
    assert.deepEqual(controller.tasks, []);
    assert.equal(controller.running, false);
  }
});

test('an already AVAILABLE upload is reported without choosing a File or requesting any write', async () => {
  const writes: string[] = [];
  const controller = new UnifiedFileUploadController(uploadPortDouble({
    readUpload: async () => uploadSession('AVAILABLE'),
    prepareUpload: async () => { writes.push('prepare'); throw new Error('must not prepare'); },
    uploadPart: async () => { writes.push('part'); throw new Error('must not upload'); },
    finalizeUpload: async () => { writes.push('finalize'); throw new Error('must not finalize'); }
  }));

  const result = await controller.recoverExisting(workspace, 'ufs_test', []);
  await controller.retry();

  assert.deepEqual(result, { ok: true, state: 'AVAILABLE' });
  assert.equal(controller.sessionId, 'ufs_test');
  assert.deepEqual(controller.tasks, []);
  assert.deepEqual(writes, []);
});

test('a reattached session cannot send a part after its target binding changes', async () => {
  const file = new File(['12345678'], '现场记录.pdf');
  const original = {
    ...uploadSession(),
    entries: [{ ...uploadSession().entries[0]!, declaredChecksum: await digest(file), receivedParts: [], receivedPartNumbers: [] }]
  };
  let reads = 0;
  const writes: string[] = [];
  const controller = new UnifiedFileUploadController(uploadPortDouble({
    readUpload: async () => ++reads === 1 ? original : {
      ...original, entries: [{ ...original.entries[0]!, targetDirectoryId: 'ldh_other' }]
    },
    uploadPart: async () => { writes.push('part'); throw new Error('must not upload to a changed binding'); },
    finalizeUpload: async () => { writes.push('finalize'); throw new Error('must not finalize'); }
  }));
  assert.equal((await controller.recoverExisting(workspace, original.sessionId, [{ entryOrdinal: 1, file }])).ok, true);

  await controller.retry();

  assert.deepEqual(writes, []);
  assert.equal(controller.sessionId, original.sessionId);
  assert.equal(controller.tasks[0]?.state, 'FAILED');
});

test('ordinary picker recovery accepts the server canonical relative path without inventing a folder path', async () => {
  const file = new File(['12345678'], '现场记录.pdf');
  assert.equal(file.webkitRelativePath || '', '');
  const original = {
    ...uploadSession(),
    entries: [{
      ...uploadSession().entries[0]!,
      requestedRelativePath: '原目录/现场记录.pdf',
      declaredChecksum: await digest(file),
      receivedParts: []
    }]
  };
  const controller = new UnifiedFileUploadController({ readUpload: async () => original } as unknown as UnifiedFileCommandPort);

  const result = await controller.recoverExisting(workspace, original.sessionId, [{ entryOrdinal: 1, file }]);

  assert.deepEqual(result, { ok: true, state: 'ATTACHED' });
  assert.strictEqual(controller.tasks[0]?.file, file);
  assert.equal(controller.tasks[0]?.relativePath, '原目录/现场记录.pdf');
  assert.equal(file.webkitRelativePath || '', '');
});

test('recovery cannot attach when its session expires during a pending checksum', async () => {
  const file = new File(['12345678'], '现场记录.pdf');
  const checksum = await digest(file);
  let now = Date.now();
  const expiresAt = now + 60_000;
  let finishHash!: (value: string) => void;
  const pendingHash = new Promise<string>((resolve) => { finishHash = resolve; });
  let announceHash!: () => void;
  const hashStarted = new Promise<void>((resolve) => { announceHash = resolve; });
  const record = {
    ...uploadSession(), expiresAt: new Date(expiresAt).toISOString(),
    entries: [{ ...uploadSession().entries[0]!, declaredChecksum: checksum, receivedParts: [] }]
  };
  const controller = new UnifiedFileUploadController({ readUpload: async () => record } as unknown as UnifiedFileCommandPort, {
    now: () => now,
    hashBlob: async () => { announceHash(); return pendingHash; }
  });
  const recovering = controller.recoverExisting(workspace, record.sessionId, [{ entryOrdinal: 1, file }]);
  await hashStarted;
  now = expiresAt;
  finishHash(checksum);

  const result = await recovering;

  assert.equal(result.ok, false);
  if (!result.ok) assert.equal(result.error.code, 'UPLOAD_RECOVERY_EXPIRED');
  assert.equal(controller.sessionId, null);
  assert.deepEqual(controller.tasks, []);
});

test('recovery requires a complete unique ordinal selection and never falls back to selection order', async () => {
  const first = new File(['12345678'], '现场记录.pdf');
  const second = new File(['abcdefgh'], '第二份.pdf');
  const original = {
    ...uploadSession(), entries: [
      { ...uploadSession().entries[0]!, entryOrdinal: 5, originalName: second.name,
        requestedRelativePath: second.name, declaredChecksum: await digest(second), receivedParts: [] },
      { ...uploadSession().entries[0]!, entryOrdinal: 1, requestedRelativePath: first.name,
        declaredChecksum: await digest(first), receivedParts: [] }
    ]
  };
  const controller = new UnifiedFileUploadController({ readUpload: async () => original } as unknown as UnifiedFileCommandPort);
  assert.equal((await controller.recoverExisting(workspace, original.sessionId, [
    { entryOrdinal: 1, file: first }, { entryOrdinal: 5, file: second }
  ])).ok, true);
  assert.deepEqual(controller.tasks.map((task) => [task.entryOrdinal, task.name]), [[5, second.name], [1, first.name]]);
  const invalidSelections = [
    [{ entryOrdinal: 1, file: first }],
    [{ entryOrdinal: 1, file: first }, { entryOrdinal: 1, file: second }],
    [{ entryOrdinal: 1, file: first }, { entryOrdinal: 5, file: first }],
    [{ entryOrdinal: 5, file: first }, { entryOrdinal: 1, file: second }],
    [{ entryOrdinal: 1, file: first }, { entryOrdinal: 2, file: second }]
  ];
  for (const selections of invalidSelections) {
    const rejected = new UnifiedFileUploadController({ readUpload: async () => original } as unknown as UnifiedFileCommandPort);
    assert.equal((await rejected.recoverExisting(workspace, original.sessionId, selections)).ok, false);
    assert.equal(rejected.sessionId, null);
    assert.deepEqual(rejected.tasks, []);
  }
});

test('a cancelled recovery checksum cannot attach its original session over a new project upload', async () => {
  const originalFile = new File(['12345678'], '现场记录.pdf');
  const original = { ...uploadSession(), entries: [{ ...uploadSession().entries[0]!,
    declaredChecksum: await digest(originalFile), receivedParts: [] }] };
  let finishHash!: (value: string) => void;
  const pendingHash = new Promise<string>((resolve) => { finishHash = resolve; });
  let announceHash!: () => void;
  const hashStarted = new Promise<void>((resolve) => { announceHash = resolve; });
  const writes: string[] = [];
  const controller = new UnifiedFileUploadController(uploadPortDouble({
    readUpload: async () => original,
    prepareUpload: async (scope, request) => {
      writes.push(`prepare:${scope.projectId}`);
      return { ...uploadSession('AVAILABLE'), projectId: String(scope.projectId), sessionId: 'ufs_new',
        entries: [{ ...uploadSession('AVAILABLE').entries[0]!, originalName: request.entries[0]!.originalName }] };
    },
    changeUploadState: async () => { writes.push('cancel'); return original; }
  }), {
    hashBlob: async (blob) => {
      if (blob === originalFile) { announceHash(); return pendingHash; }
      return 'new-checksum';
    }
  });
  const recovering = controller.recoverExisting(workspace, original.sessionId, [{ entryOrdinal: 1, file: originalFile }]);
  await hashStarted;
  await controller.cancel();
  controller.reset();
  const nextFile = new File(['new'], '新记录.txt');
  await controller.start({ ...workspace, projectId: 504 }, 'ldh_new', 9, [nextFile]);
  finishHash(original.entries[0]!.declaredChecksum);
  const result = await recovering;

  assert.equal(result.ok, false);
  if (!result.ok) assert.equal(result.error.code, 'UPLOAD_RECOVERY_CANCELLED');
  assert.deepEqual(writes, ['prepare:504']);
  assert.equal(controller.sessionId, 'ufs_new');
  assert.strictEqual(controller.tasks[0]?.file, nextFile);
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
  assert.equal(controller.running, false);
});

test('preserves a folder relative path and exposes a conflict for an explicit decision', async () => {
  const decisions: string[] = [];
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async (_workspace, request) => {
      assert.equal(request.entries[0]?.requestedRelativePath, '一层/二层/记录.txt');
      return {
        ...uploadSession(),
        entries: [{
          ...uploadSession().entries[0]!,
          requestedRelativePath: '一层/二层/记录.txt',
          originalName: '记录.txt',
          sizeBytes: 4,
          partCount: 1
        }]
      };
    },
    uploadPart: async () => ({ partNumber: 1, receivedBytes: 4, idempotent: false, state: 'UPLOADING' }),
    finalizeUpload: async () => ({
      ...uploadSession().entries[0]!,
      originalName: '记录.txt',
      requestedRelativePath: '一层/二层/记录.txt',
      state: 'WAITING_FOR_CONFLICT'
    }),
    resolveUploadConflict: async (_workspace, _session, _ordinal, action) => {
      decisions.push(action);
      return {
        ...uploadSession().entries[0]!,
        originalName: '记录.txt',
        state: 'AVAILABLE'
      };
    }
  };
  const controller = new UnifiedFileUploadController(port as UnifiedFileCommandPort, {
    hashBlob: async (blob) => `hash-${blob.size}`
  });
  const file = new File(['1234'], '记录.txt', { type: 'text/plain' });
  Object.defineProperty(file, 'webkitRelativePath', { value: '一层/二层/记录.txt' });

  await controller.start(workspace, 'ldh_target', 1, [file]);
  assert.equal(controller.tasks[0]?.state, 'WAITING_FOR_CONFLICT');

  await controller.resolveConflict(1, 'OVERWRITE');
  assert.deepEqual(decisions, ['OVERWRITE']);
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
});

test('cancelling aborts the active transfer and keeps stale completion from reviving it', async () => {
  let resolvePart!: () => void;
  const part = new Promise<void>((resolve) => { resolvePart = resolve; });
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async () => uploadSession(),
    uploadPart: async () => {
      await part;
      return { partNumber: 1, receivedBytes: 4, idempotent: false, state: 'UPLOADING' };
    },
    changeUploadState: async () => ({ ...uploadSession('CANCELLED'), state: 'CANCELLED' })
  };
  const controller = new UnifiedFileUploadController(port as UnifiedFileCommandPort, {
    hashBlob: async (blob) => `hash-${blob.size}`
  });
  const running = controller.start(
    workspace,
    'ldh_target',
    4,
    [new File(['12345678'], '现场记录.pdf')]
  );
  await Promise.resolve();
  await Promise.resolve();

  await controller.cancel();
  resolvePart();
  await running;

  assert.equal(controller.tasks[0]?.state, 'CANCELLED');
  assert.equal(controller.running, false);
});

test('pausing invalidates the active transfer without turning paused tasks into failures', async () => {
  let rejectPart!: (error: Error) => void;
  const part = new Promise<void>((_resolve, reject) => { rejectPart = reject; });
  let announcePart!: () => void;
  const partStarted = new Promise<void>((resolve) => { announcePart = resolve; });
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async () => uploadSession(),
    uploadPart: async () => {
      announcePart();
      await part;
      return { partNumber: 1, receivedBytes: 4, idempotent: false, state: 'UPLOADING' };
    },
    changeUploadState: async () => ({ ...uploadSession('PAUSED'), state: 'PAUSED' })
  };
  const controller = new UnifiedFileUploadController(
    port as UnifiedFileCommandPort,
    { hashBlob: async (blob) => `hash-${blob.size}` }
  );
  const running = controller.start(
    workspace,
    'ldh_target',
    4,
    [new File(['12345678'], '现场记录.pdf')]
  );
  await partStarted;

  const pausing = controller.pause();
  rejectPart(new DOMException('Aborted', 'AbortError'));
  await Promise.allSettled([running, pausing]);

  assert.equal(controller.tasks[0]?.state, 'PAUSED');
  assert.equal(controller.paused, true);
  assert.equal(controller.running, false);
});

test('a retry after a lost prepare response reuses the same idempotency key', async () => {
  const keys: string[] = [];
  let attempts = 0;
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async (_workspace, _request, key) => {
      keys.push(key);
      attempts += 1;
      if (attempts === 1) throw new TypeError('network interrupted');
      return uploadSession();
    },
    uploadPart: async (_workspace, _session, _entry, part, blob) => ({
      partNumber: part,
      receivedBytes: blob.size,
      idempotent: false,
      state: 'UPLOADING'
    }),
    finalizeUpload: async () => ({
      ...uploadSession('AVAILABLE').entries[0]!,
      state: 'AVAILABLE'
    })
  };
  const controller = new UnifiedFileUploadController(
    port as UnifiedFileCommandPort,
    {
      hashBlob: async (blob) => `hash-${blob.size}`,
      createIdempotencyKey: () => 'stable-upload-key'
    }
  );
  const file = new File(['12345678'], '现场记录.pdf', { type: 'application/pdf' });

  await controller.start(workspace, 'ldh_target', 4, [file]);
  assert.equal(controller.tasks[0]?.state, 'FAILED');

  await controller.retry();

  assert.deepEqual(keys, ['stable-upload-key', 'stable-upload-key']);
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
  assert.equal(controller.tasks[0]?.progress, 100);
  assert.equal(controller.error, null);
});

test('BIM source files are routed away before ordinary upload prepare is called', async () => {
  let prepares = 0;
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async () => {
      prepares += 1;
      return uploadSession();
    }
  };
  const controller = new UnifiedFileUploadController(port as UnifiedFileCommandPort);

  await assert.rejects(
    controller.start(
      workspace,
      'ldh_target',
      4,
      [new File(['ifc'], '机电模型.IFC', { type: 'application/octet-stream' })]
    ),
    /请在“模型预览”中选择模型身份/
  );

  assert.equal(prepares, 0);
  assert.deepEqual(controller.tasks, []);
});

test('an exact temporary-project grant allows IFC and OBJ through the existing resumable upload path', async () => {
  for (const extension of ['IFC', 'obj']) {
    const file = new File(['1234'], `现场模型.${extension}`, { type: 'application/octet-stream' });
    let prepares = 0;
    const entry = { ...uploadSession().entries[0]!, originalName: file.name, sizeBytes: 4, partCount: 1 };
    const port: Partial<UnifiedFileCommandPort> = {
      prepareUpload: async (scope, request) => {
        prepares += 1;
        assert.equal(scope, workspace);
        assert.equal(request.entries[0]?.targetDirectoryId, 'ldh_authorized_child');
        assert.equal(request.entries[0]?.expectedTargetRowVersion, 7);
        assert.equal(request.entries[0]?.contentType, 'application/octet-stream');
        return { ...uploadSession(), entries: [entry] };
      },
      uploadPart: async () => ({ partNumber: 1, receivedBytes: 4, idempotent: false, state: 'UPLOADING' }),
      finalizeUpload: async () => ({ ...entry, state: 'AVAILABLE' })
    };
    const controller = new UnifiedFileUploadController(port as UnifiedFileCommandPort, { hashBlob: async () => 'hash' });
    await controller.start(workspace, 'ldh_authorized_child', 7, [file], {
      projectId: workspace.projectId, modelUploadFormats: ['IFC', 'OBJ']
    });
    assert.equal(prepares, 1);
    assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
  }
});

test('model grants never bypass project, format or whole-batch model checks', async () => {
  let prepares = 0;
  const port = { prepareUpload: async () => { prepares += 1; return uploadSession(); } } as unknown as UnifiedFileCommandPort;
  const cases = [
    { files: ['模型.ifc'], grant: { projectId: 504, modelUploadFormats: ['IFC'] } },
    { files: ['模型.obj'], grant: null },
    { files: ['模型.ifc'], grant: { projectId: 503, modelUploadFormats: ['OBJ'] } },
    { files: ['模型.ifc', '禁止.rvt'], grant: { projectId: 503, modelUploadFormats: ['IFC', 'RVT'] } },
    { files: ['模型.ifc', '禁止.glb'], grant: { projectId: 503, modelUploadFormats: ['IFC', 'GLB'] } },
    { files: ['模型.ifc', '禁止.stl'], grant: { projectId: 503, modelUploadFormats: ['IFC', 'STL'] } }
  ];
  for (const item of cases) {
    const controller = new UnifiedFileUploadController(port, { hashBlob: async () => 'hash' });
    await assert.rejects(controller.start(workspace, 'ldh_target', 4,
      item.files.map((name) => new File(['text'], name, { type: 'text/plain' })), item.grant));
    assert.deepEqual(controller.tasks, []);
  }
  assert.equal(prepares, 0);
});

test('a late file checksum cannot prepare an old model against a replacement workspace', async () => {
  let finishOldHash!: (value: string) => void;
  const oldHash = new Promise<string>((resolve) => { finishOldHash = resolve; });
  const prepares: number[] = [];
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async (scope) => {
      prepares.push(scope.projectId);
      return { ...uploadSession('AVAILABLE'), entries: [{ ...uploadSession('AVAILABLE').entries[0]!, originalName: '新记录.txt' }] };
    }
  };
  const controller = new UnifiedFileUploadController(port as UnifiedFileCommandPort, {
    hashBlob: async (blob) => blob instanceof File && blob.name === '旧模型.ifc' ? oldHash : 'new-hash'
  });
  const old = controller.start(workspace, 'ldh_old', 4, [new File(['old'], '旧模型.ifc')], {
    projectId: 503, modelUploadFormats: ['IFC']
  });
  controller.reset();
  await controller.start({ ...workspace, projectId: 504 }, 'ldh_new', 9, [new File(['new'], '新记录.txt')]);
  finishOldHash('old-hash');
  await old;
  assert.deepEqual(prepares, [504]);
  assert.equal(controller.tasks[0]?.name, '新记录.txt');
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
});

test('a late cancellation cannot cancel the next project upload', async () => {
  let finishCancel!: (value: ReturnType<typeof uploadSession>) => void;
  const cancellation = new Promise<ReturnType<typeof uploadSession>>((resolve) => { finishCancel = resolve; });
  let finishHash!: (value: string) => void;
  const nextHash = new Promise<string>((resolve) => { finishHash = resolve; });
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async () => uploadSession('AVAILABLE'),
    changeUploadState: async () => cancellation
  };
  const controller = new UnifiedFileUploadController(port as UnifiedFileCommandPort, {
    hashBlob: async (blob) => blob instanceof File && blob.name === '新记录.pdf' ? nextHash : 'hash'
  });
  await controller.start(workspace, 'ldh_old', 1, [new File(['old'], '现场记录.pdf')]);
  const cancelling = controller.cancel();
  controller.reset();
  const next = controller.start({ ...workspace, projectId: 504 }, 'ldh_new', 2, [new File(['new'], '新记录.pdf')]);
  finishCancel(uploadSession('CANCELLED'));
  await cancelling;
  assert.equal(controller.tasks[0]?.state, 'HASHING');
  finishHash('new-hash');
  await next;
});

test('a late resume response cannot restore old model task state in the next project', async () => {
  let finishResume!: (value: ReturnType<typeof uploadSession>) => void;
  const resumeResult = new Promise<ReturnType<typeof uploadSession>>((resolve) => { finishResume = resolve; });
  let finishHash!: (value: string) => void;
  const nextHash = new Promise<string>((resolve) => { finishHash = resolve; });
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async () => uploadSession('AVAILABLE'),
    changeUploadState: async () => resumeResult
  };
  const controller = new UnifiedFileUploadController(port as UnifiedFileCommandPort, {
    hashBlob: async (blob) => blob instanceof File && blob.name === '新记录.pdf' ? nextHash : 'hash'
  });
  await controller.start(workspace, 'ldh_old', 1, [new File(['old'], '现场记录.pdf')]);
  const resuming = controller.resume();
  controller.reset();
  const next = controller.start({ ...workspace, projectId: 504 }, 'ldh_new', 2, [new File(['new'], '新记录.pdf')]);
  finishResume(uploadSession());
  await resuming;
  assert.equal(controller.tasks[0]?.state, 'HASHING');
  assert.equal(controller.running, true);
  finishHash('new-hash');
  await next;
});

test('a late same-name conflict decision cannot modify the next workspace upload', async () => {
  let finishConflict!: (value: ReturnType<typeof uploadSession>['entries'][number]) => void;
  const conflict = new Promise<ReturnType<typeof uploadSession>['entries'][number]>((resolve) => { finishConflict = resolve; });
  let finishHash!: (value: string) => void;
  const nextHash = new Promise<string>((resolve) => { finishHash = resolve; });
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async () => uploadSession('WAITING_FOR_CONFLICT'),
    resolveUploadConflict: async () => conflict
  };
  const controller = new UnifiedFileUploadController(port as UnifiedFileCommandPort, {
    hashBlob: async (blob) => blob instanceof File && blob.name === '新记录.pdf' ? nextHash : 'hash'
  });
  await controller.start(workspace, 'ldh_old', 1, [new File(['old'], '现场记录.pdf')]);
  const resolving = controller.resolveConflict(1, 'OVERWRITE');
  controller.reset();
  const next = controller.start({ ...workspace, projectId: 504 }, 'ldh_new', 2, [new File(['new'], '新记录.pdf')]);
  finishConflict(uploadSession('AVAILABLE').entries[0]!);
  await resolving;
  assert.equal(controller.tasks[0]?.state, 'HASHING');
  finishHash('new-hash');
  await next;
});

test('a delayed old part checksum sends no request after reset and a new workspace upload has started', async () => {
  let finishOldPartHash!: (value: string) => void;
  const oldPartHash = new Promise<string>((resolve) => { finishOldPartHash = resolve; });
  let announcePartHash!: () => void;
  const partHashStarted = new Promise<void>((resolve) => { announcePartHash = resolve; });
  let announceNewPrepare!: () => void;
  const newPrepareStarted = new Promise<void>((resolve) => { announceNewPrepare = resolve; });
  let finishNewPrepare!: (value: ReturnType<typeof uploadSession>) => void;
  const newPrepare = new Promise<ReturnType<typeof uploadSession>>((resolve) => { finishNewPrepare = resolve; });
  const partProjects: number[] = [];
  const finalizations: number[] = [];
  const entry = (name: string) => ({ ...uploadSession().entries[0]!, originalName: name, sizeBytes: 4, partCount: 1 });
  const port: Partial<UnifiedFileCommandPort> = {
    prepareUpload: async (scope, request) => {
      if (scope.projectId === 504) {
        announceNewPrepare();
        return newPrepare;
      }
      return { ...uploadSession(), sessionId: 'ufs_old', entries: [entry(request.entries[0]!.originalName)] };
    },
    uploadPart: async (scope, _session, _ordinal, partNumber, body) => {
      partProjects.push(scope.projectId);
      return { partNumber, receivedBytes: body.size, idempotent: false, state: 'UPLOADING' };
    },
    finalizeUpload: async (scope) => {
      finalizations.push(scope.projectId);
      return { ...entry('新记录.pdf'), state: 'AVAILABLE' };
    }
  };
  const controller = new UnifiedFileUploadController(port as UnifiedFileCommandPort, {
    hashBlob: async (blob) => {
      if (!(blob instanceof File) && await blob.text() === 'old!') {
        announcePartHash();
        return oldPartHash;
      }
      return 'hash';
    }
  });
  const old = controller.start(workspace, 'ldh_old', 1, [new File(['old!'], '现场记录.pdf')]);
  await partHashStarted;
  controller.reset();
  const next = controller.start({ ...workspace, projectId: 504 }, 'ldh_new', 2, [new File(['new!'], '新记录.pdf')]);
  await newPrepareStarted;
  finishOldPartHash('late-old-part-hash');
  await old;
  finishNewPrepare({ ...uploadSession(), projectId: '504', sessionId: 'ufs_new', entries: [entry('新记录.pdf')] });
  await next;
  assert.deepEqual(partProjects, [504]);
  assert.deepEqual(finalizations, [504]);
  assert.equal(controller.tasks[0]?.name, '新记录.pdf');
  assert.equal(controller.tasks[0]?.state, 'AVAILABLE');
});
