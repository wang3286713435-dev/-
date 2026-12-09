const el = (id) => document.getElementById(id);
const statuses = {
  waiting: ['等待上传', 'idle'], sending: ['正在上传 IFC', 'active'],
  queued: ['等待转换', 'idle'], converting: ['正在轻量化', 'active'],
  uploading: ['上传至云端', 'active'], ready: ['可预览', 'ready'],
  failed: ['转换失败', 'failed'], expired: ['已到期', 'expired'],
};
const dayMs = 86400000;
const time = (value) => typeof value === 'number' && value < 1e12 ? value * 1000 : new Date(value).getTime();
const dateTime = new Intl.DateTimeFormat('zh-CN', {year:'numeric', month:'2-digit', day:'2-digit', hour:'2-digit', minute:'2-digit', hour12:false});
const dateOnly = new Intl.DateTimeFormat('zh-CN', {year:'numeric', month:'2-digit', day:'2-digit'});
const dateText = (value, detailed = false) => value && Number.isFinite(time(value)) ? (detailed ? dateTime : dateOnly).format(time(value)) : '';
let models = [], pending = [], user = null, timer = 0, modelRead = 0, sessionGeneration = 0;
let uploadRunning = false, activeUpload = null;
let dialogRequest = 0, sharedModel = null, links = [], currentLink = null, toastTimer = 0;

function make(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

function fileSize(bytes) {
  if (!Number.isFinite(bytes) || bytes < 0) return '';
  if (bytes >= 1024 ** 3) return (bytes / 1024 ** 3).toFixed(2) + ' GB';
  if (bytes >= 1024 ** 2) return (bytes / 1024 ** 2).toFixed(1) + ' MB';
  return Math.ceil(bytes / 1024) + ' KB';
}

function note(id, message) {
  el(id).textContent = message || '';
  el(id).hidden = !message;
}

function toast(message) {
  note('toast', message);
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => note('toast', ''), 2300);
}

function responseError(body, status) {
  const message = body?.message ?? body?.error?.message ?? body?.error;
  if (typeof message === 'string' && message.length < 400) return message;
  return status === 401 ? '登录已过期，请重新登录。' : '请求未完成，请稍后重试。';
}

async function api(path, options = {}) {
  const response = await fetch(path, {credentials: 'same-origin', cache: 'no-store', ...options});
  if (response.ok) return response.status === 204 ? {} : response.json();
  const body = await response.json().catch(() => ({}));
  const error = new Error(responseError(body, response.status));
  error.status = response.status;
  throw error;
}

function showLogin(message = '') {
  sessionGeneration++;
  modelRead++;
  clearTimeout(timer);
  user = null;
  models = [];
  pending = [];
  activeUpload?.abort();
  if (el('share-dialog').open) el('share-dialog').close();
  el('model-list').replaceChildren();
  el('model-count').textContent = '0';
  el('model-search').value = '';
  el('upload-messages').replaceChildren();
  el('upload-issues').hidden = true;
  el('workspace').hidden = true;
  el('connection').hidden = true;
  el('login-section').hidden = false;
  el('identity').textContent = 'DataHub 员工登录';
  note('login-error', message);
}

function displayAccount(account) {
  const name = account.name || account.displayName || account.loginName || '员工';
  const avatar = make('span','avatar', Array.from(name)[0]);
  avatar.setAttribute('aria-hidden','true');
  el('identity').replaceChildren(avatar, make('span','identity-name',name));
}

async function loadSession() {
  el('retry-connection').hidden = true;
  try {
    const result = await api('api/session');
    if (!result.user) { showLogin(); return; }
    user = result.user;
    displayAccount(user);
    el('login-section').hidden = true;
    el('connection').hidden = true;
    el('workspace').hidden = false;
    await refreshModels();
  } catch (error) {
    if (error.status === 401) { showLogin(); return; }
    el('login-section').hidden = true;
    el('workspace').hidden = true;
    el('connection').hidden = false;
    el('connection-message').textContent = '暂时无法连接工作台，请检查网络后重试。';
    el('retry-connection').hidden = false;
  }
}

el('retry-connection').addEventListener('click', loadSession);
el('login-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  const form = event.currentTarget;
  const loginName = form.elements.loginName.value.trim();
  if (!loginName) { form.elements.loginName.focus(); return; }
  const button = el('login-submit');
  button.disabled = true;
  note('login-error','');
  try {
    await api('api/collaboration/auth/password-login', {
      method:'POST', headers:{'Content-Type':'application/json'},
      body:JSON.stringify({ loginName, password: form.elements.password.value }),
    });
    form.elements.password.value = '';
    await loadSession();
  } catch (error) {
    note('login-error',error.status === 401 ? '账号或密码有误，请重新输入。' : error.message);
  } finally { button.disabled = false; }
});

