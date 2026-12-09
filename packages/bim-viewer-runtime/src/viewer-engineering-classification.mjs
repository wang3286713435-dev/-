/** Source facts only. Color grouping is owned by the shared viewer-colors module. */
export function validateEngineeringClassificationEvidence(evidence, expected) {
  const enriched = evidence?.schemaVersion === 'bim-lw-engineering-classification-evidence/2';
  if (!evidence || (!enriched && evidence.schemaVersion !== 'bim-lw-engineering-classification-evidence/1')
    || !Array.isArray(evidence.instances) || !Array.isArray(evidence.unresolved)) fail('CLASSIFICATION_SOURCE_INVALID');
  for (const field of ['sourceSha256', 'baseArtifactManifestSha256', 'componentIndexSha256']) {
    if (!/^[a-f0-9]{64}$/.test(expected?.[field] ?? '') || evidence[field] !== expected[field]) {
      fail('CLASSIFICATION_BINDING_INVALID');
    }
  }
  if (!Number.isSafeInteger(expected.sourceSizeBytes) || expected.sourceSizeBytes <= 0
    || evidence.sourceSizeBytes !== expected.sourceSizeBytes
    || !/^IFC[0-9A-Z]+$/.test(expected.sourceIfcSchema ?? '')
    || evidence.sourceIfcSchema !== expected.sourceIfcSchema) fail('CLASSIFICATION_BINDING_INVALID');
  const source = evidence.deriveEvidence;
  if (!source || source.method !== (enriched ? 'IFC_REL_DEFINES_BY_TYPE_AND_SYSTEM_METADATA_V2' : 'IFC_REL_DEFINES_BY_TYPE_V1')
    || source.relationshipClass !== 'IfcRelDefinesByType' || source.noNameInference !== true
    || source.originalIfcClassPreserved !== true || !/^[a-f0-9]{64}$/.test(source.generatorSha256 ?? '')) {
    fail('CLASSIFICATION_SOURCE_INVALID');
  }
  if (enriched && (source.typeNameSource !== 'IfcTypeObject.Name' || source.familyNameSource !== 'EXPLICIT_TYPE_PROPERTY_SET_ONLY'
    || source.systemMembershipSource !== 'IfcRelAssignsToGroup.RelatingGroup' || source.noInstanceNameInference !== true
    || source.unprovidedUnitsNotAssumed !== true || source.geometryConversionExecuted !== false
    || !/^[a-f0-9]{64}$/.test(source.baseClassificationSha256 ?? '') || !/^[a-f0-9]{64}$/.test(source.parserSha256 ?? ''))) fail('CLASSIFICATION_SOURCE_INVALID');
  const index = expected.componentIndex;
  if (index?.schemaVersion !== 'bim-lw-component-index/1' || index.sourceSystem !== 'IFC_GLOBAL_ID'
    || !Array.isArray(index.components) || index.components.length > 500_000) fail('CLASSIFICATION_BINDING_INVALID');
  const components = new Map();
  for (const component of index.components) {
    if (!positiveInteger(component.localId) || components.has(component.localId)
      || !stableId(component.sourceStableId) || typeof component.ifcClass !== 'string') fail('CLASSIFICATION_IDENTITY_INVALID');
    components.set(component.localId, component);
  }
  const seen = new Set();
  const identity = record => {
    const component = components.get(record?.localId);
    if (!component || seen.has(record.localId) || component.sourceStableId !== record.sourceStableId
      || component.ifcClass !== record.sourceIfcClass) fail('CLASSIFICATION_IDENTITY_INVALID');
    seen.add(record.localId);
    return { localId: record.localId, sourceStableId: record.sourceStableId, sourceIfcClass: record.sourceIfcClass };
  };
  const byLocalId = new Map();
  const unresolvedByLocalId = new Map();
  for (const record of evidence.instances) {
    const bound = identity(record);
    if (!/^IFC[A-Z0-9]+TYPE$/i.test(record.resolvedIfcTypeClass ?? '')
      || !positiveInteger(record.typeId) || !positiveInteger(record.relId)) fail('CLASSIFICATION_IDENTITY_INVALID');
    byLocalId.set(bound.localId, Object.freeze({ ...bound, resolvedIfcTypeClass: record.resolvedIfcTypeClass,
      typeId: record.typeId, relId: record.relId,
      ...(enriched ? { typeGlobalId: record.typeGlobalId, typeName: record.typeName, systemIds: Object.freeze([...(record.systemIds ?? [])]) } : {}),
      ...(record.predefinedType === undefined ? {} : { predefinedType: record.predefinedType }) }));
  }
  for (const record of evidence.unresolved) {
    const bound = identity(record);
    if (!['NO_EXPLICIT_TYPE_RELATIONSHIP', 'AMBIGUOUS_TYPE_RELATIONSHIP', 'UNSUPPORTED_TYPE_CLASS'].includes(record.reason)) {
      fail('CLASSIFICATION_IDENTITY_INVALID');
    }
    unresolvedByLocalId.set(bound.localId, Object.freeze({ ...bound, reason: record.reason, ...(enriched ? { systemIds: Object.freeze([...(record.systemIds ?? [])]) } : {}) }));
  }
  if (seen.size !== components.size) fail('CLASSIFICATION_COVERAGE_INVALID');
  const metadata = enriched ? validateMetadata(evidence, components, byLocalId, unresolvedByLocalId) : { typesById: new Map(), systemsById: new Map() };
  return Object.freeze({
    ...metadata, byLocalId,
    unresolvedByLocalId,
    counts: Object.freeze({ typed: byLocalId.size, unresolved: unresolvedByLocalId.size,
      total: expected.componentIndex.components.length }),
  });
}

