import test from 'node:test';
import assert from 'node:assert/strict';
import { validateEngineeringClassificationEvidence } from '../src/viewer-engineering-classification.mjs';

function fixture() {
  const componentIndex = { schemaVersion: 'bim-lw-component-index/1', sourceSystem: 'IFC_GLOBAL_ID', components: [
    { localId: 11, sourceStableId: 'pipe-instance', ifcClass: 'IfcFlowSegment' },
    { localId: 12, sourceStableId: 'space-instance', ifcClass: 'IfcSpace' },
  ] };
  const expected = {
    sourceSha256: 'a'.repeat(64), sourceSizeBytes: 1024, sourceIfcSchema: 'IFC2X3',
    baseArtifactManifestSha256: 'b'.repeat(64), componentIndexSha256: 'c'.repeat(64), componentIndex,
  };
  const evidence = {
    schemaVersion: 'bim-lw-engineering-classification-evidence/1',
    sourceSha256: expected.sourceSha256, sourceSizeBytes: expected.sourceSizeBytes, sourceIfcSchema: expected.sourceIfcSchema,
    baseArtifactManifestSha256: expected.baseArtifactManifestSha256, componentIndexSha256: expected.componentIndexSha256,
    deriveEvidence: { method: 'IFC_REL_DEFINES_BY_TYPE_V1', relationshipClass: 'IfcRelDefinesByType',
      noNameInference: true, originalIfcClassPreserved: true, generatorSha256: 'd'.repeat(64) },
    instances: [{ localId: 11, sourceStableId: 'pipe-instance', sourceIfcClass: 'IfcFlowSegment',
      resolvedIfcTypeClass: 'IfcPipeSegmentType', typeId: 101, relId: 201, predefinedType: 'NOTDEFINED' }],
    unresolved: [{ localId: 12, sourceStableId: 'space-instance', sourceIfcClass: 'IfcSpace', reason: 'NO_EXPLICIT_TYPE_RELATIONSHIP' }],
  };
  return { expected, evidence };
}

test('verified IFC type evidence stays bound to the exact source and original component identity', () => {
  const { expected, evidence } = fixture();
  const original = JSON.stringify(expected.componentIndex);
  const result = validateEngineeringClassificationEvidence(evidence, expected);
  assert.deepEqual(result.byLocalId.get(11), evidence.instances[0]);
  assert.equal(result.byLocalId.has(12), false);
  assert.equal(result.unresolvedByLocalId.get(12).reason, 'NO_EXPLICIT_TYPE_RELATIONSHIP');
  assert.deepEqual(result.counts, { typed: 1, unresolved: 1, total: 2 });
  assert.equal(JSON.stringify(expected.componentIndex), original, 'classification must not rewrite IFC classes');
  assert(Object.isFrozen(result.byLocalId.get(11)));
});

test('a sidecar from another snapshot or an inferred-name method is rejected before classification', () => {
  const { expected, evidence } = fixture();
  for (const field of ['sourceSha256', 'baseArtifactManifestSha256', 'componentIndexSha256']) {
    assert.throws(() => validateEngineeringClassificationEvidence({ ...evidence, [field]: 'e'.repeat(64) }, expected), /CLASSIFICATION_BINDING_INVALID/);
  }
  assert.throws(() => validateEngineeringClassificationEvidence({ ...evidence, sourceSizeBytes: 2048 }, expected), /CLASSIFICATION_BINDING_INVALID/);
  assert.throws(() => validateEngineeringClassificationEvidence({ ...evidence, sourceIfcSchema: 'IFC4' }, expected), /CLASSIFICATION_BINDING_INVALID/);
  assert.throws(() => validateEngineeringClassificationEvidence({ ...evidence,
    deriveEvidence: { ...evidence.deriveEvidence, method: 'NAME_KEYWORD_GUESS', noNameInference: false } }, expected), /CLASSIFICATION_SOURCE_INVALID/);
});

test('type facts cannot move between components or overwrite an unresolved identity', () => {
  const { expected, evidence } = fixture();
  for (const patch of [{ localId: 99 }, { sourceStableId: 'other-component' }, { sourceIfcClass: 'IfcPipeSegment' },
    { typeId: 0 }, { relId: -1 }, { resolvedIfcTypeClass: 'pipe-from-name' }]) {
    assert.throws(() => validateEngineeringClassificationEvidence({ ...evidence,
      instances: [{ ...evidence.instances[0], ...patch }] }, expected), /CLASSIFICATION_IDENTITY_INVALID/);
  }
  assert.throws(() => validateEngineeringClassificationEvidence({ ...evidence,
    instances: [evidence.instances[0], evidence.instances[0]] }, expected), /CLASSIFICATION_IDENTITY_INVALID/);
  assert.throws(() => validateEngineeringClassificationEvidence({ ...evidence, unresolved: [] }, expected), /CLASSIFICATION_COVERAGE_INVALID/);
});

test('verified v2 metadata keeps real type and system identities without merging duplicate display names',()=>{
 const{expected,evidence}=fixture();
 const type={typeId:101,typeGlobalId:'real-type-guid',typeName:'标准',familyName:'槽式电缆桥架弯通',ifcTypeClass:'IfcPipeSegmentType',predefinedType:'NOTDEFINED',instanceCount:1,
  familyNameEvidence:[{propertyId:301,propertySetId:302,propertySetName:'其他(Type)',name:'族名称',value:'槽式电缆桥架弯通',valueType:'IFCTEXT',unitId:null}],specificationProperties:[]};
 const v2={...evidence,schemaVersion:'bim-lw-engineering-classification-evidence/2',deriveEvidence:{...evidence.deriveEvidence,
  method:'IFC_REL_DEFINES_BY_TYPE_AND_SYSTEM_METADATA_V2',baseClassificationSha256:'e'.repeat(64),parserSha256:'f'.repeat(64),typeNameSource:'IfcTypeObject.Name',familyNameSource:'EXPLICIT_TYPE_PROPERTY_SET_ONLY',systemMembershipSource:'IfcRelAssignsToGroup.RelatingGroup',noInstanceNameInference:true,unprovidedUnitsNotAssumed:true,geometryConversionExecuted:false},
  types:[type],systems:[{systemId:501,systemGlobalId:'system-guid',systemName:'S（B） 11',ifcTypeClass:'IfcSystem',instanceCount:1}],memberships:[{systemId:501,relationshipId:601,localIds:[11]}],
  instances:[{...evidence.instances[0],typeGlobalId:type.typeGlobalId,typeName:type.typeName,systemIds:[501]}],unresolved:[{...evidence.unresolved[0],systemIds:[]}]};
 const result=validateEngineeringClassificationEvidence(v2,expected);
 assert.equal(result.typesById.get(101).familyName,'槽式电缆桥架弯通');
 assert.equal(result.byLocalId.get(11).typeName,'标准');assert.deepEqual(result.byLocalId.get(11).systemIds,[501]);
 assert.equal(result.systemsById.get(501).systemName,'S（B） 11');
 assert.throws(()=>validateEngineeringClassificationEvidence({...v2,instances:[{...v2.instances[0],typeGlobalId:'foreign-type'}]},expected),/CLASSIFICATION_METADATA_INVALID/);
 assert.throws(()=>validateEngineeringClassificationEvidence({...v2,memberships:[{systemId:501,relationshipId:601,localIds:[99]}]},expected),/CLASSIFICATION_METADATA_INVALID/);
});
