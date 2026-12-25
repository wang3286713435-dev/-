import assert from 'node:assert/strict';
import test from 'node:test';

import {
  consumePublicPreviewToken,
  parseEmployeeViewerFragment,
  parseOpaqueRouteId,
  parsePublicPreviewLaunch,
  parsePublicPreviewToken
} from './bim-viewer-v105';

test('employee viewer fragment keeps the mobile session scoped to one project and version', () => {
  assert.deepEqual(
    parseEmployeeViewerFragment(
      '#projectId=503&sessionHandle=session-opaque&modelId=model-75&revisionId=rev-65537'
    ),
    {
      projectId: '503',
      sessionHandle: 'session-opaque',
      modelId: 'model-75',
      revisionId: 'rev-65537'
    }
  );
});

test('employee viewer fragment closes on missing or malformed required context', () => {
  assert.equal(parseEmployeeViewerFragment('#projectId=503&modelId=75'), null);
  assert.equal(
    parseEmployeeViewerFragment('#projectId=503&sessionHandle=x&modelId=../75&revisionId=1'),
    null
  );
});

test('collaboration viewer route accepts opaque model and revision identities', () => {
  assert.equal(
    parseOpaqueRouteId('bmm_740cc6f4760b44d1eca1ae9044c284ce40f81ddb775a249638dce78fc6f31313'),
    'bmm_740cc6f4760b44d1eca1ae9044c284ce40f81ddb775a249638dce78fc6f31313'
  );
  assert.equal(parseOpaqueRouteId(['bmr_revision-1']), 'bmr_revision-1');
  assert.throws(() => parseOpaqueRouteId('../revision'), /模型查看地址无效/);
});

test('public preview accepts only one raw token without query-style ambiguity', () => {
  assert.equal(parsePublicPreviewToken('#public-share-token'), 'public-share-token');
  assert.equal(parsePublicPreviewToken('#token=public-share-token'), null);
  assert.equal(parsePublicPreviewToken('#one&two'), null);
});

test('public preview accepts URL-safe Base64 shareToken and handoffToken starting with underscore or dash', () => {
  assert.deepEqual(
    parsePublicPreviewLaunch('#bCDI9JaQcF8mhCZVB2yNZrqp5YjseCtYpYCjULuAMYs&handoff=_GRQXfHKE3ZDMLpWZtudIv2cJfKjf_FMB7qwE9n8TkQ'),
    {
      shareToken: 'bCDI9JaQcF8mhCZVB2yNZrqp5YjseCtYpYCjULuAMYs',
      handoffToken: '_GRQXfHKE3ZDMLpWZtudIv2cJfKjf_FMB7qwE9n8TkQ'
    }
  );
  assert.deepEqual(
    parsePublicPreviewLaunch('#-shareToken123&handoff=-handoff456'),
    {
      shareToken: '-shareToken123',
      handoffToken: '-handoff456'
    }
  );
  assert.equal(parsePublicPreviewToken('#_shareToken123'), '_shareToken123');
  assert.equal(parsePublicPreviewLaunch('#../evil'), null);
});

test('public token is removed from the address before any model resource is read', () => {
  const replaced: string[] = [];
  const token = consumePublicPreviewToken(
    {
      hash: '#public-share-token',
      pathname: '/public/model-preview',
      search: '?campaign=preview'
    },
    { replaceState: (_data, _unused, url) => replaced.push(String(url)) }
  );
  assert.equal(token, 'public-share-token');
  assert.deepEqual(replaced, ['/public/model-preview?campaign=preview']);
});
