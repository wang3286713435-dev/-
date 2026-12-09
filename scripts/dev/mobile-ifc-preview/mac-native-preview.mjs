#!/usr/bin/env node
// Independent LOCAL_PREVIEW_ONLY packaging. No standard candidate pipeline/evidence forgery.
import { randomUUID } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, renameSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { convertIfcToFragments } from '/app/dist/src/fragments-converter.js';
import { inspectFragments, validateSpatialTree } from '/app/dist/src/fragments-inspector.js';
import { renderFragmentsSurfacePreview } from '/app/dist/src/surface-preview.js';
import { jsonBytes } from '/app/dist/src/candidate-pipeline.js';
import { PROFILE, sha256, compareSemanticCoverage, shardProperties } from './mac-native-preview-core.mjs';
import { probeGeometryFrame } from './mac-native-unit-probe.mjs';

const FRAGMENTS_IMAGE='sha256:e828d3b1f631246bb3ecdec5c32aa02922eb9f12a22a937261e308bed583d30a';
const IFC_IMAGE='sha256:c0905b8867e4ceee024063351479493454f6fe9bb35fc4ae8bb35a5259550ab2';
const args=new Map();
for(let i=2;i<process.argv.length;i+=2){if(args.has(process.argv[i])||!process.argv[i+1])throw new Error('Duplicate/missing argument');args.set(process.argv[i],process.argv[i+1]);}
const input=args.get('--input'),semanticPath=args.get('--semantic-inventory'),output=args.get('--output');
const fragmentsImage=args.get('--fragments-image-digest'),ifcImage=args.get('--ifc-image-digest'),modelId=args.get('--model-id');
if(!input||!semanticPath||!output||fragmentsImage!==FRAGMENTS_IMAGE||ifcImage!==IFC_IMAGE||!/^bimmodel_[a-f0-9]{64}$/.test(modelId??''))throw new Error('Missing pinned local preview identity');
if(existsSync(output))throw new Error('Output exists; never overwrite an attempt');
const log=value=>console.log(JSON.stringify({profile:PROFILE,...value}));
const before=statSync(input),source=readFileSync(input),sourceChecksum=sha256(source);
const semanticBytes=readFileSync(semanticPath),semantic=JSON.parse(semanticBytes);
if(modelId!=='bimmodel_'+sourceChecksum||semantic.schemaVersion!=='bim-lw-local-semantic-inventory/1'
    ||semantic.source.checksum!==sourceChecksum||semantic.source.sizeBytes!==source.byteLength
    ||semantic.provenance.geometryCreateShapeCalled!==false||semantic.provenance.independentGeometryValidation!=='NOT_COMPLETED')throw new Error('Source/semantic provenance mismatch');
