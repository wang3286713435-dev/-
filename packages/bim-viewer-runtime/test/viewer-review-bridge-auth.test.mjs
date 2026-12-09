import test from 'node:test';import assert from 'node:assert/strict';
import {createCollaborationViewerReviewAuth} from '../src/viewer-review-bridge-auth.mjs';
const envelope=data=>new Response(JSON.stringify({code:'OK',data}),{headers:{'Content-Type':'application/json'}});
test('formal bridge login uses only cookie-bound login/enter with in-memory CSRF and never forwards workspace headers',async()=>{
 const calls=[],auth=createCollaborationViewerReviewAuth({projectId:'844',fetchImpl:async(path,init)=>{calls.push({path,init});if(path.endsWith('/password-login'))return envelope({userId:'1',displayName:'成员',accountType:'INTERNAL',expiresAt:'2026-11-20T00:00:00Z',csrfToken:'private-csrf',csrfExpiresAt:'2026-11-20T00:00:00Z'});if(path.endsWith('/844:enter'))return envelope({projectId:844,projectName:'福城南',expiresAt:'2026-11-20T00:00:00Z'});return new Response('{}',{status:403});}});
 await auth.login({loginName:'member',password:'private-password'});await auth.getStore();
 assert.deepEqual(JSON.parse(calls[0].init.body),{loginName:'member',password:'private-password'});assert.equal(calls[0].init.headers.get('X-CSRF-Token'),null);
 assert.equal(calls[1].path,'/api/collaboration/projects/844:enter');assert.equal(calls[1].init.headers.get('X-CSRF-Token'),'private-csrf');
 assert.equal(calls[1].init.headers.has('X-Collaboration-Session'),false);assert.equal(calls[1].init.headers.has('Origin'),false);assert.equal(calls.every(call=>call.init.credentials==='include'&&call.init.cache==='no-store'&&call.init.redirect==='error'),true);
 assert.equal(JSON.stringify(auth),'{}');auth.dispose();
});

test('CSRF rejection refreshes on Collab and replays only the blocked request, while ordinary 403 is not retried',async()=>{
 const calls=[];let blocked=true,deny=false;
 const authorization={projectId:'844',userId:'1',memberId:'2',principalKind:'INTERNAL',authVersion:1,expiresAt:'2026-11-20T00:00:00Z',bindingDigest:'a'.repeat(64),capabilities:{read:true,create:true,edit:true,delete:true,restore:true,attachImage:true}};
 const auth=createCollaborationViewerReviewAuth({projectId:'844',fetchImpl:async(path,init)=>{calls.push({path,headers:init.headers});if(path.endsWith('/password-login'))return envelope({userId:1,csrfToken:'first-private',csrfExpiresAt:'2026-11-20T00:00:00Z'});if(path.endsWith('/844:enter'))return envelope({projectId:'844'});if(path.endsWith('/csrf:bootstrap'))return envelope({csrfToken:'fresh-private',expiresAt:'2026-11-20T00:00:00Z'});if(path.endsWith('/auth/me'))return envelope(officialProfile({userId:1}));if(blocked){blocked=false;return new Response(JSON.stringify({code:'COLLABORATION_CSRF_INVALID'}),{status:403});}if(deny)return new Response(JSON.stringify({code:'COLLAB_FORBIDDEN'}),{status:403});return envelope(authorization);}});
 await auth.login({loginName:'member',password:'test-password'});const store=await auth.getStore();await store.authorize({projectId:'844',sources:[]});
 assert.equal(calls.filter(call=>call.path.endsWith('/csrf:bootstrap')).length,1);assert.equal(calls.at(-1).headers.get('X-CSRF-Token'),'fresh-private');
 deny=true;const before=calls.length;await assert.rejects(store.authorize({projectId:'844',sources:[]}),error=>error.status===403);assert.equal(calls.length,before+1);auth.dispose();
});

