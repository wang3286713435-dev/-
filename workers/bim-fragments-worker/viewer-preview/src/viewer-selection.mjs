const COMPONENT_INDEX_SCHEMA = 'bim-lw-component-index/1';

function validLocalId(value) {
  return Number.isSafeInteger(value) && value > 0;
}

function validStableId(value) {
  return typeof value === 'string'
    && value.trim().length > 0
    && value.length <= 4096
    && !/[\u0000-\u001f\u007f]/.test(value);
}

function removeLocalId(stableIdToLocalIds, stableId, localId) {
  const ids = stableIdToLocalIds.get(stableId);
  if (!ids) return;
  ids.delete(localId);
  if (ids.size === 0) stableIdToLocalIds.delete(stableId);
}

export function buildSemanticComponentIndex(rawIndex, geometryIds = null) {
  const localIdToStableId = new Map();
  const stableIdToLocalIdSets = new Map();
  const diagnostics = [];
  const ambiguousLocalIds = new Set();

  if (
    !rawIndex
    || rawIndex.schemaVersion !== COMPONENT_INDEX_SCHEMA
    || !Array.isArray(rawIndex.components)
  ) {
    return {
      state: 'FALLBACK',
      localIdToStableId,
      stableIdToLocalIds: new Map(),
      diagnostics: Object.freeze(['unsupported component-index schema']),
    };
  }

  const geometrySet = geometryIds === null
    ? null
    : geometryIds instanceof Set
      ? geometryIds
      : new Set(geometryIds);

  for (const component of rawIndex.components) {
    const localId = component?.localId;
    if (!validLocalId(localId)) {
      diagnostics.push('ignored component with invalid localId');
      continue;
    }
    if (geometrySet && !geometrySet.has(localId)) {
      diagnostics.push(`ignored non-geometric localId ${localId}`);
      continue;
    }
    if (!validStableId(component?.sourceStableId)) {
      diagnostics.push(`ignored localId ${localId} with invalid stable identity`);
      continue;
    }
    if (ambiguousLocalIds.has(localId)) continue;

    const stableId = component.sourceStableId.trim();
    const existingStableId = localIdToStableId.get(localId);
    if (existingStableId) {
      if (existingStableId === stableId) continue;
      localIdToStableId.delete(localId);
      removeLocalId(stableIdToLocalIdSets, existingStableId, localId);
      ambiguousLocalIds.add(localId);
      diagnostics.push(`ignored ambiguous localId ${localId}`);
      continue;
    }

    localIdToStableId.set(localId, stableId);
    let ids = stableIdToLocalIdSets.get(stableId);
    if (!ids) {
      ids = new Set();
      stableIdToLocalIdSets.set(stableId, ids);
    }
    ids.add(localId);
  }

  const stableIdToLocalIds = new Map(
    [...stableIdToLocalIdSets].map(([stableId, ids]) => [
      stableId,
      Object.freeze([...ids].sort((left, right) => left - right)),
    ]),
  );

  return {
    state: localIdToStableId.size > 0 ? 'READY' : 'FALLBACK',
    localIdToStableId,
    stableIdToLocalIds,
    diagnostics: Object.freeze(diagnostics),
  };
}

export function resolveSemanticSelection(index, pickedLocalId) {
  if (!validLocalId(pickedLocalId)) return null;
  const stableId = index?.localIdToStableId?.get(pickedLocalId) ?? null;
  if (!stableId) {
    return {
      stableId: null,
      pickedLocalId,
      localIds: Object.freeze([pickedLocalId]),
      mode: 'LOCAL_ID_FALLBACK',
    };
  }
  const localIds = index.stableIdToLocalIds.get(stableId);
  if (!localIds || localIds.length === 0) {
    return {
      stableId: null,
      pickedLocalId,
      localIds: Object.freeze([pickedLocalId]),
      mode: 'LOCAL_ID_FALLBACK',
    };
  }
  return {
    stableId,
    pickedLocalId,
    localIds,
    mode: localIds.length > 1 ? 'SEMANTIC_GROUP' : 'SEMANTIC_ITEM',
  };
}