log({phase:'SOURCE_SEMANTIC_INVENTORY_VERIFIED',sourceBytes:source.byteLength,sourceChecksum,sourceProductCount:semantic.products.length});
const frame=await probeGeometryFrame();
log({phase:'PINNED_CONVERTER_SI_FRAME_PROBED',probeCount:frame.actualGeometryProbes.length});
const fragments=await convertIfcToFragments(source,{modelId});
const fragmentSha256=sha256(fragments);
log({phase:'FRAGMENTS_CONVERTED',fragmentsBytes:fragments.byteLength,fragmentSha256});
const inspection=inspectFragments(modelId,fragments),tree=validateSpatialTree(inspection.relations.spatialTree);
if(!inspection.modelMetadata.triangleCount||!inspection.componentIndex.components.length)throw new Error('No rendered/pickable geometry');
const coverage=compareSemanticCoverage(semantic,inspection.componentIndex.components);
const staging=join(dirname(output),'.mac-native-staging-'+randomUUID());
mkdirSync(staging,{mode:0o700});mkdirSync(join(staging,'properties'),{mode:0o700});
const artifacts=[];
function write(path,content){writeFileSync(join(staging,path),content,{flag:'wx',mode:0o600});}
function artifact(slot,path,content,mimeType='application/json'){
  write(path,content);const descriptor={slot,path,checksum:sha256(content),sizeBytes:content.byteLength,mimeType};artifacts.push(descriptor);return descriptor;
}
artifact('FRAGMENTS_MODEL','model.frag',fragments,'application/vnd.zhuoyu.bim.fragments');
artifact('COMPONENT_INDEX','component-index.json',jsonBytes(inspection.componentIndex));
artifact('RELATIONS','relations.json',jsonBytes(inspection.relations));
artifact('MODEL_METADATA','model-metadata.json',jsonBytes(inspection.modelMetadata));
const propertyResult=shardProperties(inspection.properties,inspection.componentIndex.components,jsonBytes,write);
const {summary:summaryData,shards,...propertyStats}=propertyResult;
const summary=artifact('LOCAL_PROPERTIES_SUMMARY','properties.json',jsonBytes(summaryData));
log({phase:'COMPLETE_PROPERTIES_SHARDED',shardCount:shards.length,...propertyStats,summaryBytes:summary.sizeBytes});
const thumbnail=renderFragmentsSurfacePreview(modelId,fragments,{width:512,height:512});
const preview=renderFragmentsSurfacePreview(modelId,fragments,{width:1600,height:900});
artifact('THUMBNAIL_IMAGE','thumbnail.png',thumbnail.png,'image/png');
artifact('PREVIEW_IMAGE','preview.png',preview.png,'image/png');
const ids=new Set(inspection.componentIndex.components.map(x=>x.localId)),assigned=new Set(),pending=[...inspection.relations.spatialTree];
while(pending.length){const node=pending.pop();if(ids.has(node.localId))assigned.add(node.localId);pending.push(...node.children);}
const warnings=['INDEPENDENT_GEOMETRY_VALIDATION_NOT_COMPLETED','SEMANTIC_REPRESENTATION_COVERAGE_ONLY','NONSTANDARD_LOCAL_PROPERTIES_LAYOUT'];
if(propertyStats.originalPropertiesJsonBytes>128*1024*1024)warnings.push('STANDARD_PROPERTIES_BUDGET_EXCEEDED');
if(coverage.missingCandidates.length)warnings.push('SEMANTIC_CANDIDATES_WITHOUT_FRAGMENTS_GEOMETRY');
if(coverage.extraGeometry.length)warnings.push('FRAGMENTS_GEOMETRY_OUTSIDE_SEMANTIC_CANDIDATES');
if(assigned.size<ids.size)warnings.push('UNASSIGNED_SPATIAL_COMPONENTS');
const geometryUnit={evidence:'CONVERTER_GEOMETRY_FRAME',symbol:'m',metersPerUnit:1,fragmentSha256};
const geometryFrameEvidence={...frame,converterImageDigest:FRAGMENTS_IMAGE,fragmentSha256};
const quality={schemaVersion:'bim-lw-local-preview-quality/1',profile:PROFILE,status:'LOCAL_PREVIEW_VERIFIED',
  publicationState:'LOCAL_PREVIEW_ONLY',readyForBimView:false,standardCandidateCompliant:false,
  independentGeometryValidation:'NOT_COMPLETED',validationProfile:'SEMANTIC_REPRESENTATION_COVERAGE',warnings,
  standardCandidate:{accepted:false,reason:'INDEPENDENT_GEOMETRY_VALIDATION_NOT_COMPLETED',originalPropertiesJsonBytes:propertyStats.originalPropertiesJsonBytes,standardPropertiesBudgetBytes:128*1024*1024},
  sourceRepresentationCoverage:coverage,geometryUnit,geometryFrameEvidence,
  geometry:{nonEmpty:true,triangleCount:inspection.modelMetadata.triangleCount,sourceIdentityJoinsVerified:true},
  properties:{completeOriginalRecordsPreserved:true,recordCount:shards.length,summaryOnly:true,...propertyStats},
  relations:{...tree,spatialRootCount:inspection.relations.spatialTree.length,spatiallyAssignedPickableComponents:assigned.size,unassignedPickableComponents:ids.size-assigned.size,assignmentComplete:assigned.size===ids.size},
  images:{thumbnail:{width:thumbnail.width,height:thumbnail.height,renderedTriangleCount:thumbnail.renderedTriangleCount,visiblePixelCount:thumbnail.visiblePixelCount},
    preview:{width:preview.width,height:preview.height,renderedTriangleCount:preview.renderedTriangleCount,visiblePixelCount:preview.visiblePixelCount,actualFragmentsSurfaceRender:true}},
  sourceSemanticInventory:{checksum:sha256(semanticBytes),sizeBytes:semanticBytes.byteLength,provenance:semantic.provenance},
};
artifact('QUALITY_REPORT','quality-report.json',jsonBytes(quality));
const config={profile:PROFILE,propertiesLayout:'PER_COMPONENT',summaryContent:'SCALAR_ATTRIBUTES_ONLY',shardContent:'COMPLETE_ORIGINAL_RECORD',
  ifcAnalysis:{profile:'SEMANTIC_REPRESENTATION_COVERAGE',imageDigest:IFC_IMAGE,independentGeometryValidation:'NOT_COMPLETED',helperSha256:semantic.provenance.helperSha256},
  fragments:{packageVersion:'3.4.7',webIfcVersion:'0.0.77',compressed:true,coordinateToOrigin:true,includeUniqueAttributes:true,includeRelationNames:true},
  thumbnail:{width:512,height:512,renderer:'SOFTWARE_SURFACE_V1'},preview:{width:1600,height:900,renderer:'SOFTWARE_SURFACE_V1'}};
