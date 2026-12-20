import { createViewerMobileDetailSheet } from './viewer-mobile-detail-sheet.mjs';
import {
  cleanComponentDisplayName,
  extractEngineeringHighlights,
  formatEngineeringValue,
  localizeIfcClass,
  sortPropertyGroups,
} from './viewer-engineering-details.mjs';

/** Presentation only. The caller derives visibility from server-granted actions. */
export function createComponentPanels({ document = globalThis.document, root = document,
  data = null, canViewTree = false, canViewProperties = false, canViewModel = false,
  onSelect = () => {}, onFocus = () => {}, onReveal = () => {}, onRetry = () => {}, onGroupAction = () => {},
  getBaseColor = () => null, onTreeToggle = () => {}, onOpenPanel = null, onDetailsChange = () => {},
  onFloorFilterChange = () => {} } = {}) {
  const get = (id) => {
    const element = root?.querySelector(`#${id}`);
    if (!element) throw new Error(`Viewer component markup missing: ${id}`);
    return element;
  };
  const treePanel = get('component-tree-panel');
  const treeToggle = get('component-tree-toggle');
  const detailsPanel = get('component-details-panel');
  const treeList = get('component-tree-list');
  const treePagination = get('component-tree-pagination');
  const treeSearch = get('component-tree-search');
  const treeStatus = get('component-tree-status');
  const detailContent = get('component-details-content');
  const detailStatus = get('component-details-status');
  const detailReveal = get('component-reveal');
  const detailRetry = get('component-detail-retry');
  const treeRetry = get('component-tree-retry');
  const detailTitle = root.querySelector('#component-details-title');
  const detailSummary = root.querySelector('#component-details-summary-meta');
  const detailHandle = root.querySelector('#component-details-drag-handle');
  const desktopDetailTitle = detailTitle?.textContent || '构件详情';
  const cleanups = [];
  const listen = (element, type, callback) => {
    element.addEventListener(type, callback);
    cleanups.push(() => element.removeEventListener(type, callback));
  };
  const expanded = new Set();
  let browseMode = 'category', floorId = '', systemId = '', sourceKey = '';
  const getBrowseFilters = () => Object.freeze({ mode: browseMode, floorId, systemId, ...(sourceKey ? { sourceKey } : {}) });
  const notifyFloorFilter = () => {
    const scope = data?.getBrowseFilterLocalIds ? { sourceKey, systemId, mode: browseMode } : {};
    if (!disposed && (canViewModel || !(floorId || scope.sourceKey || scope.systemId))) {
      onFloorFilterChange(Object.freeze({ floorId, data, modelGeneration, ...scope }));
    }
  };
  let browseData = data?.getBrowseView?.() ?? data;
  let hiddenLocalIds = new Set();
  let menuNodeId = null;
  const narrowMedia = document.defaultView?.matchMedia?.('(max-width: 900px), (pointer: coarse)');
  let treeOpen = canViewTree && !narrowMedia?.matches;
  let pageIndex = 0;
  let disposed = false;
  let selected = null;
  let multiSelection = null;
  const rowSelected = stableId => multiSelection ? multiSelection.ids.has(stableId) : selected?.stableId === stableId;
  const syncTreeSelection = () => {
    if (multiSelection) treeList.setAttribute('aria-multiselectable','true');
    else treeList.removeAttribute('aria-multiselectable');
    for (const row of treeList.children) if (row.dataset.stableId) row.setAttribute('aria-selected',rowSelected(row.dataset.stableId));
  };
  let detail = null;
  let detailsOpen = false;
  let sheetExpanded = false;
  let lastDetailsNotice = null;
  let sheetController = null, sheetDragging = false, sheetTravel = 260, sheetDragTravel = 260;
  let roaming = false, detailsClosing = false, detailsCloseTimer = null, detailsCloseGeneration = 0;
  const clearCloseAnimation = () => {
    detailsCloseGeneration++;
    if(detailsCloseTimer!==null)(document.defaultView?.clearTimeout?.bind(document.defaultView)??clearTimeout)(detailsCloseTimer);
    detailsCloseTimer=null;detailsClosing=false;delete detailsPanel.dataset.sheetClosing;
  };
  let focusedId = null;
  let query = '';
  let modelGeneration = 0;
  let selectedHidden = false;
  let detailLoading = false;
  let treeLoading = false;
  let detailError = null;
  let treeError = null;
  let detailResolved = false;
  let propertyPage = 0;
  let searchPage = null;
  let searchPending = false;
  let searchError = null;
  let searchGeneration = 0;
  let searchController = null;
  let treeRowsCache = null;
  let colorView = browseData;
  const colorMembers = new Map(), colorValues = new Map(), colorSummaries = new Map(), rowSwatches = new Map();
  const invalidateColors = (members = false) => {
    colorValues.clear(); colorSummaries.clear();
    if (members) { colorMembers.clear(); colorView = browseData; }
  };
  const localIdsFor = (node) => {
    if (colorView !== browseData) invalidateColors(true);
    if (!colorMembers.has(node.nodeId)) {
      const source = node.kind === 'component' ? data?.getComponent?.(node.stableId)?.localIds
        : browseData?.groupLocalIds?.(node.nodeId);
      colorMembers.set(node.nodeId, Object.freeze([...new Set(source ?? [])]
        .filter(id => Number.isSafeInteger(id) && id > 0).sort((a,b) => a-b)));
    }
    return colorMembers.get(node.nodeId);
  };
  const colorSummaryFor = (node) => {
    const ids = localIdsFor(node);
    if (colorSummaries.has(node.nodeId)) return colorSummaries.get(node.nodeId);
    const colors = new Set(); let unknown = !ids.length;
    for (const id of ids) {
      if (!colorValues.has(id)) {
        let color = null;
        try { const value = getBaseColor(id); if (typeof value === 'string' && /^#[0-9a-f]{6}$/i.test(value)) color = value.toUpperCase(); }
        catch { /* An unavailable base source is never replaced with a guessed color. */ }
        colorValues.set(id, color);
      }
      const color = colorValues.get(id);
      if (color) colors.add(color); else unknown = true;
    }
    const all = [...colors].sort(), shown = all.slice(0,4), state = unknown ? 'pending' : all.length === 1 ? 'solid' : 'mixed';
    const label = unknown ? '模型基色待确认' : state === 'solid' ? `模型基色 ${all[0]}`
      : `混合基色，${all.length} 种颜色：${shown.join('、')}${all.length > shown.length ? '等' : ''}`;
    const fill = state === 'pending' ? null : state === 'solid' ? all[0]
      : `linear-gradient(135deg, ${shown.flatMap((color,index) => [`${color} ${index*100/shown.length}%`, `${color} ${(index+1)*100/shown.length}%`]).join(', ')})`;
    const summary = { state, label, fill, count: all.length }; colorSummaries.set(node.nodeId, summary); return summary;
  };
  const paintSwatch = (node, element) => {
    const summary = colorSummaryFor(node);
    element.dataset.colorState = summary.state; element.dataset.colorCount = String(summary.count);
    element.setAttribute('aria-label', summary.label); element.setAttribute('title', summary.label);
    if (summary.fill) element.style?.setProperty('--component-swatch-fill', summary.fill);
    else element.style?.removeProperty('--component-swatch-fill');
  };
  const usesAsyncSearch = () => Boolean(query && browseData && canViewTree && typeof browseData.searchAsync === 'function');
  const cancelSearch = () => {
    searchGeneration++;
    searchController?.abort();
    searchController = null;
    searchPage = null;
    searchPending = false;
    searchError = null;
  };
  const create = (tag, text) => {
    const element = document.createElement(tag);
    if (text !== undefined) {
      const value = String(text);
      element.textContent = value.length > 16_384 ? `${value.slice(0, 16_384)}（内容过长，已截断显示）` : value;
    }
    return element;
  };
  const browseControls = create('div'); browseControls.setAttribute('id', 'component-tree-controls');
  browseControls.classList.add('component-tree-controls');
  treeSearch.parentNode?.append(browseControls);
  const controlCleanups = [];
  let resetFilters, systemHint, filterFooter;
  const updateBrowseSummary = () => {
    if (resetFilters) resetFilters.hidden = !(floorId || systemId || sourceKey);
    if (systemHint) {
      systemHint.hidden = true;
      systemHint.textContent = '';
    }
    if (filterFooter) filterFooter.hidden = resetFilters.hidden && (!systemHint || systemHint.hidden);
  };
  const updateBrowse = () => {
    browseData?.clearSearch?.(); cancelSearch();
    browseData = data?.getBrowseView?.(getBrowseFilters()) ?? data;
    updateBrowseSummary();
    invalidateColors(true);
    treeRowsCache = null; pageIndex = 0; focusedId = null; menuNodeId = null; expanded.clear();
    if (usesAsyncSearch()) void loadSearchPage(); else renderTree();
  };
  const configureBrowseControls = () => {
    controlCleanups.splice(0).forEach(cleanup => cleanup());
    resetFilters = null; systemHint = null; filterFooter = null;
    browseControls.replaceChildren(); browseControls.hidden = !canViewTree || !data?.getBrowseView;
    treePanel.classList.toggle('is-category-browser', !browseControls.hidden);
    if (browseControls.hidden) return;
    const generation = modelGeneration;
    const bind = (element, type, callback) => { const guarded = event => { if (!disposed && generation === modelGeneration && canViewTree) callback(event); };
      element.addEventListener(type, guarded); controlCleanups.push(() => element.removeEventListener(type, guarded)); };
    const select = (id, label, items, value, changed) => {
      const wrapper = create('label'); wrapper.classList.add('component-tree-controls__field'); wrapper.dataset.control = id;
      const input = create('select'); input.setAttribute('id', id); input.setAttribute('aria-label', label);
      for (const item of items) { const option = create('option', item.name); option.value = String(item.id); input.append(option); }
      input.value = String(value); wrapper.append(create('span', label), input); browseControls.append(wrapper);
      bind(input, 'change', () => { changed(input.value); updateBrowse();
        if (id === 'component-floor-filter' || data?.getBrowseFilterLocalIds && id !== 'component-browse-mode') notifyFloorFilter();
      }); return input;
    };
    select('component-browse-mode', '浏览方式', [{ id: 'category', name: '按类别与类型' },
      ...(data.state === 'spatial' ? [{ id: 'spatial', name: data.floorOptions?.length ? '按楼层浏览' : '按空间层级' }] : [])], browseMode,
      value => { browseMode = value === 'spatial' ? 'spatial' : 'category'; });
    if (data.sourceOptions?.length > 1) select('component-source-filter', '专业', [{ id: '', name: '全部专业' },
      ...data.sourceOptions], sourceKey, value => { sourceKey = value; });
    if (data.floorOptions?.length) select('component-floor-filter', '楼层', [{ id: '', name: '全部楼层' },
      ...data.floorOptions.map(item => ({ id: item.id, name: `${item.name}（${item.count}）` })),
      ...(data.hasUnassignedFloor ? [{ id: 'unassigned', name: '未分配楼层' }] : [])], floorId, value => { floorId = value; });
    if (data.systemOptions?.length) select('component-system-filter', '系统', [{ id: '', name: '全部系统' },
      ...data.systemOptions.map(item => ({ id: item.id, name: `${item.name}（${item.count}）` })),
      ...(data.hasUnassignedSystem ? [{ id: 'unassigned', name: '未分配系统' }] : [])], systemId,
      value => {
        if (value === '' || value === 'unassigned') systemId = value;
        else {
          const option = data.systemOptions.find(option => String(option.id) === value);
          if (option) systemId = option.id;
        }
      });
    const actions = create('div'); actions.classList.add('component-tree-controls__actions');
    const expand = create('button', '展开'); expand.type = 'button'; expand.setAttribute('id', 'component-tree-expand'); expand.setAttribute('aria-label', '展开第一层分组');
    const collapse = create('button', '收起'); collapse.type = 'button'; collapse.setAttribute('id', 'component-tree-collapse'); collapse.setAttribute('aria-label', '收起全部分组');
    bind(expand, 'click', () => { for (const node of readPages(options => browseData.getRoots(options))) expanded.add(node.nodeId);
      treeRowsCache = null; renderTree(); });
    bind(collapse, 'click', () => { expanded.clear(); menuNodeId = null; treeRowsCache = null; pageIndex = 0; renderTree(); });
    actions.append(expand, collapse); browseControls.append(actions);
    if (data.getBrowseFilterLocalIds) {
      filterFooter = create('div'); filterFooter.classList.add('component-tree-controls__filter-footer');
      resetFilters = create('button', '清除筛选'); resetFilters.type = 'button';
      resetFilters.setAttribute('id', 'component-clear-filters');
      bind(resetFilters, 'click', () => {
        floorId = ''; systemId = ''; sourceKey = '';
        configureBrowseControls(); updateBrowse(); notifyFloorFilter();
        (browseControls.querySelector('#component-source-filter') ?? browseControls.querySelector('#component-floor-filter')
          ?? browseControls.querySelector('#component-system-filter'))?.focus?.();
      });
      if (data.sourceOptions?.length) {
        systemHint = create('span'); systemHint.classList.add('component-tree-controls__system-hint');
        filterFooter.append(systemHint);
      }
      filterFooter.append(resetFilters); browseControls.append(filterFooter); updateBrowseSummary();
    }
  };
  const setBrowseFilters = ({ floorId: nextFloor = '', systemId: nextSystem = '', sourceKey: nextSource = '' } = {}) => {
    if (disposed || !data) throw new Error('构件树尚未就绪');
    if (nextFloor !== '' && nextFloor !== 'unassigned' && !data.floorOptions?.some(option => option.id === nextFloor)) throw new Error('楼层在当前模型不可用');
    if (nextSystem !== '' && nextSystem !== 'unassigned' && !data.systemOptions?.some(option => option.id === nextSystem)) throw new Error('系统在当前模型不可用');
    if (nextSource !== '' && !data.sourceOptions?.some(option => option.id === nextSource)) throw new Error('专业在当前模型不可用');
    floorId = nextFloor; systemId = nextSystem; sourceKey = nextSource;
    configureBrowseControls(); updateBrowse(); return true;
  };
  const isMobileSheet = () => Boolean(narrowMedia?.matches && detailHandle);
  const syncDetailsPresentation = () => {
    const mobile = Boolean(narrowMedia?.matches), sheet = isMobileSheet();
    detailsPanel.dataset.mobileSheet = String(sheet);
    detailsPanel.dataset.sheetState = detailsClosing ? 'closing' : sheetExpanded ? 'expanded' : 'summary';
    detailsPanel.dataset.roaming = String(roaming);
    detailContent.hidden = sheet && !sheetExpanded && !sheetDragging;
    if (detailTitle) detailTitle.textContent = multiSelection?.label ?? (mobile && selected
      ? cleanComponentDisplayName(detail?.name ?? selected.name, selected.ifcClass).title : desktopDetailTitle);
    if (detailSummary) {
      detailSummary.hidden = !mobile || !selected;
      detailSummary.textContent = multiSelection?'隐藏和淡化隔离将应用于全部已选构件':selected ? `${selected.source?`${selected.source.modelName} · `:''}${localizeIfcClass(selected.ifcClass)}${detailError ? ' · 属性读取失败，展开重试' : detailLoading ? ' · 加载中…' : ''}` : '';
    }
    if (detailHandle) {
      detailHandle.hidden = !sheet;
      detailHandle.disabled = !sheet || !canViewProperties || !selected || !detailsOpen || detailsClosing;
      detailHandle.setAttribute('aria-controls', 'component-details-content');
      detailHandle.setAttribute('aria-expanded', sheet && sheetExpanded);
      detailHandle.setAttribute('aria-label', roaming ? '上拖展开构件详情，下拖关闭' : sheetExpanded ? '向下拖动收起构件详情' : '向上拖动展开构件详情');
    }
    if (!sheet || detailsPanel.hidden) detailsPanel.style?.removeProperty('transform');
    else if (!sheetDragging && !detailsClosing) {
      sheetTravel = measureSheetTravel();
      detailsPanel.style?.setProperty('transform', `translate3d(0, ${sheetExpanded ? 0 : sheetTravel}px, 0)`);
    }
  };
  const notifyDetailsChange = () => {
    const next = { open: !detailsPanel.hidden && !detailsClosing, expanded: isMobileSheet() && sheetExpanded, mobile: Boolean(narrowMedia?.matches) };
    const key = JSON.stringify(next);
    if (key !== lastDetailsNotice) { lastDetailsNotice = key; onDetailsChange(next); }
  };
  const expandDetails = (expanded) => {
    if (disposed || !isMobileSheet() || !detailsOpen || !selected || !canViewProperties) return;
    sheetExpanded = Boolean(expanded); syncDetailsPresentation(); notifyDetailsChange();
  };
  function measureSheetTravel() {
    // Read layout once at a gesture boundary; pointer moves only write transform.
    const rect = detailsPanel.getBoundingClientRect?.();
    const space = detailsPanel.parentNode?.getBoundingClientRect?.().height || document.defaultView?.innerHeight || 600;
    const height = rect?.height || space * .7;
    let bottom = 0;
    for (const element of [detailHandle, detailsPanel.querySelector('.component-panel__header'), detailSummary, root.querySelector('#component-mobile-actions')]) {
      if (!element || element.hidden) continue;
      const bounds = element.getBoundingClientRect?.();
      if (bounds?.height > 0) bottom = Math.max(bottom, bounds.bottom - rect.top);
    }
    const style = document.defaultView?.getComputedStyle?.(detailsPanel);
    const padding = parseFloat(style?.paddingBottom) || 8;
    const summary = Math.min(height, space * .47, bottom ? bottom + padding + 2 : 160);
    return Math.max(1, height - summary);
  }
  const sheetHeight = () => detailsPanel.getBoundingClientRect?.().height || (detailsPanel.parentNode?.getBoundingClientRect?.().height || document.defaultView?.innerHeight || 600)*.7;
  const finishSheetDrag = () => sheetController?.cancel();
  if (detailHandle) {
    sheetController = createViewerMobileDetailSheet({handle:detailHandle,document,
      getState() {
        const enabled = !disposed && !detailsClosing && isMobileSheet() && detailsOpen && !!selected && canViewProperties;
        if (enabled) sheetTravel = measureSheetTravel();
        sheetDragTravel=roaming?sheetHeight():sheetTravel;
        return {enabled,expanded:sheetExpanded,travel:sheetDragTravel,...(roaming?{dismissible:true,initialProgress:sheetExpanded?1:Math.max(0,1-sheetTravel/sheetDragTravel)}:{})};
      },
      onProgress(progress) {
        if (disposed) return;
        sheetDragging = true;
        detailsPanel.dataset.sheetDragging = 'true';
        detailHandle.dataset.dragging = 'true';
        detailContent.hidden = false;
        detailsPanel.style?.setProperty('transform', `translate3d(0, ${(1-progress)*sheetDragTravel}px, 0)`);
      },
      onSettle(next, metadata) {
        if (disposed) return;
        sheetDragging = false;
        delete detailsPanel.dataset.sheetDragging; delete detailHandle.dataset.dragging;
        if(metadata.dismissed)closeDetails({restoreFocus:false,animate:true});
        else expandDetails(next);
      },
    });
    const resized = () => { finishSheetDrag(); syncDetailsPresentation(); };
    if (document.defaultView?.addEventListener) listen(document.defaultView,'resize',resized);
    if (document.defaultView?.visualViewport?.addEventListener) listen(document.defaultView.visualViewport,'resize',resized);
  }
  const renderDetails = () => {
    detailsPanel.hidden = !canViewProperties || (!detailsClosing && (Boolean(narrowMedia?.matches) || roaming) && (!selected || !detailsOpen));
    get('component-details-close').hidden = !narrowMedia?.matches && !roaming;
    syncDetailsPresentation();
    detailContent.replaceChildren();
    detailStatus.textContent = '';
    detailsPanel.setAttribute('aria-busy', detailLoading);
    detailRetry.hidden = !detailError || !selected;
    detailReveal.hidden = !selected || !selectedHidden;
    if (!canViewProperties || !selected) {
      if (canViewProperties && !narrowMedia?.matches) detailStatus.textContent = '未选中构件';
      return;
    }
    if(multiSelection){
      detailsPanel.setAttribute('aria-busy','false');detailRetry.hidden=true;detailReveal.hidden=true;
      detailStatus.textContent=`已选中 ${multiSelection.ids.size} 个构件；取消多选可查看单个构件详情`;
      return;
    }
    const field = (list, label, value, missing = '未提供') => {
      list.append(create('dt', label), create('dd', value === null || value === undefined || value === '' ? missing : String(value)));
    };
    const ancestors = data?.ancestors(selected.stableId) ?? [];
    const cleanedName = cleanComponentDisplayName(detail?.name ?? selected.name, selected.ifcClass);
    const localizedClass = localizeIfcClass(selected.ifcClass);
    const hero = create('div');
    hero.classList.add('component-details-hero');
    const heroTitle = create('h3', cleanedName.title);
    heroTitle.classList.add('component-details-hero__title');
    if (cleanedName.rawTitle && cleanedName.rawTitle !== cleanedName.title) {
      heroTitle.setAttribute('title', cleanedName.rawTitle);
    }
    const badgeRow = create('div');
    badgeRow.classList.add('component-details-badges');
    const classBadge = create('span', localizedClass);
    classBadge.classList.add('component-details-badge', 'is-primary');
    badgeRow.append(classBadge);
    if (selected.source?.modelName) {
      const sourceBadge = create('span', selected.source.modelName);
      sourceBadge.classList.add('component-details-badge');
      badgeRow.append(sourceBadge);
    }
    hero.append(heroTitle, badgeRow);
    detailContent.append(hero);

    const highlights = extractEngineeringHighlights({ selected, detail, ancestors });
    if (highlights.length) {
      const grid = create('div');
      grid.classList.add('component-details-highlights');
      for (const item of highlights) {
        const card = create('div');
        card.classList.add('component-highlight-card');
        if (item.wide) card.classList.add('is-wide');
        const labelEl = create('span', item.label);
        labelEl.classList.add('component-highlight-card__label');
        const valueEl = create('strong', item.value);
        valueEl.classList.add('component-highlight-card__value');
        valueEl.setAttribute('title', item.value);
        card.append(labelEl, valueEl);
        grid.append(card);
      }
      detailContent.append(grid);
    }

    const appendTechnicalGroup = () => {
      const identifiers = { ...selected.identifiers, ...detail?.identifiers };
      const techGroup = create('details');
      techGroup.classList.add('component-details-group', 'is-technical');
      const techSummary = create('summary', '技术标识与溯源');
      techSummary.classList.add('component-details-group__summary');
      techGroup.append(techSummary);
      const identity = create('dl');
      field(identity, 'IFC 类型', selected.ifcClass);
      field(identity, 'IFC GlobalId / sourceStableId', selected.source?.sourceStableId ?? selected.stableId);
      if (cleanedName.rawTitle && cleanedName.rawTitle !== cleanedName.title) {
        field(identity, '原始构件名', cleanedName.rawTitle);
      }
      if (selected.source) {
        field(identity, '来源专业', selected.source.modelName);
        field(identity, '来源模型', selected.source.fileName);
        field(identity, '来源修订', selected.source.revisionId);
      }
      field(identity, '源系统标识（IFC Tag）', identifiers.sourceCode);
      field(identity, '内部几何 localId', (identifiers.geometryLocalIds ?? selected.localIds ?? []).join(', '));
      field(identity, 'Worker 模型内构件编码', identifiers.workerComponentCode, '未下发');
      field(identity, 'DataHub 文件编码', identifiers.filePlatformCode, '未下发');
      field(identity, '所属层级', ancestors.map((node) => node.name ?? node.ifcClass ?? '未提供名称').join(' / '));
      techGroup.append(identity);
      detailContent.append(techGroup);
    };

    if (detailError) {
      appendTechnicalGroup();
      detailStatus.textContent = detailError;
      return;
    }
    if (detailLoading || !detailResolved) {
      appendTechnicalGroup();
      detailStatus.textContent = '正在读取工程属性…';
      return;
    }
    if (!detail) {
      appendTechnicalGroup();
      detailStatus.textContent = '模型未提供扩展属性';
      return;
    }

    const sortedGroups = [];
    const dimItems = (detail.dimensions ?? [])
      .map((item) => ({
        name: item.name ?? '尺寸',
        value: formatEngineeringValue(item.value, item.unit, { preserveMissingUnit: true }),
      }))
      .filter((item) => item.value !== null);
    if (dimItems.length) {
      sortedGroups.push({ name: '尺寸与几何', items: dimItems.map((item) => ({ name: item.name, value: item.value, unit: null })), priority: 0, defaultOpen: true });
    }
    for (const group of sortPropertyGroups(detail.groups ?? [])) {
      sortedGroups.push(group);
    }

    const propertyRows = [];
    for (const group of sortedGroups) {
      for (const item of group.items) {
        const formatted = group.priority === 0
          ? item.value
          : formatEngineeringValue(item.value, item.unit, { preserveMissingUnit: false });
        if (formatted === null) continue;
        propertyRows.push({
          section: group.name,
          defaultOpen: group.defaultOpen,
          count: group.items.length,
          label: item.name ?? '属性',
          value: formatted,
        });
      }
    }

    propertyPage = Math.min(propertyPage, Math.max(0, Math.ceil(propertyRows.length / 200) - 1));
    let section = null, properties = null;
    for (const row of propertyRows.slice(propertyPage * 200, (propertyPage + 1) * 200)) {
      if (section !== row.section) {
        section = row.section;
        const groupBox = create('details');
        groupBox.classList.add('component-details-group');
        if (row.defaultOpen) {
          groupBox.open = true;
          groupBox.setAttribute('open', '');
        }
        const summary = create('summary');
        summary.classList.add('component-details-group__summary');
        summary.append(create('span', section));
        const countPill = create('span', String(row.count));
        countPill.classList.add('component-details-group__count');
        summary.append(countPill);
        properties = create('dl');
        groupBox.append(summary, properties);
        detailContent.append(groupBox);
      }
      field(properties, row.label, row.value);
    }
    appendTechnicalGroup();

    if (propertyRows.length > 200) {
      const pager = create('nav'); pager.classList.add('component-panel__pagination');
      pager.setAttribute('aria-label', '构件属性分页');
      const currentGeneration = modelGeneration, currentDetail = detail;
      const isCurrent = () => !disposed && currentGeneration === modelGeneration && detail === currentDetail;
      const previous = create('button', '上一页属性'); previous.type = 'button'; previous.disabled = propertyPage === 0;
      const next = create('button', '下一页属性'); next.type = 'button'; next.disabled = (propertyPage + 1) * 200 >= propertyRows.length;
      const turnPage = (delta) => {
        if (!isCurrent()) return;
        propertyPage += delta; renderDetails(); detailContent.scrollTop = 0;
        detailContent.querySelector('button')?.focus();
      };
      previous.addEventListener('click', () => { if (!previous.disabled) turnPage(-1); });
      next.addEventListener('click', () => { if (!next.disabled) turnPage(1); });
      pager.append(previous, create('span', `${propertyPage + 1} / ${Math.ceil(propertyRows.length / 200)}`), next);
      detailContent.append(pager);
    }
  };
  const readPages = (reader) => {
    const result = [];
    let offset = 0;
    for (let page = 0; page < 500; page++) {
      const reply = reader({ offset, limit: 200 });
      result.push(...reply.items);
      if (!reply.hasMore || !Number.isSafeInteger(reply.nextOffset) || reply.nextOffset <= offset) break;
      offset = reply.nextOffset;
    }
    return result;
  };
  const rows = () => {
    if (usesAsyncSearch() && browseData?.hierarchicalSearch) {
      const nodes = new Map(), children = new Map(), roots = [];
      for (const leaf of searchPage?.items ?? []) {
        let parent = null;
        for (const node of [...browseData.ancestors(leaf.stableId, { query }), leaf]) {
          if (!nodes.has(node.nodeId)) { nodes.set(node.nodeId, node); children.set(node.nodeId, []);
            if (parent) children.get(parent).push(node.nodeId); else roots.push(node.nodeId); }
          parent = node.nodeId;
        }
      }
      const result = [];
      const visit = (ids, depth) => ids.forEach((id, siblingIndex) => {
        const node = nodes.get(id); result.push({ node, depth, siblingIndex, siblingCount: ids.length });
        if (node.kind === 'group' && expanded.has(id)) visit(children.get(id), depth + 1);
      });
      visit(roots, 1); return result;
    }
    if (usesAsyncSearch()) return (searchPage?.items ?? []).map((node, index) => ({
      node, depth: 1, siblingIndex: pageIndex * 200 + index, siblingCount: searchPage.total,
    }));
    if (query && browseData && canViewTree) return readPages((options) => browseData.search(query, options))
      .map((node, index, items) => ({ node, depth: 1, siblingIndex: index, siblingCount: items.length }));
    if (treeRowsCache) return treeRowsCache;
    const result = [];
    const visit = (nodes, depth) => {
      for (const [siblingIndex, node] of nodes.entries()) {
        result.push({ node, depth, siblingIndex, siblingCount: nodes.length });
        if (depth < 64 && expanded.has(node.nodeId)) {
          visit(readPages((options) => browseData.getChildren(node.nodeId, options)), depth + 1);
        }
      }
    };
    if (browseData && canViewTree) visit(readPages((options) => browseData.getRoots(options)), 1);
    treeRowsCache = result;
    return result;
  };
  const renderTree = () => {
    const asyncSearch = usesAsyncSearch();
    const allRows = rows();
    const totalRows = asyncSearch ? searchPage?.total ?? 0 : allRows.length;
    pageIndex = Math.min(pageIndex, Math.max(0, Math.ceil(totalRows / 200) - 1));
    rowSwatches.clear(); treeList.replaceChildren();syncTreeSelection();
    treePagination.replaceChildren();
    const visibleRows = asyncSearch ? allRows : allRows.slice(pageIndex * 200, (pageIndex + 1) * 200);
    if (!visibleRows.some(({ node }) => node.nodeId === focusedId)) focusedId = visibleRows[0]?.node.nodeId;
    const focusNode = (index) => {
      if (asyncSearch && browseData?.hierarchicalSearch) {
        const next = allRows[Math.max(0, Math.min(index, allRows.length - 1))];
        if (next) { focusedId = next.node.nodeId; renderTree(); [...treeList.children].find(row => row.dataset.nodeId === focusedId)?.focus(); }
        return;
      }
      const absoluteIndex = Math.max(0, Math.min(index, totalRows - 1));
      const nextPage = Math.floor(absoluteIndex / 200);
      if (asyncSearch && nextPage !== pageIndex) {
        void loadSearchPage(nextPage, absoluteIndex);
        return;
      }
      const next = allRows[asyncSearch ? absoluteIndex - pageIndex * 200 : absoluteIndex];
      if (!next) return;
      focusedId = next.node.nodeId;
      pageIndex = nextPage;
      renderTree();
      [...treeList.children].find((item) => item.dataset.nodeId === focusedId)?.focus();
    };
    const toggleGroup = (node) => {
      expanded.has(node.nodeId) ? expanded.delete(node.nodeId) : expanded.add(node.nodeId);
      treeRowsCache = null;
      focusedId = node.nodeId;
      renderTree();
      [...treeList.children].find((item) => item.dataset.nodeId === focusedId)?.focus();
    };
    for (const { node, depth, siblingIndex, siblingCount } of visibleRows) {
      const rowGeneration = modelGeneration, rowSearchGeneration = searchGeneration;
      const isCurrent = () => !disposed && rowGeneration === modelGeneration
        && rowSearchGeneration === searchGeneration && canViewTree;
      const modern = Boolean(data?.getBrowseView);
      const row = create('li');
      const swatch = create('span'); swatch.classList.add('component-tree-swatch'); swatch.setAttribute('role', 'img');
      paintSwatch(node, swatch); rowSwatches.set(node.nodeId, { node, element: swatch }); row.append(swatch);
      if (modern) {
        row.classList.add('component-tree-row');
        if (node.groupKind) row.dataset.groupKind = node.groupKind;
        const copy = create('span'); copy.classList.add('component-tree-row__copy');
        copy.append(create('span', node.name ?? node.ifcClass ?? '未提供名称'));
        if (node.familyName && !node.name?.includes(node.familyName)) { const family = create('small', node.familyName); family.classList.add('component-tree-row__family'); copy.append(family); }
        row.append(copy);
        if (node.kind === 'group') { const count = create('span', node.matchCount ?? node.componentCount ?? node.childCount ?? 0);
          count.classList.add('component-tree-row__count'); row.dataset.componentCount = String(node.componentCount ?? 0);
          count.setAttribute('title', `${node.componentCount ?? node.childCount ?? 0} 个构件${node.typeCount ? ` · ${node.typeCount} 个类型` : ''}`); row.append(count); }
      } else row.append(create('span', node.name ?? node.ifcClass ?? '未提供名称'));
      row.dataset.nodeId = node.nodeId;
      if (node.stableId) row.dataset.stableId = node.stableId;
      row.style?.setProperty('--component-tree-depth', String(depth - 1));
      row.tabIndex = node.nodeId === focusedId ? 0 : -1;
      row.setAttribute('role', 'treeitem');
      row.setAttribute('aria-level', depth);
      row.setAttribute('aria-posinset', siblingIndex + 1);
      row.setAttribute('aria-setsize', siblingCount);
      if (node.kind === 'group') row.setAttribute('aria-expanded', expanded.has(node.nodeId));
      else row.setAttribute('aria-selected', rowSelected(node.stableId));
      row.addEventListener('click', (event) => {
        if (!isCurrent() || event.detail > 1 || (event.target !== row && event.target?.tagName === 'BUTTON')) return;
        if (node.kind === 'group') {
          toggleGroup(node);
        } else onSelect(node.stableId);
      });
      row.addEventListener('keydown', (event) => {
        if (!isCurrent() || (event.target !== row && event.target?.tagName === 'BUTTON')) return;
        const index = allRows.findIndex((item) => item.node.nodeId === node.nodeId)
          + (asyncSearch && !browseData?.hierarchicalSearch ? pageIndex * 200 : 0);
        if (['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) {
          event.preventDefault();
          focusNode(event.key === 'Home' ? 0 : event.key === 'End' ? (asyncSearch && browseData?.hierarchicalSearch ? allRows.length : totalRows) - 1
            : index + (event.key === 'ArrowDown' ? 1 : -1));
        } else if (event.key === 'ArrowRight') {
          event.preventDefault();
          if (node.kind === 'group' && !expanded.has(node.nodeId)) toggleGroup(node);
          else if (node.kind === 'group') focusNode(index + 1);
        } else if (event.key === 'ArrowLeft') {
          event.preventDefault();
          if (node.kind === 'group' && expanded.has(node.nodeId)) toggleGroup(node);
          else if (!asyncSearch || browseData?.hierarchicalSearch) { let parent = index - 1; while (parent >= 0 && allRows[parent].depth >= depth) parent--;
            if (parent >= 0) focusNode(parent); }
        } else if (event.key === 'Enter' || event.key === ' ') {
          event.preventDefault();
          if (node.kind === 'group') toggleGroup(node);
          else onSelect(node.stableId);
        }
      });
      if (modern && node.kind === 'group' && canViewModel && typeof browseData?.groupLocalIds === 'function') {
        const ids = localIdsFor(node);
        if (ids.length) {
          const hiddenCount = ids.filter(id => hiddenLocalIds.has(id)).length;
          row.dataset.visibility = hiddenCount === ids.length ? 'hidden' : hiddenCount ? 'partial' : 'visible';
          row.dataset.hiddenCount = String(hiddenCount); row.dataset.geometryCount = String(ids.length);
          const invoke = (action, event) => {
            event?.stopPropagation();
            if (!isCurrent() || !canViewModel) return;
            menuNodeId = null;
            onGroupAction({ action, nodeId: node.nodeId, name: node.name, localIds: ids });
            renderTree();
          };
          const eye = create('button', hiddenCount === ids.length ? '显示' : '隐藏');
          eye.type = 'button'; eye.classList.add('component-tree-row__visibility');
          eye.setAttribute('aria-label', `${hiddenCount === ids.length ? '显示' : '隐藏'} ${node.name}（${ids.length} 个几何）`);
          eye.setAttribute('title', hiddenCount ? `${hiddenCount}/${ids.length} 个几何已隐藏` : '隐藏此组');
          eye.addEventListener('click', event => invoke(hiddenCount === ids.length ? 'show' : 'hide', event));
          const more = create('button', '⋯'); more.type = 'button'; more.classList.add('component-tree-row__more');
          more.setAttribute('aria-label', `更多操作 ${node.name}`); more.setAttribute('aria-haspopup', 'menu');
          more.setAttribute('aria-expanded', menuNodeId === node.nodeId);
          more.addEventListener('click', event => { event.stopPropagation(); if (!isCurrent() || !canViewModel) return;
            menuNodeId = menuNodeId === node.nodeId ? null : node.nodeId; renderTree(); });
          row.append(eye, more);
          if (menuNodeId === node.nodeId) {
            const menu = create('div'); menu.classList.add('component-tree-row__menu'); menu.setAttribute('role', 'menu');
            menu.setAttribute('aria-label', `${node.name} 分组操作`);
            for (const [action, label] of [['show','显示此组'],['hide','隐藏此组'],['isolate','仅显示此组']]) {
              const button = create('button', label); button.type = 'button'; button.setAttribute('role', 'menuitem');
              button.addEventListener('click', event => invoke(action, event)); menu.append(button);
            }
            menu.addEventListener('keydown', event => { if (event.key === 'Escape') { event.preventDefault(); event.stopPropagation(); menuNodeId = null; renderTree(); } });
            row.append(menu);
          }
        }
      }
      treeList.append(row);
    }
    if (totalRows > 200) {
      const pagingModelGeneration = modelGeneration, pagingSearchGeneration = searchGeneration;
      const isCurrentPage = () => !disposed && pagingModelGeneration === modelGeneration
        && pagingSearchGeneration === searchGeneration && canViewTree;
      const previous = create('button', '上一页');
      previous.disabled = pageIndex === 0;
      previous.addEventListener('click', () => { if (isCurrentPage() && pageIndex > 0) {
        if (asyncSearch) void loadSearchPage(pageIndex - 1);
        else { pageIndex--; renderTree(); }
      } });
      const next = create('button', '下一页');
      next.disabled = (pageIndex + 1) * 200 >= totalRows;
      next.addEventListener('click', () => { if (isCurrentPage() && !next.disabled) {
        if (asyncSearch) void loadSearchPage(pageIndex + 1);
        else { pageIndex++; renderTree(); }
      } });
      treePagination.append(previous, create('span', `${pageIndex + 1} / ${Math.ceil(totalRows / 200)}`), next);
    }
    treeStatus.textContent = query ? (totalRows ? `找到 ${totalRows} 个构件` : '未找到匹配构件')
      : data?.getBrowseFilterLocalIds && (floorId || systemId || sourceKey)
        ? `符合筛选 ${browseData.componentCount} 个构件`
      : browseData?.state === 'category-types' ? `${browseData.componentCount} 个构件 · 按类别和真实类型浏览` : data?.state === 'type-groups' ? '模型未提供完整空间层级，按 IFC 类型分组' : '';
    if (treeError) treeStatus.textContent = treeError;
    else if (searchError) treeStatus.textContent = searchError;
    else if (searchPending) treeStatus.textContent = '正在搜索构件';
    else if (treeLoading) treeStatus.textContent = '正在读取构件树';
    treePanel.setAttribute('aria-busy', treeLoading || searchPending);
    treeRetry.hidden = !treeError && !searchError;
  };
  const loadSearchPage = async (requestedPage = 0, focusAt = null) => {
    cancelSearch();
    if (!usesAsyncSearch()) { renderTree(); return; }
    const generation = searchGeneration, model = modelGeneration, source = browseData, term = query;
    const controller = new AbortController();
    searchController = controller;
    searchPending = true;
    renderTree();
    const isCurrent = () => !disposed && generation === searchGeneration && model === modelGeneration
      && source === browseData && term === query && canViewTree && !controller.signal.aborted;
    try {
      const reply = await source.searchAsync(term, { offset: requestedPage * 200,
        limit: 200, signal: controller.signal });
      if (!isCurrent()) return;
      if (!reply || !Array.isArray(reply.items) || reply.items.length > 200
        || !Number.isSafeInteger(reply.total) || reply.total < reply.items.length) {
        throw new Error('Invalid component search page');
      }
      searchPage = reply;
      if (source.hierarchicalSearch) for (const node of reply.items) for (const ancestor of source.ancestors(node.stableId)) expanded.add(ancestor.nodeId);
      pageIndex = requestedPage;
      if (focusAt !== null) focusedId = reply.items[focusAt - requestedPage * 200]?.nodeId ?? null;
      searchPending = false;
      renderTree();
      if (focusAt !== null) [...treeList.children].find((row) => row.dataset.nodeId === focusedId)?.focus();
    } catch {
      if (!isCurrent()) return;
      searchPending = false;
      searchError = '构件搜索失败，请重试';
      renderTree();
    }
  };
  const onSearch = () => { if (!disposed) {
    cancelSearch();
    query = treeSearch.value.trim().slice(0, 256); pageIndex = 0;
    if (usesAsyncSearch()) void loadSearchPage();
    else { if (!query) browseData?.clearSearch?.(); renderTree(); }
  } };
  listen(treeSearch, 'input', onSearch);
  const toggleTree = (force, { restoreFocus = false } = {}) => {
    if (disposed || !canViewTree) return;
    const next = typeof force === 'boolean' ? force : !treeOpen, changed = next !== treeOpen;
    treeOpen = next;
    if (treeOpen && narrowMedia?.matches) {
      closeDetails({ restoreFocus: false });
      if (!onOpenPanel) { root.querySelector('#close-colors')?.click?.(); root.querySelector('#close-tools')?.click?.(); }
    }
    if (treeOpen) onOpenPanel?.('tree');
    treePanel.hidden = !treeOpen;
    treeToggle.setAttribute('aria-expanded', treeOpen);
    treeToggle.setAttribute('aria-pressed', treeOpen);
    if (changed) onTreeToggle(treeOpen);
    if (!treeOpen && restoreFocus) treeToggle.focus();
  };
  const closeDetails = ({ restoreFocus = true, animate = false } = {}) => {
    if (disposed) return;
    finishSheetDrag();
    if (!narrowMedia?.matches && !roaming) { renderDetails(); return; }
    const wasOpen = detailsOpen;
    clearCloseAnimation();detailsOpen = false; sheetExpanded = false;
    if(animate && isMobileSheet() && !document.defaultView?.matchMedia?.('(prefers-reduced-motion: reduce)').matches){
      const ticket=detailsCloseGeneration;detailsClosing=true;detailsPanel.dataset.sheetClosing='true';
      detailsPanel.style?.setProperty('transform',`translate3d(0, ${sheetHeight()+12}px, 0)`);
      detailsCloseTimer=(document.defaultView?.setTimeout?.bind(document.defaultView)??setTimeout)(()=>{
        if(disposed||ticket!==detailsCloseGeneration)return;
        detailsCloseTimer=null;detailsClosing=false;delete detailsPanel.dataset.sheetClosing;detailsPanel.hidden=true;syncDetailsPresentation();
      },180);
    }else detailsPanel.hidden = true;
    syncDetailsPresentation();
    if (wasOpen) notifyDetailsChange();
    const selectedRow = [...treeList.children].find((row) => row.dataset.stableId === selected?.stableId);
    if (restoreFocus) (selectedRow ?? root.querySelector('#stage') ?? treeToggle).focus();
  };
  listen(treeToggle, 'click', () => toggleTree());
  listen(get('component-tree-close'), 'click', () => toggleTree(false, { restoreFocus: true }));
  listen(get('component-details-close'), 'click', () => closeDetails());
  listen(treePanel, 'keydown', (event) => { if (event.key === 'Escape') { event.preventDefault(); toggleTree(false, { restoreFocus: true }); } });
  listen(detailsPanel, 'keydown', (event) => { if (event.key === 'Escape') { event.preventDefault(); closeDetails(); } });
  listen(detailReveal, 'click', () => { if (!disposed && canViewProperties && selected && selectedHidden) onReveal(selected.stableId); });
  listen(detailRetry, 'click', () => { if (!disposed && canViewProperties && selected) onRetry('detail'); });
  listen(treeRetry, 'click', () => { if (!disposed && canViewTree) onRetry('tree'); });
  const toolsToggle = root.querySelector('#tools-toggle');
  if (toolsToggle) listen(toolsToggle, 'click', () => {
    if (narrowMedia?.matches) { toggleTree(false); closeDetails({ restoreFocus: false }); }
  });
  const colorsToggle = root.querySelector('#colors-toggle');
  if (colorsToggle) listen(colorsToggle, 'click', () => {
    if (narrowMedia?.matches) { toggleTree(false); closeDetails({ restoreFocus: false }); }
  });
  if (narrowMedia?.addEventListener) {
    const onMedia = () => { finishSheetDrag(); if (narrowMedia.matches) { toggleTree(false); sheetExpanded = false; }
      renderDetails(); notifyDetailsChange(); };
    listen(narrowMedia, 'change', onMedia);
  }
  configureBrowseControls();
  treePanel.hidden = !canViewTree || !treeOpen;
  treeToggle.hidden = !canViewTree;
  treeToggle.setAttribute('aria-expanded', treeOpen);
  treeToggle.setAttribute('aria-pressed', treeOpen);
  detailsPanel.hidden = true;
  renderTree();
  renderDetails();
  return {
    refreshBrowseData(nextData) {
      if (disposed || !data || !nextData?.getBrowseView) return false;
      modelGeneration++;
      data = nextData;
      if (floorId && floorId !== 'unassigned' && !data.floorOptions?.some(option => option.id === floorId)) floorId = '';
      if (systemId && systemId !== 'unassigned' && !data.systemOptions?.some(option => option.id === systemId)) systemId = '';
      if (sourceKey && !data.sourceOptions?.some(option => option.id === sourceKey)) sourceKey = '';
      configureBrowseControls();
      updateBrowse();
      notifyFloorFilter();
      return true;
    },
    setData(nextData, availability = {}) {
      if (disposed) return;
      const hadDetailsOpen = detailsOpen;
      finishSheetDrag();clearCloseAnimation();
      cancelSearch();
      browseData?.clearSearch?.();
      treeRowsCache = null;
      modelGeneration++;
      data = nextData;
      browseMode = 'category'; floorId = ''; systemId = ''; sourceKey = '';
      browseData = data?.getBrowseView?.() ?? data;
      invalidateColors(true);
      canViewModel = availability.canViewModel ?? canViewModel;
      hiddenLocalIds = new Set(); menuNodeId = null;
      canViewTree = availability.canViewTree ?? canViewTree;
      canViewProperties = availability.canViewProperties ?? canViewProperties;
      selected = null; multiSelection = null; detail = null; detailsOpen = false; sheetExpanded = false;
      detailResolved = false; detailError = null; treeError = null;
      propertyPage = 0;
      detailLoading = false; treeLoading = false; selectedHidden = false;
      query = ''; treeSearch.value = ''; pageIndex = 0; focusedId = null; expanded.clear();
      const wasTreeOpen = treeOpen; treeOpen = canViewTree && !narrowMedia?.matches;
      treePanel.hidden = !canViewTree || !treeOpen;
      treeToggle.hidden = !canViewTree;
      treeToggle.setAttribute('aria-expanded', treeOpen);
      treeToggle.setAttribute('aria-pressed', treeOpen);
      if (treeOpen !== wasTreeOpen) onTreeToggle(treeOpen);
      configureBrowseControls();
      renderTree(); renderDetails();
      notifyFloorFilter();
      if (hadDetailsOpen) notifyDetailsChange();
    },
    select(component, { hidden = false } = {}) {
      if (disposed) return;
      multiSelection = null;
      clearCloseAnimation();
      if (selected?.stableId !== component?.stableId) { finishSheetDrag(); sheetExpanded = false; }
      selected = component?.stableId ? component : null;
      detail = null;
      propertyPage = 0;
      detailResolved = false; detailError = null; detailLoading = false;
      selectedHidden = Boolean(hidden);
      if (selected && !hidden && data?.getBrowseView && !data.getBrowseFilterLocalIds && !browseData.hasComponent(selected.stableId)) {
        const hadFloorFilter = Boolean(floorId);
        floorId = ''; systemId = ''; browseData?.clearSearch?.(); cancelSearch();
        browseData = data.getBrowseView({ mode: browseMode }); treeRowsCache = null; configureBrowseControls();
        if (hadFloorFilter) notifyFloorFilter();
      }
      detailsOpen = Boolean(selected);
      if (selected && canViewProperties && narrowMedia?.matches) {
        if (!onOpenPanel) root.querySelector('#close-colors')?.click?.();
      }
      if (selected && canViewProperties) onOpenPanel?.('details');
      const selectedVisible = selected && [...treeList.children]
        .some((row) => row.dataset.stableId === selected.stableId);
      let needsRender = Boolean(query && !selectedVisible);
      if (selected && data && canViewTree && !(query && selectedVisible) && (!browseData.hasComponent || browseData.hasComponent(selected.stableId))) {
        if (query || searchPending) { cancelSearch(); browseData.clearSearch?.(); }
        query = ''; treeSearch.value = '';
        for (const ancestor of browseData.ancestors(selected.stableId)) {
          if (!expanded.has(ancestor.nodeId)) { needsRender = true; treeRowsCache = null; }
          expanded.add(ancestor.nodeId);
        }
        const selectedIndex = rows().findIndex(({ node }) => node.stableId === selected.stableId);
        if (selectedIndex >= 0 && pageIndex !== Math.floor(selectedIndex / 200)) {
          pageIndex = Math.floor(selectedIndex / 200); needsRender = true;
        }
      }
      if (needsRender) renderTree();
      else syncTreeSelection();
      [...treeList.querySelectorAll('[role=treeitem]')].find((row) => row.getAttribute('aria-selected') === 'true')
        ?.scrollIntoView({ block: 'nearest' });
      renderDetails();
      notifyDetailsChange();
    },
    setMultiSelection(stableIds, {label} = {}) {
      if(disposed || !selected || !Array.isArray(stableIds) || !stableIds.length
        || stableIds.length > 500000 || new Set(stableIds).size !== stableIds.length
        || !stableIds.includes(selected.stableId)
        || stableIds.some(id=>typeof id!=='string'||!id||!data?.getComponent?.(id)))return false;
      if(label!==undefined && (typeof label!=='string'||!label.trim()||label.length>1024||/[\u0000-\u001f\u007f]/.test(label)))return false;
      multiSelection={ids:new Set(stableIds),label:label??`${selected.source?.modelName??'模型'} · 已选中 ${stableIds.length} 个构件`};
      syncTreeSelection();syncDetailsPresentation();notifyDetailsChange();return true;
    },
    clearMultiSelection() {
      if(disposed)return false;
      multiSelection=null;syncTreeSelection();syncDetailsPresentation();notifyDetailsChange();return true;
    },
    setDetail(next) {
      if (disposed || !canViewProperties || !selected || (next !== null && next?.stableId !== selected.stableId)) return false;
      detail = next;
      propertyPage = 0;
      detailResolved = true; detailLoading = false; detailError = null;
      renderDetails();
      notifyDetailsChange();
      return true;
    },
    setLoading(panel, value) {
      if (disposed) return;
      if (panel === 'detail') { detailLoading = Boolean(value); renderDetails(); }
      else if (panel === 'tree') { treeLoading = Boolean(value); treeRowsCache = null; renderTree(); }
    },
    setError(panel, message) {
      if (disposed) return;
      const safeMessage = typeof message === 'string' && message.trim() ? message.trim().slice(0, 1024) : null;
      if (panel === 'detail') { detailError = safeMessage; detailLoading = false; renderDetails(); }
      else if (panel === 'tree') { treeError = safeMessage; treeLoading = false; renderTree(); }
    },
    reopenDetails() {
      if (disposed || !canViewProperties || !selected) return false;
      clearCloseAnimation();
      detailsOpen = true;
      onOpenPanel?.('details');
      renderDetails();
      notifyDetailsChange();
      return true;
    },
    getBrowseFilters,
    setBrowseFloor(next) { return setBrowseFilters({ floorId: next }); },
    setBrowseFilters,
    collapseHiddenGroups(stableIds) {
      if(disposed||!canViewTree||!Array.isArray(stableIds)||!browseData?.ancestors)return;
      const candidates=new Map(),covered=new Set();
      for(const stableId of stableIds) {
        const component=data?.getComponent(stableId);
        for(const id of component?.localIds??[])covered.add(id);
        for(const ancestor of browseData.ancestors(stableId))if(ancestor.kind==='group'&&ancestor.groupKind!=='model')candidates.set(ancestor.nodeId,ancestor);
      }
      let focus=null;
      for(const [id,node] of candidates) {
        const ids=localIdsFor(node);
        if(!ids.length||!ids.every(localId=>covered.has(localId)&&hiddenLocalIds.has(localId)))continue;
        expanded.delete(id);focus??=id;
      }
      if(!focus)return;
      menuNodeId=null;treeRowsCache=null;
      // A text search locates one component, not the scope of the bulk action.
      // Return to its real group so the matching Show control remains reachable.
      if(query||searchPending){cancelSearch();browseData.clearSearch?.();query='';treeSearch.value='';}
      const index=rows().findIndex(({node})=>node.nodeId===focus);
      if(index>=0){pageIndex=Math.floor(index/200);focusedId=focus;}
      renderTree();
      [...treeList.children].find(row=>row.dataset.nodeId===focus)?.scrollIntoView({block:'nearest'});
    },
    setHiddenLocalIds(ids) { if (disposed) return; hiddenLocalIds = new Set(ids); selectedHidden = Boolean(selected?.localIds?.every(id => hiddenLocalIds.has(id))); treeRowsCache = null; renderTree(); renderDetails(); },
    refreshColors() { if (disposed || !canViewTree) return; invalidateColors();
      for (const { node, element } of rowSwatches.values()) paintSwatch(node, element); },
    refreshLayout() { if (!disposed && !sheetDragging) syncDetailsPresentation(); },
    isTreeOpen() { return !disposed && canViewTree && treeOpen; },
    setRoaming(value) {
      if(disposed||roaming===Boolean(value))return;
      finishSheetDrag();clearCloseAnimation();roaming=Boolean(value);detailsOpen=false;sheetExpanded=false;
      renderDetails();notifyDetailsChange();
    },
    toggleTree, closeDetails, collapseDetails() { expandDetails(false); },
    dispose() { finishSheetDrag();clearCloseAnimation(); sheetController?.dispose(); cancelSearch(); browseData?.clearSearch?.(); treeRowsCache = null; disposed = true; modelGeneration++; data = null; selected = null; detail = null;
      invalidateColors(true); rowSwatches.clear();
      cleanups.splice(0).forEach((cleanup) => cleanup());
      controlCleanups.splice(0).forEach(cleanup => cleanup()); browseControls.replaceChildren(); browseControls.hidden = true;
      treePanel.hidden = true; treeToggle.hidden = true; detailsPanel.hidden = true;
      treeOpen = false; treeToggle.setAttribute('aria-expanded', false); treeToggle.setAttribute('aria-pressed', false);
      treeList.replaceChildren(); treePagination.replaceChildren(); detailContent.replaceChildren(); },
  };
}