function fail(code) { throw Object.assign(new Error(code), { code }); }
function positiveInteger(value) { return Number.isSafeInteger(value) && value > 0; }
function stableId(value) { return typeof value === 'string' && value.length > 0 && value.length <= 4096 && !/[\u0000-\u001f\u007f]/.test(value); }

function validateMetadata(evidence, components, typed, unresolved) {
  const invalid = () => fail('CLASSIFICATION_METADATA_INVALID');
  const nullableText = value => value === null || (typeof value === 'string' && value.length <= 4096 && !/[\u0000-\u001f\u007f]/.test(value));
  if (!Array.isArray(evidence.types) || !Array.isArray(evidence.systems) || !Array.isArray(evidence.memberships)
    || evidence.types.length > components.size || evidence.systems.length > 100_000 || evidence.memberships.length > 500_000) invalid();
  const typesById = new Map(), systemsById = new Map(), globals = new Set();
  const property = item => {
    if (!positiveInteger(item?.propertyId) || !positiveInteger(item.propertySetId) || !stableId(item.name)
      || !stableId(item.propertySetName) || !/^IFC[A-Z0-9]+$/.test(item.valueType ?? '')
      || !(item.unitId === null || positiveInteger(item.unitId))
      || !(item.value === null || ['string','number','boolean'].includes(typeof item.value))
      || (typeof item.value === 'number' && !Number.isFinite(item.value))) invalid();
    return Object.freeze({ ...item });
  };
  for (const type of evidence.types) {
    if (!positiveInteger(type?.typeId) || typesById.has(type.typeId) || !stableId(type.typeGlobalId) || globals.has(type.typeGlobalId)
      || !nullableText(type.typeName) || !nullableText(type.familyName ?? null) || !/^IFC[A-Z0-9]+TYPE$/i.test(type.ifcTypeClass ?? '')
      || !positiveInteger(type.instanceCount) || !Array.isArray(type.familyNameEvidence ?? []) || !Array.isArray(type.specificationProperties ?? [])
      || (type.familyNameEvidence?.length ?? 0) > 128 || (type.specificationProperties?.length ?? 0) > 512) invalid();
    const familyNameEvidence = Object.freeze((type.familyNameEvidence ?? []).map(property));
    if (type.familyName && !familyNameEvidence.some(item => item.value === type.familyName)) invalid();
    globals.add(type.typeGlobalId);
    typesById.set(type.typeId, Object.freeze({ typeId: type.typeId, typeGlobalId: type.typeGlobalId, typeName: type.typeName,
      familyName: type.familyName ?? null, familyNameEvidence, ifcTypeClass: type.ifcTypeClass, predefinedType: type.predefinedType ?? null,
      instanceCount: type.instanceCount, specificationProperties: Object.freeze((type.specificationProperties ?? []).map(property)) }));
  }
  globals.clear();
  for (const system of evidence.systems) {
    if (!positiveInteger(system?.systemId) || systemsById.has(system.systemId) || !stableId(system.systemGlobalId) || globals.has(system.systemGlobalId)
      || !nullableText(system.systemName) || system.ifcTypeClass !== 'IfcSystem' || !positiveInteger(system.instanceCount)) invalid();
    globals.add(system.systemGlobalId); systemsById.set(system.systemId, Object.freeze({ ...system }));
  }
  const typeCounts = new Map(), systemMembers = new Map();
  for (const record of [...typed.values(), ...unresolved.values()]) {
    if (!Array.isArray(record.systemIds) || new Set(record.systemIds).size !== record.systemIds.length) invalid();
    for (const id of record.systemIds) {
      if (!positiveInteger(id) || !systemsById.has(id)) invalid();
      if (!systemMembers.has(id)) systemMembers.set(id, new Set()); systemMembers.get(id).add(record.localId);
    }
    if (typed.has(record.localId)) {
      const type = typesById.get(record.typeId);
      if (!type || record.typeGlobalId !== type.typeGlobalId || record.typeName !== type.typeName
        || record.resolvedIfcTypeClass !== type.ifcTypeClass || (record.predefinedType ?? null) !== type.predefinedType) invalid();
      typeCounts.set(type.typeId, (typeCounts.get(type.typeId) ?? 0) + 1);
    }
  }
  for (const type of typesById.values()) if (typeCounts.get(type.typeId) !== type.instanceCount) invalid();
  const memberships = new Map(), relationshipIds = new Set();
  for (const membership of evidence.memberships) {
    if (!systemsById.has(membership?.systemId) || !positiveInteger(membership.relationshipId) || relationshipIds.has(membership.relationshipId)
      || !Array.isArray(membership.localIds) || new Set(membership.localIds).size !== membership.localIds.length) invalid();
    relationshipIds.add(membership.relationshipId);
    if (!memberships.has(membership.systemId)) memberships.set(membership.systemId, new Set());
    for (const id of membership.localIds) {
      if (!components.has(id) || !systemMembers.get(membership.systemId)?.has(id)) invalid();
      memberships.get(membership.systemId).add(id);
    }
  }
  for (const system of systemsById.values()) {
    const actual = systemMembers.get(system.systemId), relationships = memberships.get(system.systemId);
    if (!actual || system.instanceCount !== actual.size || relationships?.size !== actual.size || [...actual].some(id => !relationships.has(id))) invalid();
  }
  return { typesById, systemsById };
}
