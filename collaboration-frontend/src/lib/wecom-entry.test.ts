import assert from 'node:assert/strict';
import test from 'node:test';

import {
  beginWeComAuthorization,
  handleWeComEntry,
  prepareWeComEntry,
  submitWeComStartForm,
  weComEntryErrorMessage
} from './wecom-entry';

test('prepareWeComEntry consumes a valid invitation only from the fragment and clears the visible URL', () => {
  const invitationToken = 'A'.repeat(43);
  const prepared = prepareWeComEntry({
    pathname: '/wecom-entry',
    search: '',
    hash: `#invitationToken=${invitationToken}`
  });

  assert.deepEqual(prepared, {
    mode: 'invitation',
    invitationToken,
    clearedUrl: '/wecom-entry'
  });
});

test('prepareWeComEntry does not accept an invitation token from the query string', () => {
  assert.deepEqual(
    prepareWeComEntry({
      pathname: '/wecom-entry',
      search: `?invitationToken=${'A'.repeat(43)}`,
      hash: ''
    }),
    {
      mode: 'invalid',
      reason: 'MISSING_CONTEXT',
      clearedUrl: '/wecom-entry'
    }
  );
});

test('prepareWeComEntry accepts a positive project and READY-model hint for a real employee', () => {
  assert.deepEqual(
    prepareWeComEntry({
      pathname: '/wecom-entry',
      search: '?projectId=503&jobId=908',
      hash: ''
    }),
    {
      mode: 'employee',
      projectId: 503,
      jobId: 908,
      clearedUrl: '/wecom-entry'
    }
  );
});

test('prepareWeComEntry gives a fragment invitation priority without mixing employee query hints', () => {
  const invitationToken = 'B'.repeat(43);
  assert.deepEqual(
    prepareWeComEntry({
      pathname: '/wecom-entry',
      search: '?projectId=503&jobId=908',
      hash: `#invitationToken=${invitationToken}`
    }),
    {
      mode: 'invitation',
      invitationToken,
      clearedUrl: '/wecom-entry'
    }
  );
});

test('prepareWeComEntry fails closed for a malformed or ambiguous invitation fragment', () => {
  assert.deepEqual(
    prepareWeComEntry({
      pathname: '/wecom-entry',
      search: '',
      hash: '#invitationToken=not-a-real-token&invitationToken=also-invalid'
    }),
    {
      mode: 'invalid',
      reason: 'INVALID_INVITATION',
      clearedUrl: '/wecom-entry'
    }
  );
});

test('prepareWeComEntry fails closed for invalid employee project or model hints', () => {
  assert.deepEqual(
    prepareWeComEntry({
      pathname: '/wecom-entry',
      search: '?projectId=503&jobId=not-a-number',
      hash: ''
    }),
    {
      mode: 'invalid',
      reason: 'INVALID_EMPLOYEE_CONTEXT',
      clearedUrl: '/wecom-entry'
    }
  );
});

test('beginWeComAuthorization posts only the invitation to the fixed same-origin start endpoint', () => {
  const submissions: unknown[] = [];
  beginWeComAuthorization(
    {
      mode: 'invitation',
      invitationToken: 'C'.repeat(43),
      clearedUrl: '/wecom-entry'
    },
    (submission) => submissions.push(structuredClone(submission))
  );

  assert.deepEqual(submissions, [{
    action: '/api/collaboration/auth/wecom/start',
    method: 'post',
    fields: [{ name: 'invitationToken', value: 'C'.repeat(43) }]
  }]);
});

test('beginWeComAuthorization fixes BIM and sends only positive employee project/model hints', () => {
  const submissions: unknown[] = [];
  beginWeComAuthorization(
    {
      mode: 'employee',
      projectId: 503,
      jobId: 908,
      clearedUrl: '/wecom-entry'
    },
    (submission) => submissions.push(structuredClone(submission))
  );

  assert.deepEqual(submissions, [{
    action: '/api/collaboration/auth/wecom/start',
    method: 'post',
    fields: [
      { name: 'projectId', value: '503' },
      { name: 'target', value: 'BIM' },
      { name: 'jobId', value: '908' }
    ]
  }]);
});

test('handleWeComEntry clears the fragment before starting browser authorization', () => {
  const events: string[] = [];
  const outcome = handleWeComEntry(
    {
      pathname: '/wecom-entry',
      search: '',
      hash: `#invitationToken=${'D'.repeat(43)}`
    },
    {
      replaceHistory: (url) => events.push(`history:${url}`),
      submitForm: (submission) => events.push(
        `form:${submission.fields[0]?.name}=${submission.fields[0]?.value}`
      )
    }
  );

  assert.equal(outcome.status, 'redirecting');
  assert.deepEqual(events, [
    'history:/wecom-entry',
    `form:invitationToken=${'D'.repeat(43)}`
  ]);
});

