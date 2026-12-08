import assert from 'node:assert/strict';
import test from 'node:test';

import {
  advanceCollaborationAuthEpoch,
  getCollaborationAuthEpoch,
  subscribeCollaborationAuthEpoch
} from './collaboration-auth-epoch';

test('local auth generations are monotonic and subscriptions can be released', () => {
  const previous = getCollaborationAuthEpoch();
  let observed = 0;
  const unsubscribe = subscribeCollaborationAuthEpoch(() => { observed += 1; });
  assert.equal(advanceCollaborationAuthEpoch(), previous + 1);
  assert.equal(observed, 1);
  unsubscribe();
  assert.equal(advanceCollaborationAuthEpoch(), previous + 2);
  assert.equal(observed, 1);
});

test('one failing observer cannot prevent other old owners from being invalidated', () => {
  let observed = false;
  const first = subscribeCollaborationAuthEpoch(() => { throw new Error('observer failed'); });
  const second = subscribeCollaborationAuthEpoch(() => { observed = true; });
  assert.doesNotThrow(() => advanceCollaborationAuthEpoch());
  assert.equal(observed, true);
  first();
  second();
});