function effectiveStatus(model) {
  if (model.status === 'ready' && model.expiresAt && time(model.expiresAt) <= Date.now()) return 'expired';
  return model.status;
}

function modelRow(model) {
  const row = make('li','model-row');
  const info = make('div','model-info');
  const file = make('span','model-file','IFC');
  file.setAttribute('aria-hidden','true');
  const wrap = make('div','model-name-wrap');
  wrap.append(make('div','model-name',model.name));
  const meta = [fileSize(model.sizeBytes), dateText(model.createdAt,true)].filter(Boolean).join(' · ');
  if (meta) wrap.append(make('div','model-meta',meta));
  info.append(file, wrap);
  const status = effectiveStatus(model);
  const [label, kind] = statuses[status] ?? ['状态待更新','idle'];
  const cell = make('div','state-cell');
  const badge = make('span','state',label);
  badge.dataset.kind = kind;
  cell.append(badge);
  if (status === 'sending' && Number.isFinite(model.progress)) {
    const progress = make('progress');
    progress.max = 100;
    progress.value = model.progress;
    progress.setAttribute('aria-label', 'IFC 上传进度');
    cell.append(progress, make('div','status-detail',model.progress + '%'));
  }
  if (status === 'failed' && model.error) cell.append(make('div','status-detail',model.error));
  const expiry = make('div','expiry',dateText(model.expiresAt));
  const actions = make('div','actions');
  if (status === 'ready') {
    const open = make('a','button row-action preview','预览');
    open.href = 'api/models/' + encodeURIComponent(model.id) + '/preview';
    open.target = '_blank';
    open.rel = 'noopener noreferrer';
    open.setAttribute('aria-label','新标签预览 ' + model.name);
    const share = make('button','row-action','分享');
    share.type = 'button';
    share.setAttribute('aria-label','分享 ' + model.name);
    share.addEventListener('click', () => openShare(model));
    actions.append(open, share);
  }
  row.append(info, cell, expiry, actions);
  return row;
}

function renderModels() {
  const query = el('model-search').value.trim().toLocaleLowerCase();
  const all = [...pending.slice().reverse(), ...models];
  const shown = all.filter((model) => String(model.name).toLocaleLowerCase().includes(query));
  el('model-count').textContent = String(all.length);
  const selected = document.activeElement;
  const focusedAction = selected?.closest('#model-list [aria-label]')?.getAttribute('aria-label');
  el('model-list').replaceChildren(...shown.map(modelRow));
  if (focusedAction) {
    [...el('model-list').querySelectorAll('[aria-label]')].find(node => node.getAttribute('aria-label') === focusedAction)?.focus({preventScroll:true});
  }
  el('empty').hidden = shown.length > 0;
  el('empty-title').textContent = query ? '没有找到匹配的模型' : '还没有模型';
  el('empty-description').textContent = query ? '试试其他文件名。' : '添加 IFC 文件后，可在这里查看进度和转换结果。';
}

function scheduleRefresh() {
  clearTimeout(timer);
  if (!user || document.hidden) return;
  const active = pending.length || models.some(model => ['queued','converting','uploading'].includes(model.status));
  timer = setTimeout(refreshModels, active ? 2600 : 22000);
}

async function refreshModels() {
  if (!user) return;
  const read = ++modelRead;
  clearTimeout(timer);
  try {
    const result = await api('api/models');
    if (read !== modelRead) return;
    models = result.models;
    renderModels();
    note('list-feedback','');
  } catch (error) {
    if (read !== modelRead) return;
    if (error.status === 401) { showLogin(error.message); return; }
    note('list-feedback','模型列表暂未更新，正在等待重新连接。');
  } finally { if (read === modelRead) scheduleRefresh(); }
}

el('model-search').addEventListener('input',renderModels);
document.addEventListener('visibilitychange', () => { if (document.hidden) clearTimeout(timer); else if (user) refreshModels(); });

function uploadIssue(message) {
  el('upload-messages').append(make('div','',message));
  el('upload-issues').hidden = false;
}
el('dismiss-issues').addEventListener('click', () => {
  el('upload-issues').hidden = true;
  el('upload-messages').replaceChildren();
});

