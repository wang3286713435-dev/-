import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import test from 'node:test';
import type { ReadyModelPage, ReadyModelSummary, ViewerArtifactCode } from '@zhuoyu/platform-contracts';
import { createProjectOverlayBootstrap } from '@/api/project-overlay-bootstrap';
import { ApiError } from '@/lib/api';
import { createProjectOverlayPickerController } from './project-overlay-picker-controller';

const workspace = { projectId: 844 };
const member = (id: number, revision = '51', digest = 'a'): ReadyModelSummary => ({
  modelId: String(id), revisionId: revision, artifactSetDigest: digest.repeat(64),
  modelName: `模型 ${id}`, originalName: `${id}.ifc`, revisionLabel: 'V1', componentCount: 1,
  readyAt: '2026-11-20T10:00:00Z',
});
const first = member(11);
const second = member(12, '52', 'b');
const page = (projectId: number, items: ReadyModelSummary[], nextCursor: string | null = null): ReadyModelPage => ({
  projectId: String(projectId), items, nextCursor, hasMore: nextCursor !== null, total: items.length,
});

const artifact = (artifactCode: ViewerArtifactCode, digit: string, modelId: string) => ({
  artifactCode, artifactHandle: `bimart_${createHash('sha256').update(`${modelId}:${artifactCode}`).digest('hex')}`,
  checksum: digit.repeat(64),
  sizeBytes: 507, contentType: 'application/octet-stream', rangeSupported: true,
});

const authorize = async (scope: typeof workspace, selected: ReadyModelSummary) => ({
  projectId: String(scope.projectId), modelId: selected.modelId, revisionId: selected.revisionId,
  artifactSetDigest: selected.artifactSetDigest, sessionHandle: `bimsession_model_${selected.modelId}`,
  expiresAt: '2099-01-01T00:00:00Z', allowedActions: ['VIEW_MODEL' as const],
  fragment: artifact('FRAGMENTS_MODEL', '1', selected.modelId),
  componentIndex: artifact('COMPONENT_INDEX', '2', selected.modelId),
  relations: artifact('RELATIONS', '3', selected.modelId),
});

test('prepares both authorized fixed revisions together, with the first selection as reference', async () => {
  const granted: string[] = [];
  const picker = createProjectOverlayPickerController({
    read: async (scope, query, signal) => {
      assert.equal(scope.projectId, workspace.projectId);
      assert.deepEqual(query, { cursor: null, pageSize: 50 });
      assert.equal(signal.aborted, false);
      return page(scope.projectId, [first, second]);
    },
    createBootstrap: (scope, selection, { signal }) => createProjectOverlayBootstrap(scope, selection, {
      signal,
      authorize: async (currentScope, selected) => {
        granted.push(selected.modelId);
        return authorize(currentScope, selected);
      },
    }),
  });
  await picker.open(workspace);
  picker.toggle(second);
  assert.equal(await picker.prepare(), null);
  picker.toggle(first);
  assert.deepEqual(picker.state.selected, [second, first]);
  assert.deepEqual(picker.state.reference, second);
  const payload = await picker.prepare();
  assert.ok(payload);
  assert.deepEqual(granted, [second.modelId, first.modelId]);
  assert.equal(payload.modelId, second.modelId);
  assert.deepEqual(payload.modelSources.map(source => source.bootstrap.revisionId), ['52', '51']);
  assert.equal(payload.modelSources[0]?.bootstrap.session, payload.session);
  assert.equal(Object.hasOwn(picker.state, 'payload'), false);
});

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>(yes => { resolve = yes; });
  return { promise, resolve };
}

test('switching project aborts the stale list and ignores its response even if read does not honor abort', async () => {
  const oldPage = deferred<ReadyModelPage>();
  const nextPage = deferred<ReadyModelPage>();
  let oldSignal: AbortSignal | undefined;
  const picker = createProjectOverlayPickerController({ read: (scope, _query, signal) => {
    if (scope.projectId === 844) { oldSignal = signal; return oldPage.promise; }
    return nextPage.promise;
  } });
  const openingOld = picker.open(workspace);
  const openingNew = picker.open({ projectId: 845 });
  assert.equal(oldSignal?.aborted, true);

  oldPage.resolve(page(844, [first, second]));
  await openingOld;
  assert.equal(picker.state.loading, true);
  assert.deepEqual(picker.state.items, []);

  const current = member(20);
  nextPage.resolve(page(845, [current]));
  await openingNew;
  assert.equal(picker.state.projectId, 845);
  assert.equal(picker.state.loading, false);
  assert.deepEqual(picker.state.items, [current]);
  assert.deepEqual(picker.state.selected, []);
});

test('changing selection cancels preparation and drops an otherwise valid late bootstrap', async () => {
  const stale = await createProjectOverlayBootstrap(workspace, { members: [first, second], reference: first }, { authorize });
  const pending = deferred<typeof stale>();
  let oldSignal: AbortSignal | undefined;
  const picker = createProjectOverlayPickerController({
    read: async () => page(844, [first, second]),
    createBootstrap: (_, _selection, { signal }) => { oldSignal = signal; return pending.promise; },
  });
  await picker.open(workspace);
  picker.toggle(first);
  picker.toggle(second);
  const preparing = picker.prepare();
  assert.equal(picker.state.preparing, true);
  picker.toggle(second);
  assert.equal(oldSignal?.aborted, true);
  assert.equal(picker.state.preparing, false);
  pending.resolve(stale);

  assert.equal(await preparing, null);
  assert.deepEqual(picker.state.selected, [first]);
  assert.equal(picker.state.error, null);
});

