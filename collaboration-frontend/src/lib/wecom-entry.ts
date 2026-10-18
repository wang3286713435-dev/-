export type WeComEntryLocation = {
  pathname: string;
  search: string;
  hash: string;
};

export type PreparedWeComEntry =
  | {
      mode: 'invitation';
      invitationToken: string;
      clearedUrl: string;
    }
  | {
      mode: 'employee';
      projectId: number;
      jobId: number;
      clearedUrl: string;
    }
  | {
      mode: 'invalid';
      reason: 'MISSING_CONTEXT' | 'INVALID_INVITATION' | 'INVALID_EMPLOYEE_CONTEXT';
      clearedUrl: string;
    };

export type WeComEntryErrorReason =
  | 'MISSING_CONTEXT'
  | 'INVALID_INVITATION'
  | 'INVALID_EMPLOYEE_CONTEXT'
  | 'NAVIGATION_FAILED';

export function prepareWeComEntry(location: WeComEntryLocation): PreparedWeComEntry {
  const clearedUrl = location.pathname;
  const fragment = new URLSearchParams(location.hash.startsWith('#') ? location.hash.slice(1) : '');
  const invitationTokens = fragment.getAll('invitationToken');
  if (location.hash) {
    const invitationToken = invitationTokens[0] ?? '';
    if (
      invitationTokens.length !== 1
      || [...fragment.keys()].some((key) => key !== 'invitationToken')
      || !/^[A-Za-z0-9_-]{43}$/.test(invitationToken)
    ) {
      return {
        mode: 'invalid',
        reason: 'INVALID_INVITATION',
        clearedUrl
      };
    }
    return {
      mode: 'invitation',
      invitationToken,
      clearedUrl
    };
  }

  {
    const query = new URLSearchParams(location.search);
    const rawProjectIds = query.getAll('projectId');
    const rawJobIds = query.getAll('jobId');
    const rawProjectId = rawProjectIds[0] ?? '';
    const rawJobId = rawJobIds[0] ?? '';
    const projectId = Number(rawProjectId);
    const jobId = Number(rawJobId);
    if (
      rawProjectIds.length === 1
      && rawJobIds.length === 1
      && /^[1-9]\d*$/.test(rawProjectId)
      && /^[1-9]\d*$/.test(rawJobId)
      && Number.isSafeInteger(projectId)
      && Number.isSafeInteger(jobId)
    ) {
      return {
        mode: 'employee',
        projectId,
        jobId,
        clearedUrl
      };
    }
    return {
      mode: 'invalid',
      reason: rawProjectIds.length || rawJobIds.length
        ? 'INVALID_EMPLOYEE_CONTEXT'
        : 'MISSING_CONTEXT',
      clearedUrl
    };
  }
}

export function beginWeComAuthorization(
  entry: PreparedWeComEntry,
  submitForm: (submission: WeComStartFormSubmission) => void
): void {
  if (entry.mode === 'invalid') return;
  const fields: WeComStartFormSubmission['fields'] = entry.mode === 'invitation'
    ? [{ name: 'invitationToken', value: entry.invitationToken }]
    : [
        { name: 'projectId', value: String(entry.projectId) },
        { name: 'target', value: 'BIM' },
        { name: 'jobId', value: String(entry.jobId) }
      ];
  const submission: WeComStartFormSubmission = {
    action: '/api/collaboration/auth/wecom/start',
    method: 'post',
    fields
  };
  try {
    submitForm(submission);
  } finally {
    for (const field of submission.fields) field.value = '';
    if (entry.mode === 'invitation') entry.invitationToken = '';
  }
}

export type WeComStartFormSubmission = {
  action: '/api/collaboration/auth/wecom/start';
  method: 'post';
  fields: Array<{
    name: 'invitationToken' | 'projectId' | 'target' | 'jobId';
    value: string;
  }>;
};

export function submitWeComStartForm(
  submission: WeComStartFormSubmission,
  ownerDocument: Document = document
): void {
  if (!isTrustedWeComSubmission(submission)) {
    throw new Error('企业微信身份表单不符合安全约定');
  }

  const form = ownerDocument.createElement('form');
  const inputs: HTMLInputElement[] = [];
  form.method = 'post';
  form.action = '/api/collaboration/auth/wecom/start';
  form.enctype = 'application/x-www-form-urlencoded';
  form.acceptCharset = 'UTF-8';
  form.hidden = true;

  for (const field of submission.fields) {
    const input = ownerDocument.createElement('input');
    input.type = 'hidden';
    input.name = field.name;
    input.value = field.value;
    inputs.push(input);
    form.appendChild(input);
  }

  ownerDocument.body.appendChild(form);
  try {
    form.submit();
  } finally {
    for (const input of inputs) input.value = '';
    form.replaceChildren();
    form.remove();
  }
}

function isTrustedWeComSubmission(submission: WeComStartFormSubmission): boolean {
  if (
    submission.action !== '/api/collaboration/auth/wecom/start'
    || submission.method !== 'post'
  ) return false;

  if (submission.fields.length === 1) {
    const [invitation] = submission.fields;
    return invitation?.name === 'invitationToken'
      && /^[A-Za-z0-9_-]{43}$/.test(invitation.value);
  }

  if (submission.fields.length !== 3) return false;
  const [project, target, job] = submission.fields;
  return project?.name === 'projectId'
    && /^[1-9]\d*$/.test(project.value)
    && Number.isSafeInteger(Number(project.value))
    && target?.name === 'target'
    && target.value === 'BIM'
    && job?.name === 'jobId'
    && /^[1-9]\d*$/.test(job.value)
    && Number.isSafeInteger(Number(job.value));
}

export type WeComEntryOutcome =
  | { status: 'redirecting' }
  | {
      status: 'error';
      reason: WeComEntryErrorReason;
    };

export function handleWeComEntry(
  location: WeComEntryLocation,
  navigation: {
    replaceHistory: (url: string) => void;
    submitForm: (submission: WeComStartFormSubmission) => void;
  }
): WeComEntryOutcome {
  const entry = prepareWeComEntry(location);
  navigation.replaceHistory(entry.clearedUrl);
  location.search = '';
  location.hash = '';
  if (entry.mode === 'invalid') {
    return { status: 'error', reason: entry.reason };
  }
  try {
    beginWeComAuthorization(entry, navigation.submitForm);
    return { status: 'redirecting' };
  } catch {
    return { status: 'error', reason: 'NAVIGATION_FAILED' };
  }
}

export function weComEntryErrorMessage(reason: WeComEntryErrorReason): string {
  const messages: Record<WeComEntryErrorReason, string> = {
    MISSING_CONTEXT: '未找到有效的企业微信项目入口，请从项目管理平台或项目负责人分享的入口重新打开。',
    INVALID_INVITATION: '项目邀请格式无效，请联系项目负责人重新发送邀请。',
    INVALID_EMPLOYEE_CONTEXT: '项目或模型入口信息不完整，请从项目管理平台重新点击“进入协同”。',
    NAVIGATION_FAILED: '暂时无法打开企业微信身份验证，请检查网络后重新打开原入口。'
  };
  return messages[reason];
}
