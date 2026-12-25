export interface PublicReviewAccountState {
  status: 'unknown' | 'checking' | 'guest' | 'authenticated' | 'unavailable';
  projectId: string;
  projectAccess: 'unknown' | 'allowed' | 'denied';
  profile?: {
    username: string;
    displayName?: string;
  };
}

export interface PublicShareReviewHandle {
  projectId: string;
  account: {
    getState: () => PublicReviewAccountState;
    subscribe: (listener: (state: PublicReviewAccountState) => void) => () => void;
    check: (options?: { signal?: AbortSignal }) => Promise<PublicReviewAccountState>;
    open: (options?: { signal?: AbortSignal }) => Promise<void>;
  };
  store: {
    authorize: (binding: unknown, options?: { signal?: AbortSignal }) => Promise<unknown>;
    load: (
      binding: unknown,
      options?: { signal?: AbortSignal; includeDeleted?: boolean; offset?: number; limit?: number }
    ) => Promise<{ authorization: unknown; records: readonly unknown[] }>;
    list: (
      binding: unknown,
      options?: { signal?: AbortSignal; includeDeleted?: boolean; offset?: number; limit?: number }
    ) => Promise<readonly unknown[]>;
    get: (id: string, binding: unknown, options?: { signal?: AbortSignal }) => Promise<unknown>;
    create: (input: unknown, options?: { signal?: AbortSignal; idempotencyKey?: string }) => Promise<unknown>;
    delete: (id: string, options?: { signal?: AbortSignal; expectedVersion?: number }) => Promise<unknown>;
  };
  saveOverlayAlignment: (
    memberKey: string,
    payload: {
      dx: number;
      dy: number;
      dz: number;
      yawDeg: number;
      pivot?: number[];
      method?: string;
      resetToAuto?: boolean;
    },
    options?: { signal?: AbortSignal }
  ) => Promise<unknown>;
  dispose: () => void;
}

type ReviewApiEnvelope<T> = {
  code?: string;
  message?: string;
  data?: T;
};

type ReviewUserPayload = {
  username: string;
  displayName?: string;
  accountSource?: string;
};

type ReviewSessionPayload = {
  projectId?: string;
  user?: ReviewUserPayload | null;
};

const GUEST_DISMISS_STORAGE_KEY = 'zhuoyu.publicViewer.guestDismissed.v1';

function readGuestDismissed(win: Window | null, projectId: string): boolean {
  try {
    return win?.sessionStorage?.getItem(`${GUEST_DISMISS_STORAGE_KEY}:${projectId}`) === '1';
  } catch {
    return false;
  }
}

function writeGuestDismissed(win: Window | null, projectId: string): void {
  try {
    win?.sessionStorage?.setItem(`${GUEST_DISMISS_STORAGE_KEY}:${projectId}`, '1');
  } catch {
    // Ignore restricted storage contexts.
  }
}

