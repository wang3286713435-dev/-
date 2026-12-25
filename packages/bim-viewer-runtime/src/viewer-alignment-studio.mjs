import {
  computeElevationAlignment,
  computeQuickBringNear,
  createIdentityAlignmentTransform,
  normalizeAlignmentTransform,
  solveOnePointTranslation,
  solveTwoPointRigidAlignment,
} from './viewer-federation-alignment.mjs';

const STEP_OPTIONS_MM = [1, 10, 100, 1000];

/**
 * Interactive Manual Alignment Studio overlay for multi-discipline IFC federations.
 * Supports:
 * 1) Coarse bring-near & elevation alignment
 * 2) 1-point translation & 2-point horizontal yaw+translation picking
 * 3) Precision mm/m XYZ + Yaw numeric controls with undo/reset/save
 */
export function createViewerAlignmentStudio({
  container,
  document = container.ownerDocument,
  getMembers = () => [],
  getReferenceBounds = () => null,
  getMemberBounds = () => null,
  getMemberTransform = () => createIdentityAlignmentTransform(),
  getMemberBasePlacement = () => ({ position: [0, 0, 0], quaternion: [0, 0, 0, 1] }),
  applyTransform = async () => {},
  setContrastMode = async () => {},
  fitView = async () => {},
  pickMemberPoint = async () => null,
  saveAlignment = null,
  onLoginRequired = null,
  onClose = () => {},
} = {}) {
  const el = (tag, cls, text) => {
    const node = document.createElement(tag);
    if (cls) node.className = cls;
    if (text !== undefined) node.textContent = text;
    return node;
  };

  const root = el('aside', 'viewer-alignment-studio');
  root.id = 'alignment-studio-panel';
  root.hidden = true;
  root.setAttribute('role', 'dialog');
  root.setAttribute('aria-label', '手动对齐工作台');

  const head = el('div', 'viewer-alignment-studio__head');
  const title = el('h3', '', '手动对齐工作台');
  const closeBtn = el('button', 'viewer-alignment-studio__close', '×');
  closeBtn.type = 'button';
  closeBtn.setAttribute('aria-label', '关闭手动对齐');
  head.append(title, closeBtn);

  // Target selector + contrast toggle
  const targetGroup = el('div', 'viewer-alignment-studio__group');
  const targetLabel = el('div', 'viewer-alignment-studio__label');
  targetLabel.append(el('span', '', '待对齐专业（基准模型已锁定）'));
  const targetSelect = el('select', 'viewer-alignment-studio__select');
  targetSelect.setAttribute('aria-label', '选择待对齐专业');
  const contrastLabel = el('label', 'viewer-alignment-studio__toggle');
  const contrastCheck = el('input');
  contrastCheck.type = 'checkbox';
  contrastCheck.checked = true;
  contrastLabel.append(contrastCheck, document.createTextNode('半透明区分基准模型与目标模型'));
  targetGroup.append(targetLabel, targetSelect, contrastLabel);

  // Coarse quick actions
  const coarseGroup = el('div', 'viewer-alignment-studio__group');
  coarseGroup.append(el('div', 'viewer-alignment-studio__label', '粗对齐（模型相距较远时先使用）'));
  const coarseRow = el('div', 'viewer-alignment-studio__row');
  const bringNearBtn = el('button', 'viewer-alignment-studio__btn', '拉近至基准旁');
  bringNearBtn.type = 'button';
  const alignElevBtn = el('button', 'viewer-alignment-studio__btn', '底面标高对齐');
  alignElevBtn.type = 'button';
  coarseRow.append(bringNearBtn, alignElevBtn);
  coarseGroup.append(coarseRow);

  // Point pick alignment
  const pickGroup = el('div', 'viewer-alignment-studio__group');
  pickGroup.append(el('div', 'viewer-alignment-studio__label', '特征点捕捉对齐（推荐）'));
  const pickRow = el('div', 'viewer-alignment-studio__row');
  const onePointBtn = el('button', 'viewer-alignment-studio__btn', '1 点平移对齐');
  onePointBtn.type = 'button';
  const twoPointBtn = el('button', 'viewer-alignment-studio__btn', '2 点平移+旋转');
  twoPointBtn.type = 'button';
  pickRow.append(onePointBtn, twoPointBtn);
  pickGroup.append(pickRow);

  // Precision numeric controls
  const numGroup = el('div', 'viewer-alignment-studio__group');
  const unitHeader = el('div', 'viewer-alignment-studio__label');
  unitHeader.append(el('span', '', '精密微调'));
  const unitToggle = el('button', 'viewer-alignment-studio__step', '单位: mm');
  unitToggle.type = 'button';
  unitHeader.append(unitToggle);
  const stepRow = el('div', 'viewer-alignment-studio__steps');
  const stepButtons = new Map();
  for (const mm of STEP_OPTIONS_MM) {
    const label = mm >= 1000 ? `${mm / 1000}m` : `${mm}mm`;
    const btn = el('button', 'viewer-alignment-studio__step', label);
    btn.type = 'button';
    stepButtons.set(mm, btn);
    stepRow.append(btn);
  }
  const axisInputs = {};
  const makeAxisRow = (key, labelText, onStep) => {
    const row = el('div', 'viewer-alignment-studio__axis');
    const lbl = el('span', '', labelText);
    const minus = el('button', '', '−');
    minus.type = 'button';
    const input = el('input');
    input.type = 'number';
    input.step = 'any';
    input.setAttribute('aria-label', labelText);
    const plus = el('button', '', '+');
    plus.type = 'button';
    minus.addEventListener('click', () => onStep(-1));
    plus.addEventListener('click', () => onStep(1));
    input.addEventListener('change', () => commitNumericInput(key, input.value));
    row.append(lbl, minus, input, plus);
    axisInputs[key] = input;
    return row;
  };
  const yawQuickRow = el('div', 'viewer-alignment-studio__row');
  for (const deg of [-90, 90, 180]) {
    const btn = el('button', 'viewer-alignment-studio__btn', `${deg > 0 ? '+' : ''}${deg}°`);
    btn.type = 'button';
    btn.addEventListener('click', () => {
      const t = currentTransform();
      let nextYaw = t.yawDeg + deg;
      while (nextYaw > 180) nextYaw -= 360;
      while (nextYaw <= -180) nextYaw += 360;
      void commitTransform({ ...t, yawDeg: nextYaw, method: 'MANUAL' }, '已旋转水平角度');
    });
    yawQuickRow.append(btn);
  }
  numGroup.append(
    unitHeader,
    stepRow,
    makeAxisRow('dx', 'ΔX', (dir) => nudgeAxis('dx', dir)),
    makeAxisRow('dz', 'ΔZ', (dir) => nudgeAxis('dz', dir)),
    makeAxisRow('dy', 'ΔY', (dir) => nudgeAxis('dy', dir)),
    makeAxisRow('yawDeg', 'Yaw°', (dir) => nudgeYaw(dir)),
    yawQuickRow,
  );

  // Status line
  const statusEl = el('p', 'viewer-alignment-studio__status', '请选择待对齐专业并调整位置。');
  statusEl.setAttribute('role', 'status');

  // Footer actions
  const footer = el('div', 'viewer-alignment-studio__group');
  const footerRow1 = el('div', 'viewer-alignment-studio__row');
  const undoBtn = el('button', 'viewer-alignment-studio__btn', '撤销');
  undoBtn.type = 'button';
  const resetBtn = el('button', 'viewer-alignment-studio__btn', '恢复默认');
  resetBtn.type = 'button';
  footerRow1.append(undoBtn, resetBtn);
  const footerRow2 = el('div', 'viewer-alignment-studio__row');
  const cancelBtn = el('button', 'viewer-alignment-studio__btn', '关闭');
  cancelBtn.type = 'button';
  const saveBtn = el('button', 'viewer-alignment-studio__btn viewer-alignment-studio__btn--primary', '保存对齐结果');
  saveBtn.type = 'button';
  footerRow2.append(cancelBtn, saveBtn);
  footer.append(footerRow1, footerRow2);

  root.append(head, targetGroup, coarseGroup, pickGroup, numGroup, statusEl, footer);
  container.append(root);

  let disposed = false;
  let activeKey = null;
  let unitScale = 1000; // 1000 = mm display, 1 = m display
  let stepMm = 100;
  let undoStack = [];
  let initialSnapshots = new Map();
  let pickState = null; // { mode: 'one' | 'two', step: number, points: [] }
  let saving = false;

  const setStatus = (text, kind = 'info') => {
    statusEl.textContent = text;
    statusEl.className = 'viewer-alignment-studio__status'
      + (kind === 'warn' ? ' is-warn' : kind === 'error' ? ' is-error' : '');
  };

  const currentTransform = () =>
    activeKey ? normalizeAlignmentTransform(getMemberTransform(activeKey)) : createIdentityAlignmentTransform();

  const refreshStepButtons = () => {
    for (const [mm, btn] of stepButtons) {
      btn.classList.toggle('is-active', mm === stepMm);
    }
    unitToggle.textContent = unitScale === 1000 ? '单位: mm' : '单位: m';
  };

  const refreshNumericFields = () => {
    const t = currentTransform();
    const digits = unitScale === 1000 ? 1 : 3;
    axisInputs.dx.value = (t.dx * unitScale).toFixed(digits);
    axisInputs.dy.value = (t.dy * unitScale).toFixed(digits);
    axisInputs.dz.value = (t.dz * unitScale).toFixed(digits);
    axisInputs.yawDeg.value = t.yawDeg.toFixed(2);
    undoBtn.disabled = undoStack.length === 0;
  };

  const refreshPickButtons = () => {
    onePointBtn.classList.toggle('is-active', pickState?.mode === 'one');
    twoPointBtn.classList.toggle('is-active', pickState?.mode === 'two');
  };

  const refreshTargets = (preferredKey) => {
    const adjustable = getMembers().filter((m) => !m.isReference);
    targetSelect.replaceChildren();
    for (const m of adjustable) {
      const opt = document.createElement('option');
      opt.value = m.key;
      opt.textContent = `${m.discipline ? `[${m.discipline}] ` : ''}${m.name}`;
      targetSelect.append(opt);
    }
    if (!adjustable.length) {
      activeKey = null;
      return;
    }
    const next = preferredKey && adjustable.some((m) => m.key === preferredKey)
      ? preferredKey
      : (activeKey && adjustable.some((m) => m.key === activeKey) ? activeKey : adjustable[0].key);
    activeKey = next;
    targetSelect.value = next;
  };

  const commitTransform = async (nextTransform, message, kind = 'info') => {
    if (!activeKey || disposed) return;
    const prev = currentTransform();
    undoStack.push({ key: activeKey, transform: prev });
    if (undoStack.length > 30) undoStack.shift();
    await applyTransform(activeKey, normalizeAlignmentTransform(nextTransform));
    refreshNumericFields();
    if (message) setStatus(message, kind);
  };

  const nudgeAxis = (axis, dir) => {
    if (!activeKey) return;
    const deltaMeters = (stepMm / 1000) * dir;
    const t = currentTransform();
    void commitTransform({ ...t, [axis]: t[axis] + deltaMeters, method: 'MANUAL' }, '已微调位置');
  };

  const nudgeYaw = (dir) => {
    if (!activeKey) return;
    const deltaDeg = stepMm >= 1000 ? 5 : stepMm >= 100 ? 1 : 0.1;
    const t = currentTransform();
    let nextYaw = t.yawDeg + deltaDeg * dir;
    while (nextYaw > 180) nextYaw -= 360;
    while (nextYaw <= -180) nextYaw += 360;
    void commitTransform({ ...t, yawDeg: nextYaw, method: 'MANUAL' }, '已微调水平旋转角');
  };

  const commitNumericInput = (key, rawValue) => {
    const val = Number(rawValue);
    if (!Number.isFinite(val) || !activeKey) {
      refreshNumericFields();
      return;
    }
    const t = currentTransform();
    if (key === 'yawDeg') {
      const clamped = Math.max(-360, Math.min(360, val));
      void commitTransform({ ...t, yawDeg: clamped, method: 'MANUAL' }, '已更新旋转角');
    } else {
      const meters = val / unitScale;
      void commitTransform({ ...t, [key]: meters, method: 'MANUAL' }, '已更新位置偏移');
    }
  };

  const cancelPick = () => {
    pickState = null;
    refreshPickButtons();
  };

  const updatePickPrompt = () => {
    if (!pickState) return;
    if (pickState.mode === 'one') {
      setStatus(
        pickState.points.length === 0
          ? '第 1/2 步：在【基准模型】点击特征点（如柱角/轴网交点）。'
          : '第 2/2 步：在【待对齐模型】点击对应的特征点。',
      );
    } else {
      const prompts = [
        '第 1/4 步：在【基准模型】点击第 1 个特征点 P1。',
        '第 2/4 步：在【基准模型】点击第 2 个特征点 P2（尽量拉远）。',
        '第 3/4 步：在【待对齐模型】点击对应的 Q1。',
        '第 4/4 步：在【待对齐模型】点击对应的 Q2。',
      ];
      setStatus(prompts[pickState.points.length] ?? prompts[3]);
    }
  };

  const startPick = (mode) => {
    if (!activeKey) return;
    if (pickState?.mode === mode) {
      cancelPick();
      setStatus('已退出特征点捕捉。');
      return;
    }
    pickState = { mode, points: [] };
    refreshPickButtons();
    updatePickPrompt();
  };

  const handleCanvasClick = async (event) => {
    if (root.hidden || !pickState || !activeKey || disposed) return false;
    const isRefStep = pickState.mode === 'one'
      ? pickState.points.length === 0
      : pickState.points.length < 2;
    const refMember = getMembers().find((m) => m.isReference);
    const targetKey = isRefStep ? refMember?.key : activeKey;
    if (!targetKey) return true;
    try {
      const point = await pickMemberPoint(event, targetKey);
      if (!point) {
        setStatus(isRefStep ? '未拾取到基准模型表面，请重新点击。' : '未拾取到待对齐模型表面，请重新点击。', 'warn');
        return true;
      }
      pickState.points.push(point);
      if (pickState.mode === 'one' && pickState.points.length === 2) {
        const [refPoint, targetPoint] = pickState.points;
        cancelPick();
        const next = solveOnePointTranslation({
          currentTransform: currentTransform(),
          referencePoint: refPoint,
          targetPoint,
        });
        await commitTransform(next, '已完成 1 点平移对齐，请检查重合度后保存。');
        return true;
      }
      if (pickState.mode === 'two' && pickState.points.length === 4) {
        const [refP1, refP2, tgtQ1, tgtQ2] = pickState.points;
        cancelPick();
        const { transform, diagnostic } = solveTwoPointRigidAlignment({
          basePlacement: getMemberBasePlacement(activeKey),
          currentTransform: currentTransform(),
          refP1,
          refP2,
          tgtQ1,
          tgtQ2,
        });
        await commitTransform(
          transform,
          diagnostic.warning
            ? diagnostic.warning
            : `已完成 2 点对齐（旋转 ${transform.yawDeg.toFixed(2)}°），请检查后保存。`,
          diagnostic.warning ? 'warn' : 'info',
        );
        return true;
      }
      updatePickPrompt();
    } catch (err) {
      cancelPick();
      setStatus(err?.message || '特征点对齐失败，请重试。', 'error');
    }
    return true;
  };

  targetSelect.addEventListener('change', () => {
    cancelPick();
    activeKey = targetSelect.value;
    refreshNumericFields();
    if (contrastCheck.checked) void setContrastMode(true, activeKey);
  });

  contrastCheck.addEventListener('change', () => {
    void setContrastMode(contrastCheck.checked, activeKey);
  });

  bringNearBtn.addEventListener('click', () => {
    if (!activeKey) return;
    const refBox = getReferenceBounds();
    const tgtBox = getMemberBounds(activeKey);
    if (!refBox || !tgtBox || refBox.isEmpty() || tgtBox.isEmpty()) {
      setStatus('无法读取模型包围盒，请等待加载完成。', 'warn');
      return;
    }
    const next = computeQuickBringNear({
      referenceBounds: refBox,
      targetBounds: tgtBox,
      currentTransform: currentTransform(),
    });
    void commitTransform(next, '已将目标模型拉近至基准模型旁。').then(() => fitView());
  });

  alignElevBtn.addEventListener('click', () => {
    if (!activeKey) return;
    const refBox = getReferenceBounds();
    const tgtBox = getMemberBounds(activeKey);
    if (!refBox || !tgtBox || refBox.isEmpty() || tgtBox.isEmpty()) {
      setStatus('无法读取模型标高范围。', 'warn');
      return;
    }
    const next = computeElevationAlignment({
      referenceElevationY: refBox.min.y,
      targetElevationY: tgtBox.min.y,
      currentTransform: currentTransform(),
    });
    void commitTransform(next, '已按底面标高完成竖直对齐。');
  });

  onePointBtn.addEventListener('click', () => startPick('one'));
  twoPointBtn.addEventListener('click', () => startPick('two'));

  unitToggle.addEventListener('click', () => {
    unitScale = unitScale === 1000 ? 1 : 1000;
    refreshStepButtons();
    refreshNumericFields();
  });

  for (const [mm, btn] of stepButtons) {
    btn.addEventListener('click', () => {
      stepMm = mm;
      refreshStepButtons();
    });
  }

  undoBtn.addEventListener('click', () => {
    const last = undoStack.pop();
    if (!last) return;
    activeKey = last.key;
    targetSelect.value = last.key;
    void applyTransform(last.key, last.transform).then(() => {
      refreshNumericFields();
      setStatus('已撤销上一步对齐调整。');
    });
  });

  resetBtn.addEventListener('click', () => {
    if (!activeKey) return;
    void commitTransform(createIdentityAlignmentTransform('AUTO_SHARED_COORDS'), '已恢复默认坐标位置。');
  });

  saveBtn.addEventListener('click', async () => {
    if (!activeKey || saving || typeof saveAlignment !== 'function') {
      if (typeof saveAlignment !== 'function') {
        setStatus('当前预览模式不支持持久化保存对齐。', 'warn');
      }
      return;
    }
    saving = true;
    saveBtn.disabled = true;
    saveBtn.textContent = '保存中…';
    try {
      const transform = currentTransform();
      await saveAlignment({ modelKey: activeKey, transform });
      initialSnapshots.set(activeKey, transform);
      setStatus('对齐结果已保存，对所有打开该链接的成员生效。');
    } catch (err) {
      if (err?.status === 401 && typeof onLoginRequired === 'function') {
        setStatus('请先使用团队账号（如 zhuoyu-01~05）或平台账号登录后保存。', 'warn');
        onLoginRequired();
      } else {
        setStatus(err?.message || '保存对齐结果失败，请重试。', 'error');
      }
    } finally {
      saving = false;
      saveBtn.disabled = false;
      saveBtn.textContent = '保存对齐结果';
    }
  });

  const close = () => {
    cancelPick();
    root.hidden = true;
    void setContrastMode(false, null);
    onClose();
  };
  closeBtn.addEventListener('click', close);
  cancelBtn.addEventListener('click', close);

  refreshStepButtons();

  return Object.freeze({
    isOpen: () => !root.hidden,
    isPicking: () => !root.hidden && pickState !== null,
    open(memberKey) {
      if (disposed) return;
      refreshTargets(memberKey);
      if (!activeKey) return;
      initialSnapshots = new Map(
        getMembers().filter((m) => !m.isReference).map((m) => [m.key, normalizeAlignmentTransform(getMemberTransform(m.key))]),
      );
      undoStack = [];
      cancelPick();
      root.hidden = false;
      refreshNumericFields();
      setStatus('可用「拉近」或「1/2 点对齐」快速贴合，调整后点击保存。');
      if (contrastCheck.checked) void setContrastMode(true, activeKey);
    },
    close,
    handleCanvasClick,
    refresh() {
      if (!root.hidden) {
        refreshTargets(activeKey);
        refreshNumericFields();
      }
    },
    dispose() {
      if (disposed) return;
      disposed = true;
      cancelPick();
      void setContrastMode(false, null);
      root.remove();
    },
  });
}