const helperFiles=['mac-native-preview.mjs','mac-native-preview-core.mjs','mac-native-unit-probe.mjs'].map(name=>({name,checksum:sha256(readFileSync(new URL(name,import.meta.url)))}));
const after=statSync(input),afterChecksum=sha256(readFileSync(input));
if(before.size!==after.size||before.mtimeMs!==after.mtimeMs||sourceChecksum!==afterChecksum)throw new Error('Original IFC changed during conversion');
const manifest={manifestSchemaVersion:'bim-lw-local-preview-artifact-set/1',profile:PROFILE,publicationState:'LOCAL_PREVIEW_ONLY',readyForBimView:false,standardCandidateCompliant:false,modelId,
  binding:{state:'LOCAL_UNBOUND_PREVIEW',revisionId:null,artifactSetId:null},checksumAlgorithm:'SHA-256',
  source:{format:'IFC',ifcSchema:inspection.modelMetadata.ifcSchema,checksum:sourceChecksum,sizeBytes:source.byteLength,checksumAfter:afterChecksum},
  converter:{name:'THAT_OPEN_FRAGMENTS',version:'3.4.7',webIfcVersion:'0.0.77',workerBuildId:FRAGMENTS_IMAGE},
  localPackager:{name:'mac-native-preview.mjs',checksum:helperFiles[0].checksum,helpers:helperFiles,standardCandidatePipelineModified:false},
  config:{hash:sha256(jsonBytes(config)),parameters:config},geometryUnit,geometryFrameEvidence,
  sourceRepresentationCoverage:coverage,artifacts,
  localPreview:{independentGeometryValidation:'NOT_COMPLETED',validationProfile:'SEMANTIC_REPRESENTATION_COVERAGE',
    properties:{layout:'PER_COMPONENT',summary:{path:summary.path,checksum:summary.checksum,sizeBytes:summary.sizeBytes},
      ...propertyStats,standardPropertiesBudgetBytes:128*1024*1024,shardSchemaVersion:'bim-lw-local-component-properties/1',recordCount:shards.length,shards}}};
write('manifest.json',jsonBytes(manifest));
renameSync(staging,output);
log({phase:'LOCAL_PREVIEW_ONLY',output,componentCount:shards.length,triangleCount:inspection.modelMetadata.triangleCount,
  semanticMissingCount:coverage.missingCandidates.length,semanticExtraCount:coverage.extraGeometry.length,
  fragmentsBytes:fragments.byteLength,manifestSha256:sha256(jsonBytes(manifest)),independentGeometryValidation:'NOT_COMPLETED'});
