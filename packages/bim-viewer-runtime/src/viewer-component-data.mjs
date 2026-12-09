import { buildSemanticComponentIndex } from './viewer-selection.mjs';
import { createViewerCategoryTree } from './viewer-category-tree.mjs';
import { createViewerSimilarGroupResolver } from './viewer-similar-components.mjs';

const text = (value) => typeof value === 'string' && value.trim().length > 0
  ? value.trim().slice(0, 4096) : null;

function page(items, { offset = 0, limit = 100 } = {}, resolve = (item) => item) {
  const start = Number.isSafeInteger(offset) && offset >= 0 ? offset : 0;
  const count = Number.isSafeInteger(limit) ? Math.max(1, Math.min(200, limit)) : 100;
  const end = Math.min(items.length, start + count);
  return Object.freeze({ items: Object.freeze(items.slice(start, end).map(resolve)), total: items.length,
    hasMore: end < items.length, nextOffset: end < items.length ? end : null });
}

export function createViewerComponentData({ componentIndex, relations, modelMetadata, geometryLocalIds, engineeringClassification } = {}) {
  const supported = componentIndex?.schemaVersion === 'bim-lw-component-index/1'
    && componentIndex?.sourceSystem === 'IFC_GLOBAL_ID' && Array.isArray(componentIndex.components);
  const semantic = buildSemanticComponentIndex(supported ? componentIndex : null, geometryLocalIds);
  const components = new Map();
  const records = new Map((supported ? componentIndex.components : [])
    .map((record) => [text(record?.sourceStableId), record]));
  const modelLengthUnit = modelMetadata?.schemaVersion === 'bim-lw-model-metadata/1'
    && modelMetadata.lengthUnit !== 'UNKNOWN' ? text(modelMetadata.lengthUnit) : null;
  const systemMembership = engineeringClassification?.systemMembership;
  const systemsById = systemMembership?.systemsById ?? engineeringClassification?.systemsById;
  for (const [stableId, localIds] of semantic.stableIdToLocalIds) {
    const source = records.get(stableId);
    const facts = localIds.map(id => engineeringClassification?.byLocalId?.get(id)).filter(Boolean);
    const identities = new Set(facts.map(fact => fact.typeGlobalId ?? `source-type-${fact.typeId}`));
    const fact = facts.length === localIds.length && identities.size === 1 ? facts[0] : null;
    const registry = fact ? engineeringClassification?.typesById?.get(fact.typeId) : null;
    const type = Object.freeze({ globalId: text(fact?.typeGlobalId ?? source.typeGlobalId),
      sourceId: Number.isSafeInteger(fact?.typeId ?? source.typeId) ? (fact?.typeId ?? source.typeId) : null,
      name: text(registry?.typeName ?? fact?.typeName ?? source.typeName),
      familyName: text(registry?.familyName ?? source.typeFamilyName),
      ifcClass: text(fact?.resolvedIfcTypeClass ?? source.ifcTypeClass),
      predefinedType: text(registry?.predefinedType ?? fact?.predefinedType ?? source.typePredefinedType),
      specificationProperties: registry?.specificationProperties ?? Object.freeze([]) });
    const systemIds = [...new Set(localIds.flatMap(id => systemMembership
      ? systemMembership.systemIdsByLocalId.get(id) ?? []
      : engineeringClassification?.byLocalId?.get(id)?.systemIds
        ?? engineeringClassification?.unresolvedByLocalId?.get(id)?.systemIds ?? []))];
    components.set(stableId, Object.freeze({
      stableId,
      name: text(source.name),
      ifcClass: text(source.ifcClass),
      localIds, type, systemIds: Object.freeze(systemIds), floorIds: Object.freeze([]),
      workerComponentCode: null,
      filePlatformCode: null,
      identifiers: Object.freeze({ sourceStableId: stableId, geometryLocalIds: localIds,
        workerComponentCode: null, filePlatformCode: null }),
      units: Object.freeze({ modelLengthUnit, source: modelLengthUnit ? 'MODEL_METADATA' : null,
        appliesToPropertyValues: false }),
    }));
  }
  const nodes = new Map();
  const childIds = new Map();
  const componentNodes = new Map();
  const parentIds = new Map();
  const spatialSourceIds = new Map();
  const diagnostics = [...semantic.diagnostics];
  if (!supported) diagnostics.push('COMPONENT_INDEX_UNSUPPORTED');
  const active = new Set();
  const activeReferences = new Set();
  const seen = new Set();
  const structuralClasses = /^(IFCPROJECT|IFCSITE|IFCBUILDING|IFCBUILDINGSTOREY|IFCSPACE|IFCSPATIALZONE|IFCZONE)$/;
  const diagnose = (code) => { if (!diagnostics.includes(code)) diagnostics.push(code); };
  let nextNodeId = 0;
  let visited = 0;
  const visit = (raw, parentId, depth = 0) => {
    if (!raw || typeof raw !== 'object' || !Number.isSafeInteger(raw.localId)
      || raw.localId <= 0 || !Array.isArray(raw.children)) {
      diagnose('SPATIAL_INVALID_NODE');
      return null;
    }
    if (active.has(raw) || activeReferences.has(raw.localId)) { diagnose('SPATIAL_CYCLE'); return null; }
    if (seen.has(raw)) { diagnose('SPATIAL_DUPLICATE_NODE'); return null; }
    if (depth > 64 || ++visited > 100_000) { diagnose('SPATIAL_BUDGET_EXCEEDED'); return null; }
    const component = components.get(semantic.localIdToStableId.get(raw.localId));
    if ((component && text(raw.sourceStableId) !== component.stableId)
      || (!component && !structuralClasses.test(String(raw.ifcClass).toUpperCase()))) {
      diagnose('SPATIAL_UNKNOWN_REFERENCE');
      return null;
    }
    if (component && componentNodes.has(component.stableId)) {
      diagnose('SPATIAL_DUPLICATE_COMPONENT');
      return null;
    }
    active.add(raw);
    activeReferences.add(raw.localId);
    seen.add(raw);
    const nodeId = `node-${++nextNodeId}`;
    spatialSourceIds.set(nodeId, text(raw.sourceStableId));
    const name = text(raw.name);
    if (component && name) components.set(component.stableId, Object.freeze({ ...component, name }));
    if (component) componentNodes.set(component.stableId, nodeId);
    const children = raw.children.map((child) => visit(child, nodeId, depth + 1)).filter(Boolean);
    active.delete(raw);
    activeReferences.delete(raw.localId);
    if (!component && children.length === 0) return null;
    const node = Object.freeze({ nodeId, kind: component ? 'component' : 'group',
      stableId: component?.stableId ?? null, name, ifcClass: text(raw.ifcClass),
      source: 'RELATIONS', hasChildren: children.length > 0, childCount: children.length });
    nodes.set(nodeId, node);
    childIds.set(nodeId, children);
    if (parentId) parentIds.set(nodeId, parentId);
    if (component) componentNodes.set(component.stableId, nodeId);
    return nodeId;
  };
  const rootIds = relations?.schemaVersion === 'bim-lw-relations/1'
    && Array.isArray(relations.spatialTree)
    ? relations.spatialTree.map((root) => visit(root, null)).filter(Boolean) : [];
  const hasSpatial = rootIds.length > 0;
  const unplacedGroups = new Map();
  for (const component of components.values()) {
    if (componentNodes.has(component.stableId)) continue;
    const category = text(component.ifcClass) ?? '未提供 IFC 类型';
    if (!unplacedGroups.has(category)) unplacedGroups.set(category, []);
    unplacedGroups.get(category).push(component);
  }
  for (const [category, items] of unplacedGroups) {
    const nodeId = `type-${++nextNodeId}`;
    const ids = items.map((component) => {
      const id = `node-${++nextNodeId}`;
      nodes.set(id, Object.freeze({ nodeId: id, kind: 'component', stableId: component.stableId,
        name: component.name, ifcClass: component.ifcClass, source: 'IFC_TYPE_GROUP',
        hasChildren: false, childCount: 0 }));
      childIds.set(id, []);
      parentIds.set(id, nodeId);
      componentNodes.set(component.stableId, id);
      return id;
    });
    nodes.set(nodeId, Object.freeze({ nodeId, kind: 'group', stableId: null, name: category,
      ifcClass: category, source: 'IFC_TYPE_GROUP', hasChildren: true, childCount: ids.length }));
    childIds.set(nodeId, ids);
    rootIds.push(nodeId);
  }
  const floors = new Map(), floorCounts = new Map(), systemCounts = new Map();
  for (const node of nodes.values()) if (String(node.ifcClass).toUpperCase() === 'IFCBUILDINGSTOREY') {
    floors.set(node.nodeId, node);
  }
  for (const [stableId, component] of components) {
    const floorIds = [];
    let parentId = parentIds.get(componentNodes.get(stableId));
    while (parentId) {
      if (floors.has(parentId)) floorIds.push(parentId);
      parentId = parentIds.get(parentId);
    }
    for (const id of floorIds) floorCounts.set(id, (floorCounts.get(id) ?? 0) + 1);
    for (const id of component.systemIds) systemCounts.set(id, (systemCounts.get(id) ?? 0) + 1);
    components.set(stableId, Object.freeze({ ...component, floorIds: Object.freeze(floorIds),
      floorNames: Object.freeze(floorIds.map(id => floors.get(id).name).filter(Boolean)),
      systemNames: Object.freeze(component.systemIds.map(id => systemsById?.get(id)?.systemName).filter(Boolean)) }));
  }
  const floorIdentity = id => {
    let parent = parentIds.get(id), buildingGuid = null;
    while (parent) {
      if (String(nodes.get(parent)?.ifcClass).toUpperCase() === 'IFCBUILDING') { buildingGuid = spatialSourceIds.get(parent) ?? null; break; }
      parent = parentIds.get(parent);
    }
    return Object.freeze({ buildingGuid, storeyGuid: spatialSourceIds.get(id) ?? null, source: 'IFC_RELATIONS' });
  };
  const floorOptions = Object.freeze([...floors].filter(([id]) => floorCounts.has(id)).map(([id, node]) => Object.freeze({ id,
    name: node.name ?? '未命名楼层', count: floorCounts.get(id), spatialIdentity: floorIdentity(id) })));
  const allGeometry = Object.freeze([...new Set(geometryLocalIds ?? semantic.localIdToStableId.keys())]
    .filter(id => Number.isSafeInteger(id) && id > 0).sort((a,b) => a-b));
  const floorGeometry = new Map(), membersByFloor = new Map(),
    noFloorGeometry = Object.freeze(allGeometry.filter(id => !components.get(semantic.localIdToStableId.get(id))?.floorIds.length));
  for (const component of components.values()) for (const id of component.floorIds) {
    if (!membersByFloor.has(id)) membersByFloor.set(id, new Set());
    for (const localId of component.localIds) membersByFloor.get(id).add(localId);
  }
  for (const [id, ids] of membersByFloor) floorGeometry.set(id, Object.freeze([...ids].sort((a,b) => a-b)));
  const systemOptions = Object.freeze([...(systemsById ?? [])]
    .filter(([id]) => systemCounts.has(id)).map(([id, system]) => Object.freeze({ id,
      name: text(system.systemName) ?? `未命名系统 #${id}`, count: systemCounts.get(id) }))
    .sort((a,b) => a.name.localeCompare(b.name, 'zh-CN') || a.id-b.id));
  const categoryTree = createViewerCategoryTree({ components: components.values() });
  let spatialViewCache = null, spatialViewKey = null;
  const spatialView = (options, categoryView) => {
    const key = JSON.stringify([options.floorId ?? '', options.systemId ?? '']);
    if (spatialViewCache && spatialViewKey === key) return spatialViewCache;
    const viewNodes = new Map(), viewChildren = new Map(), viewMembers = new Map(), viewParents = new Map(), leafByStable = new Map();
    const build = (id, parentId) => {
      const node = nodes.get(id);
      if (!node) return null;
      const childNodes = (childIds.get(id) ?? []).map(child => build(child, id)).filter(Boolean);
      const own = node.stableId && categoryView.hasComponent(node.stableId);
      if (!own && !childNodes.length) return null;
      const members = [...new Set([...(own ? [node.stableId] : []), ...childNodes.flatMap(child => viewMembers.get(child) ?? [])])];
      const children = [...childNodes];
      if (own && childNodes.length) {
        const leafId = `spatial-member:${encodeURIComponent(node.stableId)}`;
        viewNodes.set(leafId, Object.freeze({ ...node, nodeId: leafId, hasChildren: false, childCount: 0 }));
        viewChildren.set(leafId, []); viewMembers.set(leafId, [node.stableId]); viewParents.set(leafId, id); leafByStable.set(node.stableId, leafId);
        children.unshift(leafId);
      } else if (own) leafByStable.set(node.stableId, id);
      viewNodes.set(id, Object.freeze({ ...node, ...(children.length ? { kind: 'group', stableId: null, groupKind: 'spatial' } : {}),
        hasChildren: children.length > 0, childCount: children.length, componentCount: members.length }));
      viewChildren.set(id, children); viewMembers.set(id, members);
      if (parentId) viewParents.set(id, parentId);
      return id;
    };
    const roots = rootIds.map(id => build(id, null)).filter(Boolean);
    const mapSearch = reply => reply ? Object.freeze({ ...reply, items: Object.freeze(reply.items.map(node => viewNodes.get(leafByStable.get(node.stableId)))) }) : null;
    spatialViewKey = key;
    spatialViewCache = Object.freeze({ state: 'spatial', hierarchicalSearch: true, componentCount: categoryView.componentCount,
      hasComponent: stableId => leafByStable.has(stableId), getNode: id => viewNodes.get(id) ?? null,
      getRoots: options => page(roots, options, id => viewNodes.get(id)),
      getChildren: (id, options) => page(viewChildren.get(id) ?? [], options, key => viewNodes.get(key)),
      groupLocalIds: id => Object.freeze([...new Set((viewMembers.get(id) ?? []).flatMap(stableId => components.get(stableId).localIds))].sort((a,b) => a-b)),
      ancestors(stableId) { const result = []; let id = viewParents.get(leafByStable.get(stableId));
        while (id) { result.unshift(viewNodes.get(id)); id = viewParents.get(id); } return result; },
      search: (query, options) => mapSearch(categoryView.search(query, options)),
      searchAsync: async (query, options) => mapSearch(await categoryView.searchAsync(query, options)),
      clearSearch: () => categoryView.clearSearch(),
    });
    return spatialViewCache;
  };
  // One immutable model owns at most one completed query, never an unbounded
  // query history. A new query or explicit release fences any in-flight scan.
  let searchCache = null;
  let searchGeneration = 0;
  const normalizeQuery = (query) => typeof query === 'string'
    ? query.trim().slice(0, 256).toLocaleLowerCase() : '';
  const matches = (component, term) => [component.stableId, component.name,
    component.ifcClass, ...component.localIds]
    .some((value) => String(value ?? '').toLocaleLowerCase().includes(term));
  const resolveNode = (id) => nodes.get(id);
  const now = () => globalThis.performance?.now?.() ?? Date.now();
  const getBrowseView = (options = {}) => {
    const category = categoryTree.getView(options);
    return options.mode === 'spatial' ? spatialView(options, category) : category;
  };
  const getSimilarGroup = createViewerSimilarGroupResolver({ components, getBrowseView });
  return Object.freeze({
    state: hasSpatial ? 'spatial' : 'type-groups', floorOptions, systemOptions,
    hasUnassignedFloor: noFloorGeometry.length > 0,
    hasUnassignedSystem: [...components.values()].some(component => !component.systemIds.length),
    getBrowseView, getSimilarGroup,
    getFloorLocalIds: id => id === '' || id === undefined || id === null ? allGeometry
      : id === 'unassigned' ? noFloorGeometry : floorGeometry.get(id) ?? Object.freeze([]),
    diagnostics: Object.freeze(diagnostics),
    roots: page(rootIds, undefined, resolveNode).items,
    getRoots: (options) => page(rootIds, options, resolveNode),
    getChildren: (nodeId, options) => page(childIds.get(nodeId) ?? [], options, resolveNode),
    search(query, options) {
      const term = normalizeQuery(query);
      if (searchCache?.term === term) return page(searchCache.found, options);
      searchGeneration++;
      const found = [];
      if (term) for (const component of components.values()) {
        if (matches(component, term)) {
          found.push(nodes.get(componentNodes.get(component.stableId)));
        }
      }
      searchCache = { term, found };
      return page(found, options);
    },
    async searchAsync(query, options = {}) {
      if (options.signal?.aborted) return null;
      const term = normalizeQuery(query);
      if (searchCache?.term === term) return page(searchCache.found, options);
      const generation = ++searchGeneration;
      searchCache = null;
      const found = [];
      let count = 0, sliceStarted = now();
      const stale = () => options.signal?.aborted || generation !== searchGeneration;
      if (term) for (const component of components.values()) {
        // Count searchable values, not just components: one semantic component
        // may own thousands of geometry IDs and must still yield/cancel.
        for (let field = 0; field < 3 + component.localIds.length; field++) {
          if (stale()) return null;
          const value = field === 0 ? component.stableId : field === 1 ? component.name
            : field === 2 ? component.ifcClass : component.localIds[field - 3];
          const matched = String(value ?? '').toLocaleLowerCase().includes(term);
          count++;
          if (count % 4096 === 0 || (count % 32 === 0 && now() - sliceStarted >= 4)) {
            await new Promise((resolve) => setTimeout(resolve, 0));
            if (stale()) return null;
            sliceStarted = now();
          }
          if (matched) {
            found.push(nodes.get(componentNodes.get(component.stableId)));
            break;
          }
        }
      }
      if (stale()) return null;
      searchCache = { term, found };
      return page(found, options);
    },
    clearSearch() { searchGeneration++; searchCache = null; },
    ancestors(stableId) {
      const result = [];
      let parentId = parentIds.get(componentNodes.get(stableId));
      while (parentId) {
        result.unshift(nodes.get(parentId));
        parentId = parentIds.get(parentId);
      }
      return result;
    },
    getComponent: (stableId) => components.get(stableId) ?? null,
    resolveLocalId: (localId) => components.get(semantic.localIdToStableId.get(localId)) ?? null,
  });
}
