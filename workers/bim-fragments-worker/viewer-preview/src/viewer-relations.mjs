const COMPONENT_INDEX_SCHEMA = 'bim-lw-component-index/1';
const RELATIONS_SCHEMA = 'bim-lw-relations/1';

function validLocalId(value) {
  return Number.isSafeInteger(value) && value > 0;
}

function pairKey(fromLocalId, toLocalId) {
  return `${fromLocalId}:${toLocalId}`;
}

export function buildViewerRelationIndex(
  rawRelations,
  rawComponentIndex,
  geometryIds = null,
) {
  const prioritizedCoveringIds = new Set();
  const coveredByCovering = new Map();
  const diagnostics = [];

  if (
    rawRelations?.schemaVersion !== RELATIONS_SCHEMA
    || !Array.isArray(rawRelations.relations)
    || rawComponentIndex?.schemaVersion !== COMPONENT_INDEX_SCHEMA
    || !Array.isArray(rawComponentIndex.components)
  ) {
    return {
      state: 'FALLBACK',
      prioritizedCoveringIds,
      coveredByCovering,
      diagnostics: Object.freeze(['unsupported relation or component schema']),
    };
  }

  const geometrySet = geometryIds === null
    ? null
    : geometryIds instanceof Set
      ? geometryIds
      : new Set(geometryIds);
  const componentTypes = new Map();
  const ambiguousComponentIds = new Set();
  for (const component of rawComponentIndex.components) {
    if (!validLocalId(component?.localId)) continue;
    const existingType = componentTypes.get(component.localId);
    if (existingType && existingType !== component.ifcClass) {
      componentTypes.delete(component.localId);
      ambiguousComponentIds.add(component.localId);
      diagnostics.push(`ignored ambiguous component ${component.localId}`);
      continue;
    }
    if (!ambiguousComponentIds.has(component.localId)) {
      componentTypes.set(component.localId, component.ifcClass);
    }
  }
  const coveringIds = new Set(
    [...componentTypes]
      .filter(([localId, ifcClass]) =>
        ifcClass === 'IfcCovering'
        && (!geometrySet || geometrySet.has(localId)))
      .map(([localId]) => localId),
  );
  const decomposes = new Set();
  const decomposedBy = new Set();

  for (const relation of rawRelations.relations) {
    if (!validLocalId(relation?.fromLocalId) || !Array.isArray(relation.toLocalIds)) {
      diagnostics.push('ignored relation with invalid source or targets');
      continue;
    }
    for (const toLocalId of relation.toLocalIds) {
      if (
        !validLocalId(toLocalId)
        || (geometrySet && (
          !geometrySet.has(relation.fromLocalId)
          || !geometrySet.has(toLocalId)
        ))
      ) {
        diagnostics.push('ignored relation outside current geometry');
        continue;
      }
      if (relation.type === 'DECOMPOSES') {
        decomposes.add(pairKey(relation.fromLocalId, toLocalId));
      } else if (relation.type === 'IS_DECOMPOSED_BY') {
        decomposedBy.add(pairKey(relation.fromLocalId, toLocalId));
      }
    }
  }

  for (const coveringId of coveringIds) {
    const coveredIds = [];
    for (const key of decomposes) {
      const [fromLocalId, toLocalId] = key.split(':').map(Number);
      if (
        fromLocalId === coveringId
        && decomposedBy.has(pairKey(toLocalId, coveringId))
      ) {
        coveredIds.push(toLocalId);
      }
    }
    if (coveredIds.length === 0) continue;
    coveredIds.sort((left, right) => left - right);
    prioritizedCoveringIds.add(coveringId);
    coveredByCovering.set(coveringId, Object.freeze(coveredIds));
  }

  return {
    state: prioritizedCoveringIds.size > 0 ? 'READY' : 'FALLBACK',
    prioritizedCoveringIds,
    coveredByCovering,
    diagnostics: Object.freeze(diagnostics),
  };
}