test('silent bootstrap coalesces its live session check and publishes only scoped status after project entry',async()=>{
 const calls=[],states=[];let resolveBootstrap;
 const auth=createCollaborationViewerReviewAuth({projectId:'844',onStateChange:state=>states.push(state),fetchImpl:async(path,init)=>{calls.push(path);if(path.endsWith('/csrf:bootstrap'))return new Promise(resolve=>resolveBootstrap=()=>resolve(envelope({csrfToken:'private-status-csrf',expiresAt:'2026-11-20T00:00:00Z'})));if(path.endsWith('/844:enter'))return envelope({projectId:844});throw new Error('Unexpected path');}});
 try{const controller=new AbortController(),cancelled=assert.rejects(auth.bootstrap({signal:controller.signal}),{name:'AbortError'}),first=auth.bootstrap(),second=auth.bootstrap();controller.abort();await cancelled;assert.equal(auth.getState().status,'checking');assert.equal(calls.length,1);resolveBootstrap();assert.deepEqual(await Promise.all([first,second]),[true,true]);assert.deepEqual(calls,['/api/collaboration/auth/csrf:bootstrap','/api/collaboration/projects/844:enter','/api/collaboration/auth/me']);assert.deepEqual(states,[{status:'checking',projectId:'844',projectAccess:'unknown'},{status:'authenticated',projectId:'844',projectAccess:'unknown'},{status:'authenticated',projectId:'844',projectAccess:'allowed'}]);assert(states.every(Object.isFrozen));assert.equal(JSON.stringify(states).includes('csrf'),false);await auth.getStore();}
 finally{auth.dispose();}
});

test('logout uses the true CSRF-protected endpoint and does not claim guest until the server responds',async()=>{
 const calls=[],states=[];let finishLogout;
 const auth=createCollaborationViewerReviewAuth({projectId:'844',onStateChange:state=>states.push(state.status),fetchImpl:async(path,init)=>{calls.push({path,init});if(path.endsWith('/password-login'))return envelope({csrfToken:'private-logout-csrf',csrfExpiresAt:'2026-11-20T00:00:00Z'});if(path.endsWith('/844:enter'))return envelope({projectId:844});if(path.endsWith('/logout'))return new Promise(resolve=>finishLogout=()=>resolve(envelope(null)));throw new Error('Unexpected path');}});
 try{await auth.login({loginName:'real-company-fixture',password:'not-a-real-password'});const old=await auth.getStore(),pending=auth.logout();assert.equal(auth.getState().status,'checking');assert.equal(calls.at(-1).path,'/api/collaboration/auth/logout');assert.equal(calls.at(-1).init.headers.get('X-CSRF-Token'),'private-logout-csrf');assert.equal(calls.at(-1).init.credentials,'include');finishLogout();assert.equal(await pending,true);assert.equal(auth.getState().status,'guest');assert.deepEqual(states,['checking','authenticated','authenticated','checking','guest']);const abort=new AbortController(),waiting=auth.getStore({signal:abort.signal});abort.abort();await assert.rejects(waiting,error=>error.name==='AbortError');assert(old);}
 finally{auth.dispose();}
});

test('failed logout stays unavailable rather than pretending that the server session was logged out',async()=>{
 const auth=createCollaborationViewerReviewAuth({projectId:'844',fetchImpl:async path=>path.endsWith('/password-login')?envelope({csrfToken:'private-csrf',csrfExpiresAt:'2026-11-20T00:00:00Z'}):path.endsWith('/844:enter')?envelope({projectId:844}):new Response('{}',{status:503})});
 try{await auth.login({loginName:'member',password:'fixture-password'});await assert.rejects(auth.logout(),error=>error.status===503);assert.equal(auth.getState().status,'unavailable');}finally{auth.dispose();}
});

test('a real root account without project access stays signed in with denied access and can perform real logout',async()=>{
 const states=[],calls=[],auth=createCollaborationViewerReviewAuth({projectId:'844',onStateChange:state=>states.push(state),fetchImpl:async(path,init)=>{calls.push({path,init});return path.endsWith('/csrf:bootstrap')?envelope({csrfToken:'private-csrf',expiresAt:'2026-11-20T00:00:00Z'}):path.endsWith('/logout')?envelope(null):new Response('{}',{status:403});}});
 try{assert.equal(await auth.bootstrap(),false);assert.deepEqual(auth.getState(),{status:'authenticated',projectId:'844',projectAccess:'denied'});await assert.rejects(auth.getStore(),error=>error.status===403);assert.deepEqual(states.map(state=>[state.status,state.projectAccess]),[['checking','unknown'],['authenticated','unknown'],['authenticated','denied']]);await auth.logout();assert.equal(calls.at(-1).path,'/api/collaboration/auth/logout');assert.equal(calls.at(-1).init.headers.get('X-CSRF-Token'),'private-csrf');assert.equal(auth.getState().status,'guest');}finally{auth.dispose();}
});