test('paginates without adding the same model twice or disturbing pinned selections', async () => {
  const cursors: (string | null)[] = [];
  const picker = createProjectOverlayPickerController({ read: async (scope, { cursor }) => {
    cursors.push(cursor);
    return cursor === null ? page(scope.projectId, [first], 'next') : page(scope.projectId, [{ ...first }, second]);
  } });
  await picker.open(workspace);
  picker.toggle(first);
  await picker.loadMore();
  await picker.loadMore();
  assert.deepEqual(cursors, [null, 'next']);
  assert.deepEqual(picker.state.items, [first, second]);
  assert.deepEqual(picker.state.selected, [first]);
  assert.equal(picker.state.nextCursor, null);
});

test('requires a refreshed selection when a later page revises a previously pinned READY model', async () => {
  const replacement = member(11, '51', 'c');
  let firstPage = true;
  const picker = createProjectOverlayPickerController({
    read: async () => {
      if (!firstPage) return page(844, [replacement]);
      firstPage = false;
      return page(844, [first, second], 'next');
    },
  });
  await picker.open(workspace);
  picker.toggle(first);
  picker.toggle(second);
  await picker.loadMore();
  assert.deepEqual(picker.state.selected, []);
  assert.deepEqual(picker.state.items, []);
  assert.equal(picker.state.nextCursor, null);
  assert.match(picker.state.error ?? '', /请刷新列表/);
  assert.equal(await picker.prepare(), null);

  await picker.open(workspace);
  picker.toggle(first);
  assert.deepEqual(picker.state.selected, []);
  picker.toggle(replacement);
  assert.deepEqual(picker.state.selected, [replacement]);
});

test('rejects a cycling pagination cursor and clears the incomplete result', async () => {
  const calls: (string | null)[] = [];
  const picker = createProjectOverlayPickerController({ read: async (_, { cursor }) => {
    calls.push(cursor);
    if (cursor === null) return page(844, [first], 'a');
    if (cursor === 'a') return page(844, [second], 'b');
    return page(844, [member(30)], 'a');
  } });
  await picker.open(workspace);
  await picker.loadMore();
  picker.toggle(first);
  await picker.loadMore();
  await picker.loadMore();
  assert.deepEqual(calls, [null, 'a', 'b']);
  assert.equal(picker.state.nextCursor, null);
  assert.deepEqual(picker.state.items, []);
  assert.deepEqual(picker.state.selected, []);
  assert.match(picker.state.error ?? '', /请刷新列表/);
});

test('stops paginating if an advancing cursor has no new model', async () => {
  const picker = createProjectOverlayPickerController({ read: async (_, { cursor }) => cursor === null
    ? page(844, [first], 'next') : page(844, [first], 'another-cursor') });
  await picker.open(workspace);
  await picker.loadMore();
  assert.equal(picker.state.nextCursor, null);
  assert.match(picker.state.error ?? '', /请刷新列表/);
});

test('discards pins after reported READY drift during preparation, without reflecting the server error', async () => {
  const picker = createProjectOverlayPickerController({
    read: async () => page(844, [first, second]),
    createBootstrap: async () => { throw new ApiError('OVERLAY_SOURCE_CHANGED', 'private raw service response'); },
  });
  await picker.open(workspace);
  picker.toggle(first);
  picker.toggle(second);
  assert.equal(await picker.prepare(), null);
  assert.deepEqual(picker.state.selected, []);
  assert.deepEqual(picker.state.items, []);
  assert.equal(picker.state.preparing, false);
  assert.match(picker.state.error ?? '', /请刷新列表/);
  assert.doesNotMatch(picker.state.error ?? '', /private raw service response/);
});

test('accepts only current list pins and at most twelve selected models', async () => {
  const rows = Array.from({ length: 13 }, (_, index) => member(index + 20));
  const picker = createProjectOverlayPickerController({ read: async () => page(844, rows) });
  await picker.open(workspace);
  picker.toggle(member(20, '52'));
  picker.toggle(member(100));
  assert.deepEqual(picker.state.selected, []);
  for (const row of rows) picker.toggle(row);
  assert.deepEqual(picker.state.selected, rows.slice(0, 12));
  picker.toggle(rows[0]!);
  picker.toggle(rows[12]!);
  assert.deepEqual(picker.state.selected, rows.slice(1));
  assert.deepEqual(picker.state.reference, rows[1]);
});

test('does not return a bootstrap for a different project', async () => {
  const other = await createProjectOverlayBootstrap({ projectId: 845 }, { members: [first, second], reference: first }, { authorize });
  const picker = createProjectOverlayPickerController({
    read: async () => page(844, [first, second]), createBootstrap: async () => other,
  });
  await picker.open(workspace);
  picker.toggle(first);
  picker.toggle(second);
  assert.equal(await picker.prepare(), null);
  assert.match(picker.state.error ?? '', /请刷新列表/);
});
