import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { compileScript, parse } from 'vue/compiler-sfc';
import * as vue from 'vue';
import ts from 'typescript';
import { requestFixedModelViewerLaunch } from '@/api/fixed-model-viewer-launch';
import { hasProjectPermission } from '@/lib/project-roles';
import { createRouter, createMemoryHistory } from 'vue-router';
import { renderToString } from 'vue/server-renderer';

test('employee deep link issues only the path revision and drops the old launch when the project or permission changes', async t => {
  const route = vue.reactive({params:{modelId:'123',revisionId:'299'},query:{revisionId:'999',viewerUrl:'https://outside.invalid'}});
  const workspace = vue.ref({projectId:951,expiresAt:'2099-01-01T00:00:00Z'});
  const project = vue.ref(951), ctx = vue.ref({projectId:951,permissions:['BIM:VIEW:PROJECT']});
  const calls: string[][] = [];
  let late: (() => void) | undefined;
  const modules: Record<string, unknown> = {
    vue, 'vue-router':{useRoute:()=>route},
    '@/composables/useProjectWorkspace':{useProjectWorkspace:()=>({workspaceSession:workspace,projectId:project,context:ctx,pageState:vue.ref('ready'),errorMessage:vue.ref('')})},
    '@/api/fixed-model-viewer-launch':{requestFixedModelViewerLaunch},
    '@/lib/project-roles':{hasProjectPermission},
    '@/lib/session':{isWorkspaceSessionInvalid:()=>false},
    '@/api/collaboration':{friendlyCollaborationError:(error:Error)=>error.message},
    '@/api/models':{createBimLwV2ViewerLaunch:async (_:unknown,modelId:string,revisionId:string)=>{
      calls.push([modelId,revisionId]); if (revisionId==='300') await new Promise<void>(r=>{late=r;});
      return {projectId:'951',modelId,revisionId,allowedActions:['VIEW_MODEL'],artifactSetDigest:'f'.repeat(64),
        expiresAt:'2099-01-01T00:00:00Z',launchCode:'fixed-fixture'};
    }},
    '@/components/models/BimLwV2Viewer.vue':{},
  };
  const source = readFileSync(new URL('./FixedModelViewerView.vue',import.meta.url),'utf8');
  const compiled = compileScript(parse(source).descriptor,{id:'fixed-model-host-test'}).content;
  const code = ts.transpileModule(compiled,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText;
  type Setup = {opened:vue.Ref<{launch:{revisionId:string}}|null>};
  const mod = {exports:{} as {default:{setup:(props:object,ctx:object)=>Setup}}};
  new Function('require','exports','module',code)((key:string)=>{assert.ok(key in modules,key); return modules[key];},mod.exports,mod);
  const scope = vue.effectScope(), vm = scope.run(()=>mod.exports.default.setup({},{expose(){}}))!;
  t.after(()=>scope.stop());
  const settle = () => new Promise<void>(resolve=>setImmediate(resolve));
  await settle(); assert.deepEqual(calls,[['123','299']]); assert.equal(vm.opened.value?.launch.revisionId,'299');
  route.params.revisionId='300'; await settle(); assert.equal(vm.opened.value,null);
  project.value=952; await settle(); late!(); await settle(); assert.equal(vm.opened.value,null);
  ctx.value.permissions=[]; project.value=951; await settle();
  assert.deepEqual(calls,[['123','299'],['123','300']]); assert.equal(vm.opened.value,null);
  ctx.value.permissions=['BIM:VIEW:PROJECT']; workspace.value.expiresAt='2000-01-01T00:00:00Z'; await settle();
  assert.equal(calls.length,2); assert.equal(vm.opened.value,null);
});

test('both employee detail actions render a new-tab link to precisely the selected revision', async () => {
  const router = createRouter({history:createMemoryHistory(),routes:[{path:'/p/:projectId/models/:modelId/viewer/:revisionId',
    name:'project-model-shared-viewer',component:{}}]});
  for (const path of ['./ProjectModelDetailView.vue','../components/models/CollaborationBimLwViewerPanel.vue']) {
    const template = parse(readFileSync(new URL(path,import.meta.url),'utf8')).descriptor.template!.content;
    const link = [...template.matchAll(/<RouterLink\b[\s\S]*?<\/RouterLink>/g)]
      .map(m=>m[0]).find(part=>part.includes("name: 'project-model-shared-viewer'"));
    assert.ok(link);
    const selected = {status:'READY',revisionId:301,versionLabel:'V1',share:{publicUrl:'https://ignored.invalid/share'}};
    const app = vue.createSSRApp({template:link,setup:()=>({projectId:951,modelId:123,selectedRevision:selected,selected,
      canOpen:true,model:{modelName:'model'},timeline:{modelName:'model'}})});
    app.use(router);
    const html = await renderToString(app);
    assert.match(html,/target="_blank"/);
    assert.match(html,/rel="noopener noreferrer"/);
    assert.match(html,/href="\/p\/951\/models\/123\/viewer\/301"/);
  }
});
