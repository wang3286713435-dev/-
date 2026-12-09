import {opacityControlMarkup} from './viewer-opacity-control.mjs';
/** Fixed shared markup; model/user data is assigned with textContent after mount. */
export function renderViewerShell(root, { sample = false, title = '模型预览', showLevelOrbitHint = false } = {}) {
  root.innerHTML = `
    <section class="viewer-card" aria-label="BIM 模型预览">
      <header class="model-header">
        <div class="model-heading"><p class="model-kicker"></p><h1 id="model-title"></h1></div>
        <div class="viewer-metadata" aria-live="polite"><span><b id="component-count">—</b> 构件</span><span><b id="geometry-size">—</b></span><span id="revision-label">固定版本</span></div>
      </header>
      <div id="viewer-toolbar" class="toolbar viewer-toolbar" role="toolbar" aria-label="模型查看工具">
        <button id="component-tree-toggle" class="viewer-toolbar__button" type="button" aria-label="构件树" title="构件树" aria-controls="component-tree-panel" aria-expanded="false" hidden><span class="viewer-toolbar__icon" data-icon="tree" aria-hidden="true"></span><span class="viewer-toolbar__label">构件树</span></button>
        <button id="sections-toggle" class="viewer-toolbar__button" type="button" aria-label="截面工具" title="截面工具" aria-expanded="false" aria-pressed="false" aria-controls="section-menu" aria-haspopup="dialog"><span class="viewer-toolbar__icon" data-icon="sections" aria-hidden="true"></span><span class="viewer-toolbar__label">截面</span></button>
        <button id="fit" class="viewer-toolbar__button" type="button" aria-label="全览" title="全览"><span class="viewer-toolbar__icon" data-icon="fit" aria-hidden="true"></span><span class="viewer-toolbar__label">全览</span></button>
        <button id="roam-toggle" class="viewer-toolbar__button" type="button" aria-label="漫游" title="漫游" aria-pressed="false" disabled><span class="viewer-toolbar__icon" data-icon="roam" aria-hidden="true"></span><span class="viewer-toolbar__label">漫游</span></button>
        <button id="explode-toggle" class="viewer-toolbar__button" type="button" aria-label="构件展开" title="构件展开" aria-expanded="false" aria-pressed="false" aria-controls="explode-panel" aria-haspopup="dialog"><span class="viewer-toolbar__icon" data-icon="explode" aria-hidden="true"></span><span class="viewer-toolbar__label">展开</span></button>
        <button id="fullscreen" class="viewer-toolbar__button" type="button" aria-label="全屏查看" title="全屏查看" aria-pressed="false"><span class="viewer-toolbar__icon" data-icon="fullscreen" aria-hidden="true"></span><span class="viewer-toolbar__label">全屏</span></button>
        <button id="tools-toggle" class="viewer-toolbar__button" type="button" aria-label="查看器设置" title="查看器设置" aria-expanded="false" aria-pressed="false" aria-controls="extra-tools" aria-haspopup="dialog"><span class="viewer-toolbar__icon" data-icon="settings" aria-hidden="true"></span><span class="viewer-toolbar__label">设置</span></button>
      </div>
      <div id="viewer-workspace" class="viewer-workspace">
<aside id="component-tree-panel" class="component-panel component-tree-panel" aria-labelledby="component-tree-title" aria-busy="false" hidden>
              <header class="component-panel__header">
                <h2 id="component-tree-title">构件树</h2>
                <button id="component-tree-close" type="button" aria-label="关闭构件树">关闭</button>
              </header>
              <div class="component-tree-search">
                <label for="component-tree-search">查找构件</label>
                <input id="component-tree-search" type="search" placeholder="名称、IFC 类型或来源标识" maxlength="256" autocomplete="off" />
              </div>
              <p id="component-tree-status" class="component-panel__status" role="status" aria-live="polite"></p>
              <ul id="component-tree-list" class="component-tree-list" role="tree" aria-label="模型构件"></ul>
              <div id="component-tree-pagination" class="component-panel__pagination" aria-label="构件树分页"></div>
              <footer class="component-panel__actions">
                <button id="component-tree-retry" type="button" hidden>重试构件树</button>
              </footer>
            </aside>
<div class="stage-wrap">
        <canvas id="stage" aria-label="三维模型，单指旋转，双指缩放和平移${showLevelOrbitHint ? '，双指扭转可保持俯仰角左右绕看' : ''}，短按选择构件" tabindex="0"></canvas>
        <div id="loading" class="loading" role="status" aria-live="polite">
          <div class="spinner" aria-hidden="true"></div><strong id="loading-title">正在打开模型</strong>
          <strong id="progress-phase">正在建立安全会话</strong><span id="progress">正在准备轻量化产物…</span><progress id="progress-bar" max="10000" aria-label="模型加载进度"></progress>
          <button id="retry" type="button" hidden>重新加载</button>
        </div>
        <aside id="section-menu" class="viewer-toolbar-panel" data-toolbar-panel="sections" role="dialog" aria-modal="false" aria-labelledby="section-menu-title" tabindex="-1" hidden>
          <div class="viewer-toolbar-panel__heading"><h2 id="section-menu-title">建筑剖切</h2><button id="close-sections" class="viewer-toolbar-panel__close" type="button" aria-label="关闭截面工具">×</button></div>
          <fieldset class="section-actions"><legend>建筑剖切</legend>
            <button id="section-x" type="button">添加 X 截面</button><button id="section-y" type="button">添加 Y 截面</button><button id="section-z" type="button">添加 Z 截面</button>
            <button id="section-box" type="button">添加剖面框</button><button id="section-line" type="button" aria-pressed="false">划线剖面</button>
          </fieldset>
          <p class="viewer-toolbar-panel__hint">选择截面后，拖动箭头或使用滑块调整位置。</p>
        </aside>
        <aside id="explode-panel" class="viewer-toolbar-panel" data-toolbar-panel="explode" role="dialog" aria-modal="false" aria-labelledby="explode-panel-title" tabindex="-1" hidden>
          <div class="viewer-toolbar-panel__heading"><h2 id="explode-panel-title">构件展开</h2><button id="close-explode" class="viewer-toolbar-panel__close" type="button" aria-label="关闭构件展开">×</button></div>
          <div class="explode-control"><label for="explode">构件展开</label><input id="explode" type="range" min="0" max="100" value="0" disabled aria-describedby="explode-hint" /><output id="explode-value">0%</output></div>
          <p id="explode-hint" class="viewer-toolbar-panel__hint" hidden></p>
        </aside>
        <aside id="extra-tools" class="extra-tools viewer-toolbar-panel" data-toolbar-panel="settings" role="dialog" aria-modal="false" aria-labelledby="viewer-settings-title" tabindex="-1" hidden>
          <div class="viewer-toolbar-panel__heading"><h2 id="viewer-settings-title">查看器设置</h2><button id="close-tools" class="viewer-toolbar-panel__close" type="button" aria-label="关闭查看器设置">×</button></div>
          <button id="colors-toggle" type="button" aria-controls="color-panel" aria-expanded="false">构件配色</button>
          <button id="restore" type="button">恢复全部构件</button>
          <label class="viewer-quality-setting" for="viewer-quality"><span>画质</span>
            <select id="viewer-quality" aria-describedby="viewer-quality-status"><option value="smooth">流畅</option><option value="ambient">接触阴影</option></select>
          </label>
          <p id="viewer-quality-status" class="viewer-toolbar-panel__hint" role="status" hidden></p>
          <label class="viewer-inertia-setting" for="viewer-inertia"><span>惯性</span><input id="viewer-inertia" type="checkbox" aria-describedby="viewer-inertia-state" /></label>
          <p id="viewer-inertia-state" role="status">关闭：松手立即停止</p>
          <p id="viewer-access-validity" class="viewer-access-validity" role="timer" aria-live="off" hidden></p>
          <p class="viewer-toolbar-panel__hint">${showLevelOrbitHint ? '双指捏合缩放，一起拖动平移。扭动两指，以画面中心左右绕看，俯仰角保持不变。' : '单指旋转，双指缩放或平移，短按构件查看操作。'}</p>
        </aside>
        <aside id="color-panel" class="color-panel" aria-labelledby="color-panel-title" hidden>
          <header class="color-panel__header"><div><p class="color-panel__eyebrow">显示设置</p><h2 id="color-panel-title">构件颜色</h2></div><button id="close-colors" type="button" aria-label="关闭构件颜色面板">关闭</button></header>
          <p class="color-panel__intro">按 IFC 构件类型着色，只调整当前浏览器的显示。</p>
          <div class="color-settings-scroll">
          <div class="selection-color-row color-row"><input id="selection-color" class="color-input" type="color" value="#FFD400" aria-label="选中构件高亮颜色" /><span><span class="color-row__name">选中高亮</span><span id="selection-color-value" class="color-row__meta">#FFD400</span></span><button id="reset-selection-color" type="button" class="color-row__reset">恢复</button></div>
          ${opacityControlMarkup({id:'selection-opacity',label:'选中高亮不透明度',summary:'选中高亮不透明度'})}
          ${opacityControlMarkup({id:'model-opacity',label:'整体不透明度上限',summary:'整体不透明度上限'})}
          <div id="color-list" class="color-list"></div></div><footer class="color-panel__footer"><button id="reset-colors" type="button">恢复默认颜色</button></footer>
        </aside>
      </div>
      <aside id="component-details-panel" class="component-panel component-details-panel" aria-labelledby="component-details-title" aria-busy="false" hidden>
              <button id="component-details-drag-handle" class="component-details-drag-handle" type="button" aria-label="展开构件详情" aria-expanded="false" aria-controls="component-details-content"></button>
              <header class="component-panel__header">
                <h2 id="component-details-title">构件详情</h2>
                <button id="component-details-close" type="button" aria-label="关闭构件详情">关闭</button>
              </header>
              <p id="component-details-summary-meta" class="component-details-summary-meta"></p>
              <div id="component-mobile-actions" class="viewer-mobile-actions"></div>
              <p id="component-details-status" class="component-panel__status" role="status" aria-live="polite"></p>
              <div id="component-details-content" class="component-details-content"></div>
              <footer class="component-panel__actions">
                <button id="component-reveal" type="button" hidden>显示并定位</button>
                <button id="component-detail-retry" type="button" hidden>重试属性</button>
              </footer>
            </aside>
</div>
<footer class="viewer-footer"><div id="status" class="status" role="status" aria-live="polite">正在初始化 Viewer</div><p class="gesture-card">单指旋转 · 双指缩放/平移${showLevelOrbitHint ? '/水平绕看' : ''} · 短按选构件</p></footer>
    </section>`;
  root.querySelector('#model-title').textContent = title;
  root.querySelector('#model-title').title = title;
  root.querySelector('.model-kicker').textContent = sample ? '独立模型预览 · 本次转换产物' : '工程模型 · 固定版本';
}

export function revealFocusedMobileCanvas({ mobile, componentPanels, canvas }) {
  if (!mobile) return;
  componentPanels.collapseDetails?.();
  if (!componentPanels.isTreeOpen?.()) canvas.focus({ preventScroll: true });
}
