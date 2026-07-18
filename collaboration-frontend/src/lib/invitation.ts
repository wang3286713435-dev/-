import { ApiError } from './api';

export function canInviteExternalVisitor(
  projectId: number,
  roleCode: string | undefined,
  jobId: number | null | undefined
): boolean {
  return (
    Number.isSafeInteger(projectId) &&
    projectId > 0 &&
    roleCode === 'PROJECT_ADMIN' &&
    Number.isSafeInteger(jobId) &&
    Number(jobId) > 0
  );
}

export function normalizeInviteePhone(value: string): string | null {
  const normalized = value.trim().replace(/[\s-]/g, '');
  return /^1[3-9]\d{9}$/.test(normalized) ? normalized : null;
}

export type InvitationPlaintext = {
  invitationToken: string;
  expiresAt: string;
  entryPath: string;
};

export type InvitationDisplay = Pick<InvitationPlaintext, 'expiresAt' | 'entryPath'>;

export class EphemeralInvitationDisclosure {
  #invitationToken: string | null = null;
  #expiresAt: string | null = null;
  #entryPath: string | null = null;

  reveal(value: InvitationPlaintext): void {
    this.clear();
    if (
      !value ||
      typeof value.invitationToken !== 'string' ||
      typeof value.expiresAt !== 'string' ||
      typeof value.entryPath !== 'string'
    ) {
      throw new Error('邀请入口无效，已阻止显示。');
    }
    const path = readInvitationEntryPath(value.entryPath, value.invitationToken);
    const expiresAtMs = Date.parse(value.expiresAt);
    if (
      !/^[A-Za-z0-9][A-Za-z0-9_-]{11,255}$/.test(value.invitationToken) ||
      !Number.isFinite(expiresAtMs) ||
      expiresAtMs <= Date.now() ||
      !path
    ) {
      throw new Error('邀请入口无效，已阻止显示。');
    }
    this.#invitationToken = value.invitationToken;
    this.#expiresAt = value.expiresAt;
    this.#entryPath = path;
  }

  display(): InvitationDisplay | null {
    if (!this.#expiresAt || !this.#entryPath || !this.#invitationToken) return null;
    return { expiresAt: this.#expiresAt, entryPath: this.#entryPath };
  }

  copyText(): string | null {
    return this.hasPlaintext() ? this.#entryPath : null;
  }

  hasPlaintext(): boolean {
    return Boolean(this.#invitationToken && this.#expiresAt && this.#entryPath);
  }

  clear(): void {
    this.#invitationToken = null;
    this.#expiresAt = null;
    this.#entryPath = null;
  }
}

function readInvitationEntryPath(entryPath: string, invitationToken: string): string | null {
  if (!entryPath.startsWith('pages/viewer/index?')) return null;
  try {
    const parsed = new URL(`/${entryPath}`, 'https://miniapp.invalid');
    const queryKeys = [...parsed.searchParams.keys()];
    if (
      parsed.origin !== 'https://miniapp.invalid' ||
      parsed.pathname !== '/pages/viewer/index' ||
      parsed.hash ||
      queryKeys.length !== 1 ||
      queryKeys[0] !== 'invitationToken' ||
      parsed.searchParams.get('invitationToken') !== invitationToken
    ) {
      return null;
    }
    return `${parsed.pathname.slice(1)}${parsed.search}`;
  } catch {
    return null;
  }
}

export function friendlyInvitationError(error: unknown): string {
  if (error instanceof ApiError) {
    if (/PROJECT_ADMIN_REQUIRED|FORBIDDEN/.test(error.code)) {
      return '只有当前项目负责人可以邀请外部访客。';
    }
    if (/INVITEE_NOT_PROJECT_MEMBER/.test(error.code)) {
      return '该手机号对应的用户尚未加入当前项目，请先在项目团队中添加。';
    }
    if (/INVITEE_NOT_FOUND/.test(error.code)) {
      return '未找到该手机号对应的平台用户，请先创建公司账号。';
    }
    if (
      /(?:IDENTITY|PROVIDER).*NOT_CONFIGURED|CORE_AUTH_UNAUTHORIZED|HTTP_(?:401|404|501|502|503|504)/.test(error.code)
    ) {
      return '微信身份服务待配置，当前未生成邀请。';
    }
    return error.message || '邀请生成失败，请稍后重试。';
  }
  if (error instanceof TypeError) {
    return '网络连接失败，当前未生成邀请。';
  }
  return error instanceof Error ? error.message : '邀请生成失败，请稍后重试。';
}