function sendFile(item) {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    activeUpload = xhr;
    xhr.open('POST', 'api/models?name=' + encodeURIComponent(item.name));
    xhr.setRequestHeader('Content-Type','application/octet-stream');
    xhr.responseType = 'json';
    xhr.upload.onprogress = event => {
      if (!event.lengthComputable || !user) return;
      const percent = Math.floor(event.loaded / event.total * 100);
      if (percent !== item.progress) { item.progress = percent; renderModels(); }
    };
    xhr.onload = () => {
      if (xhr.status >= 200 && xhr.status < 300) resolve(xhr.response);
      else reject(Object.assign(new Error(responseError(xhr.response,xhr.status)),{status:xhr.status}));
    };
    xhr.onerror = () => reject(new Error('上传中断，请重新添加此文件。'));
    xhr.onabort = () => reject(new Error('上传已取消。'));
    xhr.send(item.file);
  });
}

async function runUploads() {
  if (uploadRunning) return;
  uploadRunning = true;
  try {
    while (user && pending.length) {
      const item = pending[0];
      const generation = sessionGeneration;
      item.status = 'sending';
      renderModels();
      try {
        const result = await sendFile(item);
        if (generation === sessionGeneration && result?.reused) {
          toast(result.model?.status === 'ready' ? item.name + ' 已有轻量化成果，可直接预览或分享。' : item.name + ' 已在转换队列中。');
        }
      } catch (error) {
        if (generation === sessionGeneration) {
          if (error.status === 401) showLogin(error.message);
          else uploadIssue(item.name + ' · ' + error.message);
        }
      } finally {
        activeUpload = null;
        if (pending[0] === item) pending.shift();
      }
      if (generation === sessionGeneration && user) await refreshModels();
    }
  } finally {
    uploadRunning = false;
    if (user) { renderModels(); if (pending.length) runUploads(); }
  }
}

function addFiles(files) {
  if (!user) return;
  for (const file of files) {
    if (!/\.ifc$/i.test(file.name) || file.size === 0) {
      uploadIssue(file.name + (file.size ? ' · 请选择 .ifc 文件。' : ' · 文件为空。')); continue;
    }
    pending.push({name:file.name,sizeBytes:file.size,file,status:'waiting'});
  }
  if (pending.length) { renderModels(); runUploads(); }
}

el('choose-files').addEventListener('click', () => el('file-picker').click());
el('file-picker').addEventListener('change', event => {
  addFiles(event.target.files);
  event.target.value = '';
});
document.addEventListener('dragover', event => {
  if (!event.dataTransfer.types.includes('Files')) return;
  event.preventDefault();
  event.dataTransfer.dropEffect = user ? 'copy' : 'none';
  if (user && !el('share-dialog').open) el('drop-zone').classList.add('is-dragging');
});
document.addEventListener('dragleave', event => {
  if (!event.relatedTarget) el('drop-zone').classList.remove('is-dragging');
});
document.addEventListener('drop', event => {
  if (!event.dataTransfer.types.includes('Files')) return;
  event.preventDefault();
  el('drop-zone').classList.remove('is-dragging');
  if (!el('share-dialog').open) addFiles(event.dataTransfer.files);
});

function clearShareError() {
  note('share-error','');
  el('retry-shares').hidden = true;
}

function closeShare() { el('share-dialog').close(); }
el('close-share').addEventListener('click', closeShare);
el('finish-share').addEventListener('click', closeShare);
el('share-dialog').addEventListener('close', () => {
  if (el('share-dialog').open) return;
  dialogRequest++;
  sharedModel = null;
  currentLink = null;
  links = [];
  el('share-url').value = '';
  el('qr-image').removeAttribute('src');
});
function syncQR() {
  const display = !!currentLink?.qrUrl && el('show-qr').checked;
  el('qr-figure').hidden = !display;
  if (display) {
    el('qr-image').hidden = false;
    el('qr-caption').textContent = '微信扫码打开模型';
    el('qr-image').src = currentLink.qrUrl;
  } else el('qr-image').removeAttribute('src');
}
el('show-qr').addEventListener('change',syncQR);
el('qr-image').addEventListener('error', () => {
  if (!currentLink || el('qr-figure').hidden) return;
  el('qr-image').hidden = true;
  el('qr-caption').textContent = '二维码暂时无法加载，可复制分享链接。';
});