test('handleWeComEntry reports a Chinese-displayable failure when browser navigation cannot start', () => {
  const outcome = handleWeComEntry(
    {
      pathname: '/wecom-entry',
      search: '?projectId=503&jobId=908',
      hash: ''
    },
    {
      replaceHistory: () => undefined,
      submitForm: () => {
        throw new Error('blocked');
      }
    }
  );

  assert.deepEqual(outcome, { status: 'error', reason: 'NAVIGATION_FAILED' });
});

test('a refresh after URL clearing retains no invitation and cannot start authorization again', () => {
  const navigations: string[] = [];
  const outcome = handleWeComEntry(
    { pathname: '/wecom-entry', search: '', hash: '' },
    {
      replaceHistory: () => undefined,
      submitForm: (submission) => navigations.push(submission.action)
    }
  );

  assert.deepEqual(outcome, { status: 'error', reason: 'MISSING_CONTEXT' });
  assert.deepEqual(navigations, []);
});

test('weComEntryErrorMessage explains every fail-closed reason in plain Chinese', () => {
  assert.equal(
    weComEntryErrorMessage('MISSING_CONTEXT'),
    '未找到有效的企业微信项目入口，请从项目管理平台或项目负责人分享的入口重新打开。'
  );
  assert.equal(
    weComEntryErrorMessage('INVALID_INVITATION'),
    '项目邀请格式无效，请联系项目负责人重新发送邀请。'
  );
  assert.equal(
    weComEntryErrorMessage('INVALID_EMPLOYEE_CONTEXT'),
    '项目或模型入口信息不完整，请从项目管理平台重新点击“进入协同”。'
  );
  assert.equal(
    weComEntryErrorMessage('NAVIGATION_FAILED'),
    '暂时无法打开企业微信身份验证，请检查网络后重新打开原入口。'
  );
});

test('submitWeComStartForm uses a one-shot urlencoded POST form and wipes its DOM fields', () => {
  const inputs: Array<{ type: string; name: string; value: string }> = [];
  const submitted: Array<Array<{ name: string; value: string }>> = [];
  let appended = false;
  let removed = false;
  const form = {
    method: '',
    action: '',
    enctype: '',
    hidden: false,
    appendChild(input: { type: string; name: string; value: string }) {
      inputs.push(input);
    },
    submit() {
      submitted.push(inputs.map(({ name, value }) => ({ name, value })));
    },
    replaceChildren() {},
    remove() {
      removed = true;
    }
  };
  const fakeDocument = {
    body: {
      appendChild(node: unknown) {
        appended = node === form;
      }
    },
    createElement(tag: string) {
      if (tag === 'form') return form;
      if (tag === 'input') return { type: '', name: '', value: '' };
      throw new Error(`unexpected element: ${tag}`);
    }
  };

  submitWeComStartForm({
    action: '/api/collaboration/auth/wecom/start',
    method: 'post',
    fields: [{ name: 'invitationToken', value: 'E'.repeat(43) }]
  }, fakeDocument as unknown as Document);

  assert.equal(form.method, 'post');
  assert.equal(form.action, '/api/collaboration/auth/wecom/start');
  assert.equal(form.enctype, 'application/x-www-form-urlencoded');
  assert.equal(form.hidden, true);
  assert.equal(appended, true);
  assert.deepEqual(submitted, [[{ name: 'invitationToken', value: 'E'.repeat(43) }]]);
  assert.deepEqual(inputs.map((input) => input.value), ['']);
  assert.equal(removed, true);
});

test('beginWeComAuthorization clears invitation references immediately after form submission', () => {
  const entry = {
    mode: 'invitation' as const,
    invitationToken: 'F'.repeat(43),
    clearedUrl: '/wecom-entry'
  };
  let submittedToken = '';
  let retainedSubmission: Parameters<typeof submitWeComStartForm>[0] | undefined;

  beginWeComAuthorization(entry, (submission) => {
    submittedToken = submission.fields[0]?.value ?? '';
    retainedSubmission = submission;
  });

  assert.equal(submittedToken, 'F'.repeat(43));
  assert.equal(entry.invitationToken, '');
  assert.equal(retainedSubmission?.fields[0]?.value, '');
});

test('handleWeComEntry clears copied URL secrets after history replacement', () => {
  const location = {
    pathname: '/wecom-entry',
    search: '?projectId=503&jobId=908',
    hash: `#invitationToken=${'G'.repeat(43)}`
  };

  handleWeComEntry(location, {
    replaceHistory: () => undefined,
    submitForm: () => undefined
  });

  assert.equal(location.search, '');
  assert.equal(location.hash, '');
});