export function createPublicShareReview(
  doc: Document,
  options: {
    projectId: string;
    baseUrl?: string;
    fetchImpl?: typeof fetch;
    autoPromptGuest?: boolean;
    allowVisitorViewpoints?: boolean;
    handoffToken?: string;
    previewSessionToken?: string;
  }
): PublicShareReviewHandle {
  const projectId = String(options.projectId || '').trim();
  const base = (options.baseUrl ?? '/api/public/bim-lw/model-preview/session/review').replace(/\/$/, '');
  const overlaySessionBase = base.replace(/\/review$/, '');
  const fetchImpl = options.fetchImpl ?? globalThis.fetch;
  const autoPromptGuest = options.autoPromptGuest === true;
  const allowVisitorViewpoints = options.allowVisitorViewpoints === true;
  const previewSessionToken = options.previewSessionToken?.trim() || null;
  let pendingHandoffToken = options.handoffToken?.trim() || null;
  const win = doc.defaultView;

  const dialog = doc.querySelector<HTMLDialogElement>('#team-account-dialog');
  const loginForm = dialog?.querySelector<HTMLFormElement>('[data-login-form]') ?? null;
  const loginHint = dialog?.querySelector<HTMLElement>('[data-login-hint]') ?? null;
  const closeBtn = dialog?.querySelector<HTMLButtonElement>('[data-close]') ?? null;
  const guestBtn = dialog?.querySelector<HTMLButtonElement>('[data-guest-continue]') ?? null;
  const identityBox = dialog?.querySelector<HTMLElement>('[data-identity-box]') ?? null;
  const identityAvatar = dialog?.querySelector<HTMLElement>('[data-identity-avatar]') ?? null;
  const identityName = dialog?.querySelector<HTMLElement>('[data-identity-name]') ?? null;
  const identityUsername = dialog?.querySelector<HTMLElement>('[data-identity-username]') ?? null;
  const logoutBtn = dialog?.querySelector<HTMLButtonElement>('[data-logout]') ?? null;
  const notice = dialog?.querySelector<HTMLElement>('[data-notice]') ?? null;
  const submitBtn = loginForm?.querySelector<HTMLButtonElement>('button[type="submit"]') ?? null;

  const listeners = new Set<(state: PublicReviewAccountState) => void>();
  const cleanups: Array<() => void> = [];
  let state: PublicReviewAccountState = { status: 'unknown', projectId, projectAccess: 'unknown' };
  let generation = 0;
  let promptedOnce = false;
  let disposed = false;

  function emit(next: PublicReviewAccountState): void {
    state = next;
    doc.documentElement.dataset.publicReviewMode = next.status;
    for (const listener of listeners) {
      try {
        listener(state);
      } catch {
        // Keep other listeners running.
      }
    }
  }

  function setUser(user: ReviewUserPayload | null): void {
    const loggedIn = Boolean(user && typeof user.username === 'string' && user.username.trim());
    const next: PublicReviewAccountState = loggedIn && user
      ? {
          status: 'authenticated',
          projectId,
          projectAccess: 'allowed',
          profile: {
            username: user.username.trim(),
            ...(user.displayName?.trim() ? { displayName: user.displayName.trim() } : {})
          }
        }
      : {
          status: 'guest',
          projectId,
          projectAccess: allowVisitorViewpoints ? 'allowed' : 'unknown'
        };
    if (loginForm) loginForm.hidden = loggedIn;
    if (loginHint) loginHint.hidden = loggedIn;
    if (identityBox) identityBox.hidden = !loggedIn;
    if (logoutBtn) logoutBtn.hidden = !loggedIn;
    if (loggedIn && user) {
      const display = user.displayName?.trim() || user.username.trim();
      if (identityName) identityName.textContent = display;
      if (identityUsername) {
        identityUsername.textContent = display === user.username.trim()
          ? '已登录'
          : `账号：${user.username.trim()}`;
      }
      if (identityAvatar) {
        identityAvatar.textContent = Array.from(display)[0]?.toLocaleUpperCase() || 'U';
      }
    }
    emit(next);
  }

  async function request<T>(
    path: string,
    init: {
      method?: 'GET' | 'POST' | 'DELETE';
      body?: unknown;
      signal?: AbortSignal;
      idempotencyKey?: string;
      expectedVersion?: number;
    } = {}
  ): Promise<T> {
    const method = init.method ?? 'GET';
    const headers: Record<string, string> = { Accept: 'application/json' };
    if (previewSessionToken) {
      headers['X-Bim-Preview-Session'] = previewSessionToken;
    }
    if (init.body !== undefined) {
      headers['Content-Type'] = 'application/json';
    }
    if (init.idempotencyKey) {
      headers['Idempotency-Key'] = init.idempotencyKey;
    }
    if (init.expectedVersion !== undefined) {
      headers['If-Match'] = String(init.expectedVersion);
    }
    const response = await fetchImpl(`${base}${path}`, {
      method,
      credentials: 'same-origin',
      cache: 'no-store',
      headers,
      ...(init.body !== undefined ? { body: JSON.stringify(init.body) } : {}),
      signal: init.signal
    });
    let payload: ReviewApiEnvelope<T> | null = null;
    try {
      payload = (await response.json()) as ReviewApiEnvelope<T>;
    } catch {
      payload = null;
    }
    if (!response.ok) {
      if (response.status === 401 && path !== '/login' && path !== '/session') {
        ++generation;
        setUser(null);
      }
      const fallbackMessage =
        response.status === 401
          ? path === '/login'
            ? '账号或密码错误，请重试'
            : '登录已失效，请重新登录'
          : response.status === 403
            ? '当前账号无权执行该操作'
            : response.status === 429
              ? '请求过于频繁，请稍后再试'
              : `共享视点服务暂不可用（${response.status}）`;
      const error = Object.assign(
        new Error(payload?.message?.trim() || fallbackMessage),
        { status: response.status }
      );
      throw error;
    }
    if (payload && Object.prototype.hasOwnProperty.call(payload, 'data')) {
      return payload.data as T;
    }
    return payload as unknown as T;
  }

  function showDialog(message = ''): void {
    if (!dialog || disposed) return;
    if (notice) {
      notice.textContent = message;
    }
    if (!dialog.open) {
      try {
        dialog.showModal();
      } catch {
        dialog.setAttribute('open', '');
      }
    }
  }

  function closeDialog(): void {
    if (!dialog) return;
    if (dialog.open) {
      dialog.close();
    } else {
      dialog.removeAttribute('open');
    }
  }

  if (closeBtn) {
    const onCloseClick = () => {
      if (state.status === 'guest') {
        writeGuestDismissed(win, projectId);
      }
      closeDialog();
    };
    closeBtn.addEventListener('click', onCloseClick);
    cleanups.push(() => closeBtn.removeEventListener('click', onCloseClick));
  }

  if (guestBtn) {
    const onGuestClick = () => {
      writeGuestDismissed(win, projectId);
      setUser(null);
      closeDialog();
    };
    guestBtn.addEventListener('click', onGuestClick);
    cleanups.push(() => guestBtn.removeEventListener('click', onGuestClick));
  }

  if (loginForm) {
    const onSubmit = async (event: SubmitEvent) => {
      event.preventDefault();
      if (disposed) return;
      const formData = new FormData(loginForm);
      const username = String(formData.get('username') ?? '').trim();
      const password = String(formData.get('password') ?? '');
      if (!username || !password) {
        if (notice) notice.textContent = '请输入账号和密码';
        return;
      }
      if (submitBtn) submitBtn.disabled = true;
      if (notice) notice.textContent = '正在登录…';
      try {
        const result = await request<ReviewSessionPayload>('/login', {
          method: 'POST',
          body: { username, password }
        });
        ++generation;
        setUser(result?.user ?? null);
        loginForm.reset();
        if (notice) notice.textContent = '';
        closeDialog();
      } catch (error) {
        if (notice) {
          notice.textContent = error instanceof Error && error.message
            ? error.message
            : '登录失败，请重试';
        }
      } finally {
        if (submitBtn) submitBtn.disabled = false;
      }
    };
    loginForm.addEventListener('submit', onSubmit);
    cleanups.push(() => loginForm.removeEventListener('submit', onSubmit));
  }

  if (logoutBtn) {
    const onLogout = async () => {
      if (disposed) return;
      logoutBtn.disabled = true;
      if (notice) notice.textContent = '正在退出登录…';
      try {
        await request('/logout', { method: 'POST' });
        ++generation;
        setUser(null);
        if (notice) notice.textContent = '已退出登录';
      } catch (error) {
        if (notice) {
          notice.textContent = error instanceof Error && error.message
            ? error.message
            : '退出登录失败，请重试';
        }
      } finally {
        logoutBtn.disabled = false;
      }
    };
    logoutBtn.addEventListener('click', onLogout);
    cleanups.push(() => logoutBtn.removeEventListener('click', onLogout));
  }

  const account: PublicShareReviewHandle['account'] = {
    getState: () => state,
    subscribe(listener) {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    async check({ signal } = {}) {
      const stamp = ++generation;
      emit({ ...state, status: 'checking' });
      try {
        const handoff = pendingHandoffToken;
        if (handoff) {
          pendingHandoffToken = null;
          try {
            const handoffResult = await request<ReviewSessionPayload>('/handoff', {
              method: 'POST',
              body: { handoffToken: handoff },
              signal
            });
            if (disposed || stamp !== generation) return state;
            if (handoffResult?.user) {
              setUser(handoffResult.user);
              return state;
            }
          } catch (error) {
            if (signal?.aborted) throw error;
            // Fall through to normal session check if handoff token expired.
          }
        }
        const result = await request<ReviewSessionPayload>('/session', { signal });
        if (disposed || stamp !== generation) return state;
        setUser(result?.user ?? null);
        if (
          autoPromptGuest
          && !promptedOnce
          && state.status === 'guest'
          && !readGuestDismissed(win, projectId)
        ) {
          promptedOnce = true;
          showDialog('');
        }
        return state;
      } catch (error) {
        if (disposed || stamp !== generation) return state;
        emit({ status: 'unavailable', projectId, projectAccess: 'unknown' });
        throw error;
      }
    },
    async open({ signal } = {}) {
      if (!dialog || disposed || signal?.aborted) return;
      showDialog();
      await new Promise<void>((resolve) => {
        const finish = () => {
          dialog.removeEventListener('close', finish);
          signal?.removeEventListener('abort', onAbort);
          resolve();
        };
        const onAbort = () => {
          closeDialog();
          finish();
        };
        dialog.addEventListener('close', finish, { once: true });
        signal?.addEventListener('abort', onAbort, { once: true });
      });
    }
  };

  const store: PublicShareReviewHandle['store'] = {
    authorize(binding, { signal } = {}) {
      return request('/authorize', { method: 'POST', body: { binding }, signal });
    },
    async load(binding, { signal, includeDeleted = false, offset = 0, limit = 5 } = {}) {
      const authorization = await store.authorize(binding, { signal }) as { bindingDigest: string };
      const params = new URLSearchParams({
        bindingDigest: authorization.bindingDigest,
        includeDeleted: String(includeDeleted),
        offset: String(Math.max(0, offset)),
        limit: String(Math.min(100, Math.max(1, limit)))
      });
      const page = await request<{ records?: readonly unknown[] }>(`/viewpoints?${params.toString()}`, { signal });
      return {
        authorization,
        records: Array.isArray(page?.records) ? page.records : []
      };
    },
    async list(binding, opts = {}) {
      return (await store.load(binding, opts)).records;
    },
    get(id, _binding, { signal } = {}) {
      return request(`/viewpoints/${encodeURIComponent(id)}`, { signal });
    },
    create(input, { signal, idempotencyKey } = {}) {
      return request('/viewpoints', { method: 'POST', body: input, signal, idempotencyKey });
    },
    delete(id, { signal, expectedVersion } = {}) {
      return request(`/viewpoints/${encodeURIComponent(id)}`, {
        method: 'DELETE',
        signal,
        expectedVersion
      });
    }
  };

  async function saveOverlayAlignment(
    memberKey: string,
    payload: {
      dx: number;
      dy: number;
      dz: number;
      yawDeg: number;
      pivot?: number[];
      method?: string;
      resetToAuto?: boolean;
    },
    { signal }: { signal?: AbortSignal } = {}
  ): Promise<unknown> {
    const response = await fetchImpl(
      `${overlaySessionBase}/overlay/members/${encodeURIComponent(memberKey)}/alignment`,
      {
        method: 'PATCH',
        credentials: 'same-origin',
        cache: 'no-store',
        headers: {
          'Content-Type': 'application/json',
          Accept: 'application/json',
          ...(previewSessionToken ? { 'X-Bim-Preview-Session': previewSessionToken } : {})
        },
        body: JSON.stringify(payload),
        signal
      }
    );
    let body: ReviewApiEnvelope<unknown> | null = null;
    try {
      body = (await response.json()) as ReviewApiEnvelope<unknown>;
    } catch {
      body = null;
    }
    if (!response.ok) {
      const message = body?.message?.trim()
        || (response.status === 401
          ? '请先登录团队账号后再保存对齐参数'
          : response.status === 403
            ? '当前账号无权保存对齐参数'
            : `保存对齐参数失败（${response.status}）`);
      throw Object.assign(new Error(message), { status: response.status });
    }
    return body && Object.prototype.hasOwnProperty.call(body, 'data') ? body.data : body;
  }

  return {
    projectId,
    account,
    store,
    saveOverlayAlignment,
    dispose() {
      disposed = true;
      closeDialog();
      cleanups.splice(0).forEach((fn) => fn());
      listeners.clear();
    }
  };
}
