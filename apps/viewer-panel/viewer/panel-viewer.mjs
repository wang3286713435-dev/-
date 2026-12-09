import { mountUnifiedViewer } from './viewer-core.mjs';
import { createCollaborationViewerReviewAuth } from './review/viewer-review-bridge-auth.mjs';

// Project membership and each viewpoint's source binding are confirmed by DataHub.
function employeeReview(projectId) {
  const listeners = new Set();
  const panelBase = new URL('../../', location.href);
  const apiRoot = new URL('api/collaboration/', panelBase);

  const auth = createCollaborationViewerReviewAuth({
    projectId,
    fetchImpl(path, options) {
      if (typeof path !== 'string' || !path.startsWith('/api/collaboration/'))
        throw new Error('员工服务路径无效');
      const target = new URL(path.slice(1), panelBase);
      if (target.origin !== panelBase.origin || !target.pathname.startsWith(apiRoot.pathname))
        throw new Error('员工服务路径无效');
      return fetch(target, {...options, credentials: 'same-origin', redirect: 'error'});
    },
    onStateChange: state => listeners.forEach(notify => notify(state)),
  });
  const account = {
    getState: auth.getState,
    subscribe(notify) {
      listeners.add(notify);
      return () => listeners.delete(notify);
    },
    check: options => auth.bootstrap(options),
    async open({signal} = {}) {
      await auth.bootstrap({force: true, signal});
      const state = auth.getState();
      document.querySelector('#panel-account-name').textContent =
        state.profile?.displayName || state.profile?.username || '员工账号';
      document.querySelector('#panel-account-access').textContent =
        state.projectAccess === 'allowed' ? '已连接项目' : '当前账号需要登录或获得项目访问权限';
      const dialog = document.querySelector('#panel-account');
      if (!dialog.open) dialog.showModal();
    },
  };
  const store = {};
  for (const method of ['authorize', 'load', 'list', 'get', 'create', 'update', 'delete',
                        'restore', 'attachImage', 'readImage']) {
    store[method] = async (...args) => {
      const signal = args.at(-1)?.signal;
      if (!await auth.bootstrap({signal})) throw new Error('需要有效的项目员工会话');
      const authorized = await auth.getStore({signal});
      return authorized[method](...args);
    };
  }
  return {projectId, account, store, dispose: () => auth.dispose()};
}

const controller = new AbortController();
let viewer;
let review;
try {
  const response = await fetch('./context.json', {credentials:'same-origin', cache:'no-store', signal:controller.signal});
  if (!response.ok) throw new Error(response.status === 410 ? '模型或分享链接已到期' : '当前链接未获得模型访问权限');
  const context = await response.json();
  document.title = context.title;
  if (context.projectId != null) review = employeeReview(String(context.projectId));
  viewer = mountUnifiedViewer({
    mode: 'sample',
    title: context.title,
    geometryUnit: context.geometryUnit || undefined,
    accessValidity: {serverNowUnix: context.serverNowUnix, expiresAtUnix: context.expiresAtUnix},
    review,
    signal: controller.signal,
    sampleFetch(path, options) {
      // Runtime artifact paths are fixed names or manifest-bound component shards.
      // Keep the private session on this origin; COS receives a short-lived signature.
      if (typeof path !== 'string' || !/^\/assets\/(?:[\w.-]+|properties\/component-[1-9]\d*\.json)$/.test(path))
        throw new Error('模型资源路径无效');
      return fetch('.'+path, {...options, credentials:'same-origin'});
    },
  });
  window.addEventListener('pagehide', event => {
    if (!event.persisted) {
      controller.abort();
      review?.dispose();
      void viewer.dispose();
    }
  }, {once:true});
} catch (error) {
  controller.abort();
  review?.dispose();
  document.querySelector('#app').textContent = error.message || '模型预览启动失败';
}
