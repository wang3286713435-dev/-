import { readAccessValidityMetadata } from './viewer-access-validity.mjs';
import { createShareReview } from './team-review.mjs';
import { attachBranchTools } from './branch-views.mjs';
import { attachSectionFloating } from './section-floating.mjs';
import { attachViewReset } from './view-reset.mjs';

const codeBase = document.querySelector('meta[name="zhuoyu-viewer-code-base"]')?.content?.trim() || './_code';
const coreUrl = new URL(`${codeBase.replace(/\/$/, '')}/viewer-core.mjs`, document.baseURI).href;
const { mountUnifiedViewer } = await import(coreUrl);

const isBranch = /\/b\/[^/]+\/$/.test(location.pathname);
const reviewEnabled = document.documentElement.dataset.reviewEnabled !== 'false';
const systemOverlay = document.documentElement.dataset.systemOverlay === 'true';
let branchTools;
const review = reviewEnabled ? createShareReview(document, { onRecords: rows => branchTools?.setPage(rows) }) : null;
const context = review && isBranch ? await review.request('branch-context') : null;
if (context) {
  document.title = context.name.endsWith('视点') ? context.name : `${context.name}视点`;
}

const mode = context?.mode ?? (document.documentElement.dataset.viewerMode === 'federation' ? 'federation' : 'single');
const sampleFederation = mode === 'federation';

let geometryUnit = context?.geometryUnit;
if (!sampleFederation && !geometryUnit && document.documentElement.dataset.geometryUnit) {
  geometryUnit = JSON.parse(document.documentElement.dataset.geometryUnit);
}

const viewer = mountUnifiedViewer({
  mode: 'sample',
  sampleFederation,
  ...(systemOverlay ? { sampleFederationSystemOverlay: true } : {}),
  ...(review ? { review } : {}),
  title: document.title.trim() || (sampleFederation ? '多专业模型叠图' : '模型预览'),
  enableLevelOrbit: true,
  accessValidity: readAccessValidityMetadata(document),
  ...(geometryUnit ? { geometryUnit } : {}),
});

const panel = document.querySelector('.viewer-review-panel');
if (panel) {
  panel.setAttribute('aria-label', '共享视点');
  const heading = panel.querySelector('header strong');
  if (heading) heading.textContent = '共享视点';
  const name = panel.querySelector('input[maxlength]');
  if (name) {
    name.placeholder = '视点名称';
    name.setAttribute('aria-label', '视点名称');
  }
  const firstLabel = panel.querySelector('label');
  if (firstLabel) firstLabel.hidden = true;
  for (const button of panel.querySelectorAll('.viewer-review-row button')) {
    if (button.textContent === '刷新') button.dataset.refreshViewpoints = '';
    if (button.textContent === '截图批注') button.hidden = true;
  }
}

const viewReset = attachViewReset({ document, viewer, initialSnapshot: context?.initialSnapshot });
const sectionFloating = attachSectionFloating(document);
branchTools = review ? attachBranchTools({ document, viewer, review, isBranch }) : null;

if (context) {
  await viewer.ready;
  const kicker = document.querySelector('.model-kicker');
  if (kicker && context.name) {
    kicker.hidden = false;
    kicker.textContent = `共享视点 · ${context.name}`;
  }
  if (document.documentElement.dataset.viewerReady === 'true') {
    try {
      await viewer.restoreViewpoint(context.initialSnapshot);
    } catch {
      const statusEl = document.querySelector('[role="status"].status, .viewer-footer .status');
      if (statusEl) statusEl.textContent = '分支模型已加载，初始视角恢复失败';
    }
  }
}

window.addEventListener('pagehide', event => {
  if (!event.persisted) {
    branchTools?.dispose();
    sectionFloating.dispose();
    viewReset.dispose();
    review?.account.dispose?.();
    void viewer.dispose();
  }
}, { once: true });
