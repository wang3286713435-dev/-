import assert from 'node:assert/strict';
import test from 'node:test';
import { createIfcActivityFeed, createIfcOutcomeTracker } from './ifc-activity-feed';

test('switching workspaces clears data and a late previous response cannot restore it', async () => {
  type Scope = { projectId: number };
  let releaseOld!: (value: string) => void;
  const signals: AbortSignal[] = [];
  const feed = createIfcActivityFeed<Scope, string>((workspace, signal) => {
    signals.push(signal);
    return workspace.projectId === 844
      ? new Promise((resolve) => { releaseOld = resolve; })
      : Promise.resolve('C塔');
  }, () => {});
  feed.setScope({ projectId: 844 });
  const old = feed.refresh();
  feed.setScope({ projectId: 842 });
  assert.equal(signals[0].aborted, true);
  assert.equal(feed.state.data, null);
  await feed.refresh();
  releaseOld('福城南');
  await old;
  assert.equal(feed.state.data, 'C塔');
  feed.setScope(null);
  assert.equal(feed.state.data, null);
});

test('coalesces polls and replaces an older response on explicit queue invalidation', async () => {
  const replies: Array<(value: string) => void> = [];
  const signals: AbortSignal[] = [];
  const feed = createIfcActivityFeed<number, string>((_, signal) => {
    signals.push(signal);
    return new Promise((resolve) => { replies.push(resolve); });
  }, () => {});
  feed.setScope(844);
  const first = feed.refresh();
  await feed.refresh();
  assert.equal(signals.length, 1);
  const invalidated = feed.refresh(true);
  assert.equal(signals[0].aborted, true);
  replies[1]('new');
  await invalidated;
  replies[0]('stale');
  await first;
  assert.equal(feed.state.data, 'new');
});

test('a hung request expires even if it ignores abort and the next poll can recover', async () => {
  const calls: AbortSignal[] = [];
  const feed = createIfcActivityFeed<number, string>((_, signal) => {
    calls.push(signal);
    return calls.length === 1 ? new Promise(() => {}) : Promise.resolve('recovered');
  }, () => {}, 8);
  feed.setScope(844);
  await feed.refresh();
  assert.equal(calls[0].aborted, true);
  assert.equal(feed.state.loading, false);
  assert.equal(feed.state.unavailable, true);
  await feed.refresh();
  assert.equal(feed.state.data, 'recovered');
});

test('results that finish between pages keep a cue in the same account and project only', () => {
  const tracker = createIfcOutcomeTracker();
  tracker.observe(10, 844, []);
  const ready = { id: 'job1', status: 'READY' };
  assert.deepEqual(tracker.observe(10, 844, [ready]), { changed: [ready], pending: true });
  assert.deepEqual(tracker.observe(10, 844, [ready]), { changed: [], pending: true });
  assert.deepEqual(tracker.observe(10, 842, [ready]), { changed: [], pending: false });
  tracker.acknowledge(10, 844);
  assert.deepEqual(tracker.observe(10, 844, [ready]), { changed: [], pending: false });
  const failed = { id: 'job2', status: 'FAILED' };
  assert.deepEqual(tracker.observe(10, 844, [ready, failed]), { changed: [failed], pending: true });
  assert.deepEqual(tracker.observe(11, 844, [ready, failed]), { changed: [], pending: false });
});