const flushProfile=async()=>{await new Promise(setImmediate);await new Promise(setImmediate);};
const officialProfile=(overrides={})=>({userId:7,username:'official.company.member',displayName:'官方成员',accountType:'COMPANY',expiresAt:'2026-11-20T00:00:00Z',...overrides});

test('a replacement bridge restores the server cookie account and reuses its confirmed profile and project store',async()=>{
 const calls=[],states=[],expiresAt='2099-01-01T00:00:00Z';let cookiePresent=false;
 const fetchImpl=async(path,init)=>{
  assert.equal(init.credentials,'include');calls.push(path);
  if(path.endsWith('/password-login')){cookiePresent=true;return envelope({userId:7,displayName:'官方成员',expiresAt,csrfToken:'private-login-csrf',csrfExpiresAt:expiresAt});}
  if(!cookiePresent)return new Response('{}',{status:401});
  if(path.endsWith('/csrf:bootstrap'))return envelope({csrfToken:'private-cookie-csrf',expiresAt});
  if(path.endsWith('/844:enter'))return envelope({projectId:844});
  if(path.endsWith('/auth/me'))return envelope(officialProfile({expiresAt}));
  throw new Error('Unexpected request');
 };
 const first=createCollaborationViewerReviewAuth({projectId:'844',fetchImpl});
 try{await first.login({loginName:'member',password:'fixture-password'});await flushProfile();}finally{first.dispose();}
 const restored=createCollaborationViewerReviewAuth({projectId:'844',fetchImpl,onStateChange:state=>states.push(state)}),before=calls.length;
 try{
  assert.equal(await restored.bootstrap(),true);await flushProfile();
  const ready=restored.getState(),store=await restored.getStore(),stateCount=states.length;
  assert.deepEqual(ready.profile,{displayName:'官方成员',username:'official.company.member'});
  assert.equal(await restored.bootstrap(),true);assert.equal(restored.getState(),ready);assert.equal(await restored.getStore(),store);assert.equal(states.length,stateCount);
  assert.deepEqual(calls.slice(before),['/api/collaboration/auth/csrf:bootstrap','/api/collaboration/projects/844:enter','/api/collaboration/auth/me']);
 }finally{restored.dispose();}
});

test('official profile is independent of project entry and never substitutes the login input for username',async()=>{
 const calls=[],states=[];let finishProfile;
 const auth=createCollaborationViewerReviewAuth({projectId:'844',onStateChange:state=>states.push(state),fetchImpl:async(path,init)=>{calls.push({path,init});if(path.endsWith('/password-login'))return envelope({userId:7,displayName:'官方姓名',csrfToken:'private-csrf',csrfExpiresAt:'2026-11-20T00:00:00Z'});if(path.endsWith('/844:enter'))return envelope({projectId:844});if(path.endsWith('/auth/me'))return new Promise(resolve=>finishProfile=()=>resolve(envelope(officialProfile())));throw new Error('Unexpected path');}});
 try{
  await auth.login({loginName:'13800000000',password:'fixture-not-real'});assert.deepEqual(auth.getState().profile,{displayName:'官方姓名',username:null});assert.equal(auth.getState().projectAccess,'allowed');assert.equal(auth.getProfileStatus(),'loading');await auth.getStore();
  const request=calls.find(call=>call.path==='/api/collaboration/auth/me');assert.equal(request.init.method,'GET');assert.equal(request.init.credentials,'include');assert.equal(request.init.cache,'no-store');assert.equal(request.init.redirect,'error');assert.equal(request.init.body,undefined);assert.equal(request.init.headers,undefined);
  finishProfile();await flushProfile();assert.deepEqual(auth.getState().profile,{displayName:'官方成员',username:'official.company.member'});assert.equal(auth.getProfileStatus(),'ready');assert.equal(auth.getState().projectAccess,'allowed');assert(Object.isFrozen(auth.getState().profile));assert.deepEqual(Object.keys(auth.getState().profile),['displayName','username']);assert.equal(JSON.stringify(auth.getState()).includes('13800000000'),false);assert.equal(JSON.stringify(auth.getState()).includes('private-csrf'),false);
 }finally{auth.dispose();assert.equal(auth.getState().profile,undefined);}
});

