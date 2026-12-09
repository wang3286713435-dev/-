import test from 'node:test';import assert from 'node:assert/strict';
import {compileViewerVisibility,captureViewerVisibility,createViewerReviewIdentity} from '../src/viewer-live-viewpoint.mjs';
const ref={modelId:'m',revisionId:'r',sourceStableId:'guid'};
test('persisted hide references restore all parts and reject partial or unknown semantic objects',()=>{
 const context={refForId:id=>[7,8].includes(id)?ref:null,idsForRef:r=>r.sourceStableId==='guid'?[7,8]:null};
 const saved=captureViewerVisibility({manualHiddenIds:[7,8],tools:[],models:[],...context});assert.deepEqual(saved.manualHidden,[ref]);
 const restored=compileViewerVisibility(saved,context);assert.deepEqual(restored.manualHiddenIds,[7,8]);
 assert.throws(()=>captureViewerVisibility({manualHiddenIds:[7],tools:[],models:[],...context}),/完整/);
 assert.throws(()=>compileViewerVisibility({...saved,manualHidden:[{...ref,sourceStableId:'missing'}]},context),/不可用/);
});

test('fixed source references use existing semantic lookups without walking every model component',()=>{
 class LookupOnlyMap extends Map{[Symbol.iterator](){throw new Error('Unexpected whole-model identity traversal');}}
 const runtime=JSON.stringify(['pipes','same-guid']),ids=Object.freeze([101,102]);
 const semanticIndex={stableIdToLocalIds:new LookupOnlyMap([[runtime,ids]]),localIdToStableId:new Map([[101,runtime],[102,runtime]])};
 const component={stableId:runtime,source:{modelKey:'pipes',sourceStableId:'same-guid'}};
 const context=createViewerReviewIdentity({sources:[{key:'pipes',binding:{modelId:'m',revisionId:'r'}}],semanticIndex,
  componentData:{getComponent:id=>id===runtime?component:null},federated:true});
 assert.deepEqual(context.refForId(101),{modelId:'m',revisionId:'r',sourceStableId:'same-guid'});
 assert.strictEqual(context.idsForRef({modelId:'m',revisionId:'r',sourceStableId:'same-guid'}),ids);
 assert.equal(context.idsForRef({modelId:'other',revisionId:'r',sourceStableId:'same-guid'}),undefined);
});

test('shared IFC identities across professions resolve only their fixed source and complete geometry parts',()=>{
 const sources=['a','b'].map(id=>({key:id,binding:{modelId:id,revisionId:'r'}})),a=JSON.stringify(['a','same']),b=JSON.stringify(['b','same']);
 const semanticIndex={localIdToStableId:new Map([[1,a],[2,a],[3,b]]),stableIdToLocalIds:new Map([[a,[1,2]],[b,[3]]])};
 const componentData={getComponent:id=>id===a?{stableId:a,source:{modelKey:'a',sourceStableId:'same'}}:id===b?{stableId:b,source:{modelKey:'b',sourceStableId:'same'}}:null};
 const context=createViewerReviewIdentity({sources,semanticIndex,componentData,federated:true});
 assert.deepEqual(context.idsForRef({modelId:'a',revisionId:'r',sourceStableId:'same'}),[1,2]);
 assert.deepEqual(context.idsForRef({modelId:'b',revisionId:'r',sourceStableId:'same'}),[3]);
 assert.equal(context.idsForRef({modelId:'a',revisionId:'old',sourceStableId:'same'}),undefined);
 assert.equal(context.refForId(9),undefined);
 const saved=captureViewerVisibility({manualHiddenIds:[1,2],tools:[],models:[],...context});
 assert.deepEqual(compileViewerVisibility(saved,context).manualHiddenIds,[1,2]);
 assert.throws(()=>captureViewerVisibility({manualHiddenIds:[1],tools:[],models:[],...context}),/完整/);
 const single=createViewerReviewIdentity({sources:[sources[0]],semanticIndex:{localIdToStableId:new Map([[7,'single']]),stableIdToLocalIds:new Map([['single',[7,8]]])},componentData:{getComponent:()=>({stableId:'single'})}});
 assert.deepEqual(single.idsForRef({modelId:'a',revisionId:'r',sourceStableId:'single'}),[7,8]);
});
