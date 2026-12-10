const digest = value => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value);
const positiveInteger = value => Number.isSafeInteger(value) && value > 0;
const exact = (value, keys) => value && typeof value === 'object' && !Array.isArray(value) &&
  Object.keys(value).length === keys.length && keys.every(key => Object.hasOwn(value, key));

const invalid = () => {
  throw new Error('IFC 系统关系与当前模型不匹配');
};

/** System membership supplements the component index without supplying type or family facts. */
export function validateViewerIfcSystemMembership(value, expected) {
  if (!exact(value, ['schemaVersion', 'sourceSha256', 'sourceSizeBytes', 'sourceIfcSchema',
    'baseArtifactManifestSha256', 'componentIndexSha256', 'systems']) ||
    value.schemaVersion !== 'bim-lw-ifc-system-membership/1' ||
    value.sourceIfcSchema !== 'IFC4' || expected?.sourceIfcSchema !== value.sourceIfcSchema ||
    !positiveInteger(value.sourceSizeBytes) || value.sourceSizeBytes !== expected.sourceSizeBytes) invalid();

  for (const key of ['sourceSha256', 'baseArtifactManifestSha256', 'componentIndexSha256']) {
    if (!digest(expected[key]) || value[key] !== expected[key]) invalid();
  }
  const index = expected.componentIndex;
  if (index?.schemaVersion !== 'bim-lw-component-index/1' || index.sourceSystem !== 'IFC_GLOBAL_ID' ||
    !Array.isArray(index.components) || index.components.length > 500_000 ||
    !Array.isArray(value.systems) || value.systems.length > 100_000) invalid();

  const indexedIds = new Set(index.components.map(component => component.localId));
  const geometryIds = new Set(expected.geometryIds);
  if (indexedIds.size !== index.components.length) invalid();
  const systemsById = new Map();
  const systemIdsByLocalId = new Map();
  const systemGlobalIds = new Set();
  let memberships = 0;

  for (const system of value.systems) {
    if (!exact(system, ['systemId', 'systemGlobalId', 'systemName', 'memberLocalIds'])) invalid();
    const {systemId, systemGlobalId, systemName, memberLocalIds} = system;
    if (!positiveInteger(systemId) || systemsById.has(systemId) ||
      typeof systemGlobalId !== 'string' || !/^[0-3][0-9A-Za-z_$]{21}$/.test(systemGlobalId) || systemGlobalIds.has(systemGlobalId) ||
      !(systemName === null || typeof systemName === 'string' && systemName.trim().length > 0 &&
        systemName.length <= 512 && !/[\u0000-\u001f\u007f]/.test(systemName)) ||
      !Array.isArray(memberLocalIds) || memberLocalIds.length === 0 || memberLocalIds.length > indexedIds.size) invalid();

    memberships += memberLocalIds.length;
    if (memberships > 500_000) invalid();
    let previousId = 0;
    for (const id of memberLocalIds) {
      if (!positiveInteger(id) || id <= previousId || !indexedIds.has(id) || !geometryIds.has(id)) invalid();
      previousId = id;
      if (!systemIdsByLocalId.has(id)) systemIdsByLocalId.set(id, []);
      systemIdsByLocalId.get(id).push(systemId);
    }
    systemGlobalIds.add(systemGlobalId);
    systemsById.set(systemId, Object.freeze({systemId, systemGlobalId, systemName, instanceCount: memberLocalIds.length}));
  }
  for (const ids of systemIdsByLocalId.values()) Object.freeze(ids);
  return Object.freeze({systemsById, systemIdsByLocalId});
}