test('profile 403, 404 and temporary errors preserve real account and project authority with a partial official name',async()=>{
 for(const status of [403,404,503]){
  const auth=createCollaborationViewerReviewAuth({projectId:'844',fetchImpl:async path=>path.endsWith('/password-login')?envelope({userId:7,displayName:'真实姓名',csrfToken:'private-csrf',csrfExpiresAt:'2026-11-20T00:00:00Z'}):path.endsWith('/844:enter')?envelope({projectId:844}):new Response('{}',{status})});
  try{await auth.login({loginName:'typed-login-is-not-profile',password:'fixture-password'});await flushProfile();assert.equal(auth.getState().status,'authenticated');assert.equal(auth.getState().projectAccess,'allowed');assert.deepEqual(auth.getState().profile,{displayName:'真实姓名',username:null});assert.equal(auth.getProfileStatus(),'unavailable');await auth.getStore();}finally{auth.dispose();}
 }
});

test('restored root login without a live profile stays generic and a project denial retains true official account data',async()=>{
 for(const meStatus of [200,404]){
  const auth=createCollaborationViewerReviewAuth({projectId:'844',fetchImpl:async path=>path.endsWith('/csrf:bootstrap')?envelope({csrfToken:'private-csrf',expiresAt:'2026-11-20T00:00:00Z'}):path.endsWith('/auth/me')?(meStatus===200?envelope(officialProfile()):new Response('{}',{status:404})):new Response('{}',{status:403})});
  try{assert.equal(await auth.bootstrap(),false);await flushProfile();assert.equal(auth.getState().status,'authenticated');assert.equal(auth.getState().projectAccess,'denied');assert.deepEqual(auth.getState().profile,meStatus===200?{displayName:'官方成员',username:'official.company.member'}:undefined);await assert.rejects(auth.getStore(),error=>error.status===403);}finally{auth.dispose();}
 }
});

test('an actual root profile 401 clears identity and a late project response cannot restore the expired login',async()=>{
 let finishEnter,finishProfile;
 const auth=createCollaborationViewerReviewAuth({projectId:'844',fetchImpl:async path=>path.endsWith('/password-login')?envelope({userId:7,displayName:'旧姓名',csrfToken:'private-csrf',csrfExpiresAt:'2026-11-20T00:00:00Z'}):path.endsWith('/844:enter')?new Promise(resolve=>finishEnter=()=>resolve(envelope({projectId:844}))):new Promise(resolve=>finishProfile=()=>resolve(new Response('{}',{status:401})))});
 try{const pending=auth.login({loginName:'member',password:'fixture-password'}),cancelled=assert.rejects(pending,error=>error.name==='AbortError');await flushProfile();finishProfile();await flushProfile();assert.equal(auth.getState().status,'guest');assert.equal(auth.getState().profile,undefined);finishEnter();await cancelled;assert.equal(auth.getState().status,'guest');assert.equal(auth.getState().profile,undefined);}finally{auth.dispose();}
});

test('logout clears names and ignores an old profile response that arrives after session termination',async()=>{
 let finishProfile;
 const auth=createCollaborationViewerReviewAuth({projectId:'844',fetchImpl:async path=>path.endsWith('/password-login')?envelope({userId:7,displayName:'官方姓名',csrfToken:'private-csrf',csrfExpiresAt:'2026-11-20T00:00:00Z'}):path.endsWith('/844:enter')?envelope({projectId:844}):path.endsWith('/logout')?envelope(null):new Promise(resolve=>finishProfile=()=>resolve(envelope(officialProfile())))});
 try{await auth.login({loginName:'member',password:'fixture-password'});assert(auth.getState().profile);await auth.logout();assert.equal(auth.getState().status,'guest');assert.equal(auth.getState().profile,undefined);finishProfile();await flushProfile();assert.equal(auth.getState().profile,undefined);assert.equal(auth.getState().status,'guest');}finally{auth.dispose();}
});

