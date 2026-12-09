export function createTeamService({ base, fetchImpl = fetch, onSessionExpired = () => {}, onRecords = () => {} }) {
  async function request(path, { method = 'GET', body, signal, idempotencyKey } = {}) {
    const response = await fetchImpl(new URL(path, base), {
      method, signal, credentials: 'same-origin', cache: 'no-store', redirect: 'error',
      headers: {
        Accept: 'application/json',
        ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
        ...(idempotencyKey ? { 'Idempotency-Key': idempotencyKey } : {}),
      },
      ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    });
    if (!response.ok) {
      if (response.status === 401 && path !== 'login') onSessionExpired();
      let code;
      if (response.headers.get('Content-Type')?.includes('application/json')) {
        code = (await response.json()).error;
      }
      const message = response.status === 401 ? (path === 'login' ? '账号或密码错误' : '请重新登录')
        : response.status === 403 ? '当前账号没有此模型的权限'
        : response.status === 410 ? '模型分享已到期'
        : response.status === 429 ? '尝试次数较多，请稍后再试'
          : code === 'NO_SECTION' || code === 'SECTION_REQUIRED' ? '请先添加截面或剖面框，保存为新视点后再分享'
        : code === 'SECTION_LIMIT' ? '剖切面数量已达此视点的上限'
        : response.status === 409 ? '当前视点尚未就绪，请稍后刷新'
        : '请求失败，请重试';
      throw Object.assign(new Error(message), { status: response.status });
    }
    return response.status === 204 ? null : response.json();
  }
  const store = {
    authorize(binding, { signal } = {}) {
      return request('authorize', { method: 'POST', body: { binding }, signal });
    },
    async load(binding, { signal, offset = 0, limit = 5 } = {}) {
      const authorization = await store.authorize(binding, { signal });
      const page = await request('viewpoints?' + new URLSearchParams({ offset, limit }), { signal });
      if (!signal?.aborted) onRecords(page.records);
      return { authorization, records: page.records };
    },
    get(id, binding, { signal } = {}) {
      return request('viewpoints/' + encodeURIComponent(id), { signal });
    },
    create(input, { signal, idempotencyKey } = {}) {
      return request('viewpoints', { method: 'POST', body: input, signal, idempotencyKey });
    },
  };
  return { request, store };
}

export function createShareReview(document, { projectId: explicitProjectId, onRecords } = {}) {
  const projectId = String(explicitProjectId || document.documentElement.dataset.reviewProjectId || '').trim();
  const dialog = document.querySelector('#team-account-dialog');
  const loginForm = dialog.querySelector('form');
  const identity = dialog.querySelector('[data-identity]');
  const logout = dialog.querySelector('[data-logout]');
  const submit = loginForm.querySelector('button[type=submit]');
  const notice = dialog.querySelector('[role=status]');
  const listeners = new Set();
  let state = { status: 'unknown', projectId, projectAccess: 'unknown' };
  let generation = 0;
  function setUser(user) {
    state = user
      ? { status: 'authenticated', projectId, projectAccess: 'allowed',
          profile: { username: user.username, displayName: user.displayName } }
      : { status: 'guest', projectId, projectAccess: 'unknown' };
    loginForm.hidden = !!user;
    logout.hidden = identity.hidden = !user;
    identity.textContent = user?.displayName || user?.username || '';
    for (const listener of listeners) listener(state);
  }
  const service = createTeamService({
    base: new URL('./team/', document.baseURI), onRecords,
    onSessionExpired() { ++generation; setUser(null); },
  });
  const account = {
    getState: () => state,
    subscribe(listener) { listeners.add(listener); return () => listeners.delete(listener); },
    async check({ signal } = {}) {
      const stamp = ++generation;
      const result = await service.request('session', { signal });
      if (stamp === generation) setUser(result.user);
    },
    async open() {
      if (!dialog.open) {
        notice.textContent = '';
        dialog.showModal();
        (state.status === 'authenticated' ? logout : loginForm.elements.username).focus();
      }
    },
  };
  dialog.querySelector('[data-close]').addEventListener('click', () => dialog.close());
  dialog.addEventListener('close', () => { loginForm.elements.password.value = ''; });
  loginForm.addEventListener('submit', async event => {
    event.preventDefault();
    const stamp = ++generation;
    submit.disabled = true;
    notice.textContent = '正在登录…';
    try {
      const result = await service.request('login', { method: 'POST', body: {
        username: loginForm.elements.username.value.trim(), password: loginForm.elements.password.value,
      } });
      if (stamp === generation) {
        setUser(result.user);
        dialog.close();
      }
    } catch (error) {
      notice.textContent = error.message;
      loginForm.elements.password.select();
    } finally {
      submit.disabled = false;
    }
  });
  logout.addEventListener('click', async () => {
    ++generation;
    logout.disabled = true;
    notice.textContent = '';
    try {
      await service.request('logout', { method: 'POST', body: {} });
      setUser(null);
      dialog.close();
    } catch (error) { notice.textContent = error.message; }
    finally { logout.disabled = false; }
  });
  return { projectId, account, store: service.store, request: service.request };
}
