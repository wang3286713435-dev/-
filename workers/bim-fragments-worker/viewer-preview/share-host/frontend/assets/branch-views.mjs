export function shareLink(value, id, base) {
  const expected = new URL('b/' + encodeURIComponent(id) + '/', base);
  const url = new URL(value, base);
  if (url.origin !== expected.origin || url.pathname !== expected.pathname ||
      !url.searchParams.get('share') || url.username || url.password) {
    throw new Error('视点链接与当前分享不匹配');
  }
  return url.href;
}

export function attachBranchTools({ document, viewer, review, isBranch = false }) {
  const list = document.querySelector('.viewer-review-list');
  const dialog = document.querySelector('#share-branch-dialog');
  const status = dialog.querySelector('[role=status]');
  const linkControls = dialog.querySelector('[data-link]');
  const linkField = linkControls.querySelector('input');
  const openShare = linkControls.querySelector('[data-open-share]');
  const panel = list.closest('.viewer-review-panel');
  // If the source record was deleted, its published view can still own saved children.
  const retained = document.createElement('section');
  retained.className = 'retained-views';
  retained.hidden = true;
  if (!isBranch) panel.append(retained);
  const lifetime = new AbortController();
  let accountLifetime = new AbortController();
  let currentPage = [], statusTimer, pollEpoch = 0;
  let jobs = new Map();
  const submitting = new Set();
  let dialogView;
  let navigation;
  const domButton = (text, click) => {
    const button = document.createElement('button');
    button.type = 'button'; button.textContent = text;
    button.addEventListener('click', click);
    return button;
  };

  function resetDialog() {
    dialogView = undefined;
    linkField.value = '';
    openShare.removeAttribute('href');
    linkControls.hidden = true;
  }
  dialog.querySelector('[data-dismiss]').addEventListener('click', () => dialog.close());
  dialog.addEventListener('close', resetDialog);
  dialog.querySelector('[data-copy]').addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText(linkField.value);
      status.textContent = '链接已复制';
    } catch {
      linkField.focus();
      linkField.select();
      status.textContent = '请复制选中的链接';
    }
  });

  function failure(branch) {
    if (branch.error === 'INSUFFICIENT_DISK') return '服务器磁盘空间不足，视点链接未生成';
    if (branch.error === 'EMPTY_REGION') return '剖切范围内没有可分享的构件';
    if (branch.error === 'EMPTY_SELECTION') return '此视点没有可见构件';
    return '视点链接生成失败，可重新创建';
  }

  function progressText(progress) {
    const labels = {queued:'正在排队', geometry:'正在处理可见构件', packaging:'正在打包', verifying:'正在校验模型', uploading:'正在同步加速节点'};
    const label = labels[progress?.stage] || '正在生成视点链接';
    return Number.isFinite(progress?.percent) && progress.stage !== 'queued'
      ? label + ' · ' + progress.percent + '%' : label;
  }

  function showDialogStatus(branch) {
    if (!dialog.open || dialogView !== branch.viewpointId) return;
    if (branch.status === 'ready') {
      linkField.value = shareLink(branch.shareUrl, branch.id, document.baseURI);
      openShare.href = linkField.value;
      linkControls.hidden = false;
      status.textContent = '视点链接已就绪';
    } else if (branch.status === 'failed') {
      status.textContent = failure(branch);
    } else {
      status.textContent = progressText(branch.progress) + '。关闭窗口后，可在此视点下查看进度。';
    }
  }

  function displayJob(element, button, branch) {
    let box = element.querySelector('[data-branch-status]');
    button.textContent = branch?.status === 'ready' ? '视点链接' : branch?.status === 'failed'
      ? '重新创建' : branch ? '查看进度' : '分享视点';
    if (!branch || branch.status === 'ready') { box?.remove(); return; }
    if (!box) {
      box = document.createElement('div');
      box.dataset.branchStatus = '';
      box.append(document.createElement('span'));
      element.append(box);
    }
    const label = box.firstChild;
    let bar = box.querySelector('progress');
    if (branch.status === 'failed') { label.textContent = failure(branch); bar?.remove(); return; }
    label.textContent = progressText(branch.progress);
    if (!bar) {
      bar = document.createElement('progress');
      bar.max = 100;
      bar.setAttribute('aria-label', '视点链接创建进度');
      box.append(bar);
    }
    if (Number.isFinite(branch.progress?.percent)) bar.value = branch.progress.percent;
    else bar.removeAttribute('value');
    bar.setAttribute('aria-valuetext', label.textContent);
  }

  function schedulePoll(delay = 0) {
    clearTimeout(statusTimer);
    ++pollEpoch;
    if (isBranch || document.hidden || (panel.hidden && !dialog.open) ||
        review.account.getState().status !== 'authenticated') return;
    statusTimer = setTimeout(refreshJobs, delay);
  }

  async function refreshJobs() {
    const epoch = ++pollEpoch;
    const signal = accountLifetime.signal;
    try {
      const branches = await collect('branches', 'branches', signal);
      if (epoch !== pollEpoch || signal.aborted) return;
      jobs = new Map(branches.map(branch => [branch.viewpointId, branch]));
      addActions();
      if (jobs.has(dialogView)) showDialogStatus(jobs.get(dialogView));
      renderRetained();
    } catch {
      if (epoch !== pollEpoch || signal.aborted) return;
      for (const label of list.querySelectorAll('[data-branch-status] > span')) {
        if (label.nextElementSibling) label.textContent = '正在重新获取进度…';
      }
      schedulePoll(5000);
      return;
    }
    if ([...jobs.values()].some(b => b.status === 'pending' &&
        (dialogView === b.viewpointId || currentPage.some(r => r.id === b.viewpointId)))) schedulePoll(1700);
    else if (jobs.size) schedulePoll(15000);
  }

  async function share(record) {
    if (dialog.open || submitting.has(record.id)) return;
    resetDialog();
    dialogView = record.id;
    dialog.querySelector('[data-name]').textContent = record.name;
    status.textContent = '正在创建视点链接…';
    dialog.showModal();
    const known = jobs.get(record.id);
    if (known && known.status !== 'failed') {
      showDialogStatus(known);
      if (known.status === 'pending') schedulePoll();
      return;
    }
    const signal = accountLifetime.signal;
    submitting.add(record.id);
    try {
      const branch = await review.request('branches', {signal, method:'POST', body:{viewpointId:record.id}});
      if (signal.aborted) return;
      jobs.set(record.id, branch);
      addActions();
      showDialogStatus(branch);
      schedulePoll();
    } catch (error) {
      if (!signal.aborted && dialogView === record.id) status.textContent = error.message;
    } finally {
      if (!signal.aborted) submitting.delete(record.id);
    }
  }

  async function deleteView(record, button) {
    const note = isBranch ? '' : ' 已创建的视点链接仍可使用。';
    if (!document.defaultView.confirm('删除视点「' + record.name + '」？团队成员将看不到此视点。' + note)) return;
    const signal = accountLifetime.signal;
    button.disabled = true;
    try {
      await review.request('viewpoints/' + encodeURIComponent(record.id), {method:'DELETE', signal});
      if (!signal.aborted) panel.querySelector('[data-refresh-viewpoints]').click();
    } catch (error) {
      if (!signal.aborted) {
        panel.querySelector('[role=status]').textContent = error.message;
        button.disabled = false;
      }
    }
  }

  function addActions() {
    const state = review.account.getState();
    if (state.status !== 'authenticated') return;
    const rows = [...list.children];
    if (rows.length !== currentPage.length) return;
    rows.forEach((element, index) => {
      const record = currentPage[index];
      if (record.kind !== 'viewpoint' || record.deletedAt ||
          element.querySelector('strong')?.textContent !== record.name) return;
      const bar = element.querySelector('.viewer-review-row');
      if (!bar) return;
      if (!isBranch) {
        let shareButton = bar.querySelector('[data-share-branch]');
        if (!shareButton) {
          shareButton = domButton('分享视点', () => share(record));
          shareButton.dataset.shareBranch = record.id;
          bar.append(shareButton);
        }
        const job = jobs.get(record.id);
        displayJob(element, shareButton, job);
        syncChildren(element, job);
      }
      if (record.createdBy === state.profile?.username && !bar.querySelector('[data-delete-viewpoint]')) {
        const button = domButton('删除视点', () => deleteView(record, button));
        button.dataset.deleteViewpoint = record.id;
        bar.append(button);
      }
    });
  }
  const observer = new MutationObserver(addActions);
  observer.observe(list, {childList:true});
  const panelObserver = new MutationObserver(() => schedulePoll());
  panelObserver.observe(panel, {attributes:true,attributeFilter:['hidden']});

  async function openOnMain(feedback, fetchSnapshot) {
    navigation?.abort();
    const task = navigation = new AbortController();
    const options = {signal:task.signal};
    feedback.textContent = '正在定位…';
    try {
      const snapshot = await fetchSnapshot(options);
      if (task.signal.aborted) return;
      const opened = await viewer.restoreViewpoint(snapshot, options);
      if (!task.signal.aborted) feedback.textContent = opened === false ? '已取消定位' : '已在主模型中定位';
    } catch (e) { if (!task.signal.aborted) feedback.textContent = e.message; }
  }
  function syncChildren(parent, branch) {
    let tree = parent.querySelector('.branch-tree');
    const count = branch?.childViewpointCount || 0;
    if (branch?.status !== 'ready' || !count) { tree?.remove(); return; }
    if (tree && tree.dataset.count === String(count)) return;
    const open = tree?.open ?? true;
    tree?.remove();
    tree = document.createElement('details');
    tree.className = 'branch-tree';
    tree.dataset.count = String(count);
    const heading = document.createElement('summary');
    heading.textContent = '分支视点（' + count + '）';
    const feedback = document.createElement('p');
    feedback.setAttribute('role','status');
    const children = document.createElement('ul');
    children.className = 'branch-tree-children';
    tree.append(heading,children,feedback);
    tree.addEventListener('toggle', async () => {
      if (!tree.open) return;
      try {
        const results = await collect('branches/' + branch.id + '/viewpoints','records',accountLifetime.signal);
        if (!tree.isConnected || !tree.open) return;
        children.replaceChildren(...results.map(result => {
          const item = document.createElement('li');
          const jump = domButton(result.name, () => openOnMain(feedback,async options =>
            (await review.request('branches/' + branch.id + '/viewpoints/' + result.id,options)).snapshot));
          item.append(jump);
          return item;
        }));
      } catch (error) { if (tree.isConnected) feedback.textContent = error.message; }
    });
    parent.append(tree);
    tree.open = open;
  }

  function renderRetained() {
    const active = [...jobs.values()].filter(b => b.status === 'ready' && b.sourceViewpointExists === false && b.childViewpointCount > 0);
    retained.hidden = !active.length;
    for (const element of [...retained.children]) {
      if (!active.some(b => b.id === element.dataset.branch)) element.remove();
    }
    for (const branch of active) {
      let parent = [...retained.children].find(e => e.dataset.branch === branch.id);
      if (!parent) {
        parent = document.createElement('article');
        parent.dataset.branch = branch.id;
        const feedback = document.createElement('p');
        feedback.setAttribute('role','status');
        const title = domButton(branch.name, () => openOnMain(feedback,async options =>
          (await review.request('branches/' + branch.id + '/source-viewpoint',options)).snapshot));
        parent.append(title,feedback);
        retained.append(parent);
      }
      syncChildren(parent,branch);
    }
  }
  async function collect(route, field, signal) {
    const results = [];
    for (;;) {
      const data = await review.request(route + '?limit=20&offset=' + results.length, {signal});
      results.push(...data[field]);
      if (data[field].length < 20) return results;
    }
  }
  function accountChange() {
    accountLifetime.abort(); accountLifetime = new AbortController();
    navigation?.abort(); resetDialog(); if (dialog.open) dialog.close();
    currentPage = []; jobs.clear(); submitting.clear(); clearTimeout(statusTimer); ++pollEpoch;
    retained.replaceChildren(); retained.hidden = true;
  }
  accountChange();
  const unsubscribe = review.account.subscribe(accountChange);
  document.addEventListener('visibilitychange', () => {
    schedulePoll();
  }, {signal:lifetime.signal});
  return {
    setPage(records) { currentPage = records; schedulePoll(); },
    dispose() { unsubscribe(); ++pollEpoch; clearTimeout(statusTimer); panelObserver.disconnect(); accountLifetime.abort(); lifetime.abort(); navigation?.abort(); resetDialog(); observer.disconnect(); retained.remove(); }
  };
}