test('a confirmed root account change revokes the old context before displaying the newly checked profile',async()=>{
 let finishFirstProfile,profileReads=0;const states=[],calls=[];
 const auth=createCollaborationViewerReviewAuth({projectId:'844',onStateChange:state=>states.push(state),fetchImpl:async path=>{calls.push(path);if(path.endsWith('/password-login'))return envelope({userId:7,displayName:'旧成员',csrfToken:'old-private',csrfExpiresAt:'2026-11-20T00:00:00Z'});if(path.endsWith('/csrf:bootstrap'))return envelope({csrfToken:'new-private',expiresAt:'2026-11-20T00:00:00Z'});if(path.endsWith('/844:enter'))return envelope({projectId:844});if(profileReads++===0)return new Promise(resolve=>finishFirstProfile=()=>resolve(envelope(officialProfile({userId:8,displayName:'新成员',username:'new.member'}))));return envelope(officialProfile({userId:8,displayName:'新成员',username:'new.member'}));}});
 try{await auth.login({loginName:'old-input',password:'fixture-password'});const before=states.length;finishFirstProfile();await flushProfile();assert.equal(calls.filter(path=>path.endsWith('/csrf:bootstrap')).length,1);assert(states.slice(before).some(state=>state.status==='checking'&&!state.profile));assert.deepEqual(auth.getState().profile,{displayName:'新成员',username:'new.member'});assert.equal(auth.getState().status,'authenticated');assert.equal(auth.getState().projectAccess,'allowed');}finally{auth.dispose();}
});

test('a late denial and a stale store cannot affect a newer confirmed account',async()=>{
 const expiresAt='2099-01-01T00:00:00Z';let actor=7,recordRequests=0,finishDenial;
 const auth=createCollaborationViewerReviewAuth({projectId:'844',fetchImpl:async(path,init)=>{
  if(path.endsWith('/password-login')){actor=JSON.parse(init.body).loginName==='old-member'?7:8;return envelope({userId:actor,expiresAt,csrfToken:'private-csrf',csrfExpiresAt:expiresAt});}
  if(path.endsWith('/844:enter'))return envelope({projectId:844});
  if(path.endsWith('/auth/me'))return envelope(officialProfile({userId:actor,username:`official.member.${actor}`,expiresAt}));
  recordRequests++;return new Promise(resolve=>finishDenial=()=>resolve(new Response('{}',{status:401})));
 }});
 const binding={projectId:'844',sources:[]};
 try{
  await auth.login({loginName:'old-member',password:'fixture-password'});await flushProfile();const oldStore=await auth.getStore();
  const inFlight=assert.rejects(oldStore.authorize(binding),{name:'AbortError'});assert.equal(recordRequests,1);
  await auth.login({loginName:'new-member',password:'fixture-password'});await flushProfile();const currentStore=await auth.getStore();
  finishDenial();await inFlight;await assert.rejects(oldStore.authorize(binding),{name:'AbortError'});
  assert.equal(recordRequests,1);assert.equal(await auth.getStore(),currentStore);assert.equal(auth.getState().projectAccess,'allowed');assert.equal(auth.getState().profile.username,'official.member.8');
 }finally{auth.dispose();}
});

test('a replacement Cookie cannot replay either concurrent mutation while its actor is being checked',async()=>{
 const expiresAt='2099-01-01T00:00:00Z',mutationTokens=[];let actor=7,holdVerification=false,finishVerification,renewals=0;
 const auth=createCollaborationViewerReviewAuth({projectId:'844',fetchImpl:async(path,init)=>{
  if(path.endsWith('/password-login'))return envelope({userId:7,expiresAt,csrfToken:'old-actor-csrf',csrfExpiresAt:expiresAt});
  if(path.endsWith('/844:enter'))return envelope({projectId:844});
  if(path.endsWith('/csrf:bootstrap')){renewals++;return envelope({csrfToken:'replacement-actor-csrf',expiresAt});}
  if(path.endsWith('/auth/me')){
   const response=envelope(officialProfile({userId:actor,username:`official.member.${actor}`,expiresAt}));
   if(holdVerification){holdVerification=false;return new Promise(resolve=>finishVerification=()=>resolve(response));}
   return response;
  }
  assert.equal(init.method,'DELETE');const token=init.headers.get('X-CSRF-Token');mutationTokens.push(token);
  return token==='replacement-actor-csrf'?new Response(null,{status:204}):new Response(JSON.stringify({code:'COLLABORATION_CSRF_INVALID'}),{status:403});
 }});
 try{
  await auth.login({loginName:'old-member',password:'fixture-password'});await flushProfile();const oldStore=await auth.getStore();
  actor=8;holdVerification=true;
  const first=assert.rejects(oldStore.delete('first-record',{expectedVersion:1}),{name:'AbortError'});await flushProfile();assert(finishVerification);
  const second=assert.rejects(oldStore.delete('second-record',{expectedVersion:1}),{name:'AbortError'});await flushProfile();
  assert.equal(renewals,1);assert.deepEqual(mutationTokens,['old-actor-csrf','old-actor-csrf']);
  finishVerification();await Promise.all([first,second]);await flushProfile();
  assert.deepEqual(mutationTokens,['old-actor-csrf','old-actor-csrf']);assert.equal(auth.getState().profile.username,'official.member.8');assert.equal(auth.getState().projectAccess,'allowed');
 }finally{auth.dispose();}
});

