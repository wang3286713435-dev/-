import {mountViewer} from '../../../../packages/bim-viewer-runtime/src/main.js';
import {createViewerSampleAccess} from '../../../../packages/bim-viewer-runtime/src/viewer-sample-access.mjs';
import {createViewerReviewStore} from '../../../../packages/bim-viewer-runtime/src/viewer-review-store.mjs';
const form=document.querySelector('#candidate-login-form'),message=document.querySelector('#candidate-login-status');
let mounting=false,loginGeneration=0,releaseCurrent=()=>{};
form.addEventListener('submit',async event=>{
 event.preventDefault();if(mounting)return;mounting=true;const generation=++loginGeneration;releaseCurrent();const button=form.querySelector('button');button.disabled=true;message.textContent='正在登录隔离测试项目…';
 try{
  const response=await fetch('/api/collaboration/auth/password-login',{method:'POST',credentials:'include',headers:{'Content-Type':'application/json'},body:JSON.stringify({loginName:document.querySelector('#candidate-username').value.trim(),password:document.querySelector('#candidate-password').value})});
  if(!response.ok)throw new Error(response.status>=500?'测试服务暂未就绪，请稍后重试':response.status===401?'测试账号或密码不正确':'测试账号登录暂不可用');const login=await response.json();if(login.code!=='OK')throw new Error('测试账号登录失败');
  const entered=await fetch('/api/collaboration/projects/503:enter',{method:'POST',credentials:'include'});if(!entered.ok)throw new Error(entered.status>=500?'测试项目服务暂未就绪，请稍后重试':'没有此测试项目的访问权限');const workspace=(await entered.json()).data;
  if(typeof workspace?.sessionToken!=='string')throw new Error('项目会话建立失败');let sessionToken=workspace.sessionToken;
  let viewer=null,invalidated=false,expiryTimer=null,permissionTimer=null;
  const invalidate=()=>{
   if(invalidated||generation!==loginGeneration)return;invalidated=true;sessionToken=null;clearTimeout(expiryTimer);clearInterval(permissionTimer);
   void viewer?.dispose();document.querySelector('#app').hidden=true;document.querySelector('#candidate-login').hidden=false;
   message.textContent='项目访问权限已失效，请重新登录测试项目';mounting=false;button.disabled=false;
  };
  const responseCaps=await fetch('/api/collaboration/projects/503/viewer-resources:capabilities',{credentials:'include',cache:'no-store',headers:{'X-Collaboration-Session':sessionToken}});
  if(!responseCaps.ok)throw new Error('当前测试成员没有此固定模型的访问权限');const envelope=await responseCaps.json();if(envelope.code!=='OK')throw new Error('固定模型授权校验失败');
  const access=createViewerSampleAccess({origin:location.origin,capabilities:envelope.data,getSessionHeader:()=>sessionToken,onInvalidated:invalidate});
  const store=createViewerReviewStore({projectId:'503',headers:()=>({'X-Collaboration-Session':sessionToken})});
  document.querySelector('#candidate-password').value='';document.querySelector('#candidate-login').hidden=true;document.querySelector('#app').hidden=false;
  const expiresAt=Date.parse(envelope.data.expiresAt),serverNow=Date.parse(envelope.timestamp);
  if(!Number.isFinite(expiresAt)||!Number.isFinite(serverNow)||expiresAt<=serverNow)throw new Error('项目授权已到期，请重新登录');
  const monotonicStart=performance.now(),remaining=expiresAt-serverNow;
  expiryTimer=setTimeout(invalidate,remaining);
  permissionTimer=setInterval(async()=>{if(invalidated)return;if(performance.now()-monotonicStart>=remaining){invalidate();return;}try{const probe=await fetch('/api/collaboration/projects/503/viewer-resources:capabilities',{cache:'no-store',headers:{'X-Collaboration-Session':sessionToken}});if(probe.status===401||probe.status===403)invalidate();}catch{/* Keep the known expiry; never reload the page or reuse a denied resource. */}},60000);
  const validityCheck=()=>{if(document.hidden===false&&performance.now()-monotonicStart>=remaining)invalidate();};document.addEventListener('visibilitychange',validityCheck);
  releaseCurrent=()=>{clearTimeout(expiryTimer);clearInterval(permissionTimer);document.removeEventListener('visibilitychange',validityCheck);sessionToken=null;void viewer?.dispose();};
  viewer=mountViewer({mode:'sample',sampleFederation:true,title:'福城南总图 · 独立候选 0.4.0-candidate.6',workerPath:new URL('./fragments-worker.mjs',location.href).pathname,
    sampleFetch:access.fetch,sampleAllowedActions:access.getAllowedActions,accessValidity:{expiresAtUnix:Math.floor(expiresAt/1000),serverNowUnix:Math.floor(serverNow/1000)},review:{projectId:'503',store}});
  // Candidate-only acceptance handle. Credentials remain in this host closure.
  globalThis.__viewerCandidate=viewer;
  await viewer.ready;
  if(import.meta.hot)import.meta.hot.dispose(releaseCurrent);
 }catch(error){releaseCurrent();message.textContent=error.message||'候选启动失败，请重试';mounting=false;button.disabled=false;if(!globalThis.__viewerCandidate||globalThis.__viewerCandidate.getState().disposed){document.querySelector('#candidate-login').hidden=false;document.querySelector('#app').hidden=true;}}
});