function showLink(link, qr = false) {
  currentLink = link;
  el('share-pending').hidden = true;
  el('new-share').hidden = true;
  el('current-share').hidden = false;
  el('share-footer').hidden = false;
  el('link-picker-label').hidden = links.length < 2;
  el('link-picker').replaceChildren(...links.map((item,index) => {
    const option = make('option','', (index + 1) + ' · ' + dateText(item.expiresAt,true) + ' 到期');
    option.value = item.id;
    return option;
  }));
  el('link-picker').value = link.id;
  el('share-url').value = link.url;
  el('share-deadline').textContent = dateText(link.expiresAt,true) + ' 到期';
  el('copy-link').textContent = '复制链接';
  el('show-qr').disabled = !link.qrUrl;
  el('show-qr').checked = qr && !!link.qrUrl;
  syncQR();
}

function showCreate() {
  clearShareError();
  el('share-pending').hidden = true;
  el('current-share').hidden = true;
  el('share-footer').hidden = true;
  el('new-share').hidden = false;
  const days = Math.min(30, Math.max(1, Math.ceil((time(sharedModel.expiresAt) - Date.now()) / dayMs) || 30));
  el('share-days').max = days;
  el('share-days').value = Math.min(7, days);
  el('share-limit').textContent = sharedModel.expiresAt ? '最晚到 ' + dateText(sharedModel.expiresAt,true) + '，与模型同时到期。' : '可选 1 至 30 天。';
  el('new-qr').checked = false;
  el('share-days').focus({preventScroll:true});
}

async function fetchShares() {
  const request = ++dialogRequest;
  const model = sharedModel;
  clearShareError();
  el('share-pending').hidden = false;
  try {
    const data = await api('api/models/' + encodeURIComponent(model.id) + '/shares');
    if (request !== dialogRequest) return;
    links = data.shares.filter(link => link.url && time(link.expiresAt) > Date.now());
    if (links.length) showLink(links[0]);
    else { currentLink = null; showCreate(); }
  } catch (error) {
    if (request !== dialogRequest) return;
    if (error.status === 401) { showLogin(error.message); return; }
    el('share-pending').hidden = true;
    note('share-error',error.message);
    el('retry-shares').hidden = false;
  }
}

function openShare(model) {
  sharedModel = model;
  el('create-share').disabled = false;
  el('cancel-create').disabled = false;
  el('share-model').textContent = model.name;
  el('current-share').hidden = true;
  el('new-share').hidden = true;
  el('share-footer').hidden = true;
  el('share-dialog').showModal();
  fetchShares();
}

el('retry-shares').addEventListener('click', fetchShares);
el('link-picker').addEventListener('change', event => {
  const link = links.find(item => String(item.id) === event.target.value);
  if (link) showLink(link, el('show-qr').checked);
});
el('another-link').addEventListener('click', showCreate);
el('cancel-create').addEventListener('click', () => {
  clearShareError();
  if (currentLink) showLink(currentLink); else closeShare();
});

el('new-share').addEventListener('submit', async event => {
  event.preventDefault();
  if (!sharedModel || el('create-share').disabled) return;
  const request = ++dialogRequest;
  const qr = el('new-qr').checked;
  el('create-share').disabled = true;
  el('cancel-create').disabled = true;
  clearShareError();
  try {
    const link = await api('api/models/' + encodeURIComponent(sharedModel.id) + '/shares', {
      method:'POST',headers:{'Content-Type':'application/json'}, body:JSON.stringify({days:Number(el('share-days').value),qr}),
    });
    if (request !== dialogRequest) return;
    links = [link, ...links.filter(item => item.id !== link.id && time(item.expiresAt) > Date.now())];
    showLink(link, qr);
  } catch (error) {
    if (request !== dialogRequest) return;
    if (error.status === 401) { showLogin(error.message); return; }
    note('share-error',error.message);
  } finally {
    if (request === dialogRequest) {
      el('create-share').disabled = false;
      el('cancel-create').disabled = false;
    }
  }
});

el('copy-link').addEventListener('click', async () => {
  const link = currentLink;
  if (!link) return;
  if (time(link.expiresAt) <= Date.now()) { await fetchShares(); return; }
  let copied = false;
  try {
    if (navigator.clipboard?.writeText) { await navigator.clipboard.writeText(link.url); copied = true; }
  } catch { /* Browsers may require manual selection. */ }
  if (link !== currentLink) return;
  if (!copied) {
    el('share-url').focus();
    el('share-url').select();
    try { copied = document.execCommand('copy'); } catch { /* Selection stays available. */ }
  }
  if (copied) { el('copy-link').textContent = '已复制'; toast('分享链接已复制'); }
  else note('share-error','请复制已选中的链接。');
});

loadSession();