test('official root deadlines clear only the current local identity and late actor timers cannot expire a newer login',async()=>{
 const start=Date.parse('2026-11-16T16:00:00Z'),pending=new Map(),history=new Map(),calls=[],expiryNotices=[];let now=start,sequence=0,actor=1;
 const clock={now:()=>now,schedule(callback,delay){const id=++sequence;pending.set(id,{callback,delay});history.set(id,callback);return id;},cancel(id){pending.delete(id);}};
 const iso=seconds=>new Date(start+seconds*1000).toISOString();
 const auth=createCollaborationViewerReviewAuth({projectId:'844',clock,onNeedsLogin:error=>{if(error?.code==='ROOT_SESSION_EXPIRED')expiryNotices.push(error);},fetchImpl:async(path,init)=>{
  calls.push(path);
  if(path.endsWith('/password-login')){actor=JSON.parse(init.body).loginName==='first-company-member'?1:2;return envelope({userId:actor,displayName:actor===1?'第一位成员':'第二位成员',expiresAt:iso(actor===1?10:40),csrfToken:'private-csrf',csrfExpiresAt:'2099-01-01T00:00:00Z'});}
  if(path.endsWith('/csrf:bootstrap'))return envelope({csrfToken:'private-check-csrf',expiresAt:'2099-01-01T00:00:00Z'});
  if(path.endsWith('/844:enter'))return envelope({projectId:844});
  if(path.endsWith('/auth/me'))return actor===1?new Response('{}',{status:404}):envelope(officialProfile({userId:2,displayName:'第二位成员',username:'second.official.member',expiresAt:iso(60)}));
  throw new Error('Unexpected request, especially server logout');
 }});
 try{
  await auth.login({loginName:'first-company-member',password:'fixture-password'});await flushProfile();const firstTimer=[...pending.keys()][0];assert.equal(pending.size,1);assert.equal(pending.get(firstTimer).delay,10000,'root deadline comes from official login expiresAt rather than the distant CSRF expiry');
  await auth.login({loginName:'second-company-member',password:'fixture-password'});await flushProfile();assert.equal(pending.size,1);assert.equal(pending.has(firstTimer),false);assert.deepEqual(auth.getState().profile,{displayName:'第二位成员',username:'second.official.member'});
  now=start+15000;history.get(firstTimer)();assert.equal(auth.getState().status,'authenticated');assert.equal(auth.getState().profile.displayName,'第二位成员');
  const beforeCheckTimer=[...pending.keys()][0];await auth.bootstrap({force:true});await flushProfile();assert.equal(pending.size,1);assert.equal(pending.has(beforeCheckTimer),false);now=start+45000;history.get(beforeCheckTimer)();assert.equal(auth.getState().status,'authenticated','a cancelled timer from a previous explicit check cannot clear the current actor');
  const activeId=[...pending.keys()][0],active=pending.get(activeId).callback,requestCount=calls.length;now=start+60000;pending.delete(activeId);active();
  assert.equal(auth.getState().status,'guest');assert.equal(auth.getState().profile,undefined);assert.equal(auth.getState().projectAccess,'unknown');assert.equal(auth.getSessionExpired(),true);assert.equal(expiryNotices.length,1);assert.match(expiryNotices[0].message,/过期/);await assert.rejects(auth.getStore(),error=>error.status===401);assert.equal(await auth.bootstrap(),false);assert.equal(calls.length,requestCount,'local expiry neither logs out nor renews the server session');assert.equal(calls.some(path=>path.endsWith('/logout')),false);assert.equal(pending.size,0);
  active();assert.equal(expiryNotices.length,1,'a repeated stale timer must not issue another expiry notification');
 }finally{auth.dispose();assert.equal(pending.size,0);history.get(1)?.();assert.equal(auth.getState().profile,undefined);assert.equal(auth.getState().status,'unavailable');}
});
