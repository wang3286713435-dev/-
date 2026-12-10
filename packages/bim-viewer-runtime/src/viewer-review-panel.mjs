import {createViewerAnnotationEditor} from './viewer-annotation-editor.mjs';
import {createViewerReviewDraft} from './viewer-review-draft.mjs';
import {createViewerReviewLoading} from './viewer-review-loading.mjs';

/** Team UI uses only its authenticated host adapter; no local persistence fallback. */
export function createViewerReviewPanel({container,toolbar,document=container.ownerDocument,store,getSnapshot,getBinding=()=>getSnapshot().binding,restoreSnapshot,captureImage,onOpen=()=>{},onLoginRequired,allowed=true}){
 const cleanups=[],el=(tag,text)=>{const node=document.createElement(tag);if(text)node.textContent=text;return node;};
 const listen=(node,type,callback)=>{node.addEventListener(type,callback);cleanups.push(()=>node.removeEventListener(type,callback));};
 const button=(text,callback)=>{const node=el('button',text);node.type='button';listen(node,'click',callback);return node;};
 let disposed=false,busy=false,accessAllowed=allowed===true,disabledReason='登录并获得项目授权后使用',records=[],authorization=null,epoch=0,offset=0,operationAbort=null;
 let offersLogin=!accessAllowed&&typeof onLoginRequired==='function';
 const lifetime=new AbortController(),hostStore=store;
 if(hostStore){const optionIndex={authorize:1,list:1,...(typeof hostStore.load==='function'?{load:1}:{}),get:2,create:1,update:2,delete:1,restore:1,attachImage:2,readImage:2};
  store=Object.fromEntries(Object.entries(optionIndex).map(([method,index])=>[method,async(...args)=>{
    if(disposed||!accessAllowed)throw new DOMException('Review panel unavailable','AbortError');const signals=[args[index]?.signal,operationAbort?.signal,lifetime.signal].filter(Boolean),combined=signals.length===1?signals[0]:AbortSignal.any(signals);args[index]={...args[index],signal:combined};
    const value=await hostStore[method](...args);if(disposed||!accessAllowed||combined.aborted)throw new DOMException('Review panel unavailable','AbortError');return value;
  }]));
 }
 const trigger=button('视点',activate);trigger.id='review-toggle';trigger.className='viewer-toolbar__button';trigger.textContent='';const icon=el('span');icon.className='viewer-toolbar__icon';icon.dataset.icon='review';icon.setAttribute('aria-hidden','true');const triggerLabel=el('span','视点');triggerLabel.className='viewer-toolbar__label';trigger.append(icon,triggerLabel);trigger.setAttribute('aria-label','共享视点与截图批注');trigger.title='共享视点与截图批注';toolbar.insertBefore(trigger,toolbar.querySelector('#tools-toggle'));
 const panel=el('section');panel.className='viewer-review-panel';panel.hidden=true;panel.setAttribute('aria-label','共享视点与截图批注');
 const heading=el('header');heading.append(el('strong','共享视点与批注'),button('关闭',close));
 const name=el('input');name.placeholder='视点或批注名称';name.maxLength=160;name.setAttribute('aria-label','视点或批注名称');
 const message=el('p');message.setAttribute('role','status');const actions=el('div');actions.className='viewer-review-row';
 const saveView=button('保存当前视点',()=>void run(saveViewpoint)),capture=button('截图批注',()=>void run(newAnnotation)),refresh=button('刷新',()=>void run(load));actions.append(saveView,capture,refresh);
 const deleted=el('input');deleted.type='checkbox';const label=el('label');label.append(deleted,document.createTextNode('包含已删除'));listen(deleted,'change',()=>{offset=0;void run(load);});
 const list=el('div');list.className='viewer-review-list';const pagination=el('div');pagination.className='viewer-review-row';const prev=button('上一页',()=>{offset=Math.max(0,offset-5);void run(load);}),next=button('下一页',()=>{offset+=5;void run(load);});pagination.append(prev,next);
 panel.append(heading,name,actions,message,label,list,pagination);container.append(panel);
 let editorSave=null,activeDraft=null,viewpointDraft=null,loadingViewpoint=null;
 const rowCleanups=[],rowControls=[];
 const rowButton=(text,callback,permitted=true)=>{const node=el('button',text);node.type='button';node.addEventListener('click',callback);rowControls.push({node,permitted});rowCleanups.push(()=>node.removeEventListener('click',callback));return node;};
 const annotationEditor=createViewerAnnotationEditor({container,document,onClose:()=>{editorSave=null;activeDraft?.dispose();activeDraft=null;},onSave:async input=>{if(!editorSave)throw new Error('批注编辑已失效');return editorSave(input);}});
 const reviewLoading=createViewerReviewLoading({container:document.body??container,document});
 function enabled(){for(const node of [saveView,capture])node.disabled=!accessAllowed||busy||!authorization?.capabilities.create;refresh.disabled=!accessAllowed||busy||!store;trigger.disabled=!accessAllowed&&!offersLogin;trigger.title=accessAllowed?'共享视点与截图批注':offersLogin?'打开账号面板':disabledReason;trigger.setAttribute('aria-label',accessAllowed?'共享视点与截图批注':`共享视点与截图批注，${trigger.title}`);trigger.setAttribute('aria-pressed',String(!panel.hidden));panel.setAttribute('aria-busy',String(busy));prev.disabled=!accessAllowed||busy||offset===0;next.disabled=!accessAllowed||busy||records.length<5;deleted.disabled=!accessAllowed||busy;for(const{node,permitted}of rowControls)node.disabled=!accessAllowed||busy||!permitted;}
 function assertCurrent(stamp){if(disposed||!accessAllowed||stamp!==epoch||operationAbort?.signal.aborted)throw new DOMException('共享操作已取消','AbortError');}
 async function measured(name,task){const performance=document.defaultView?.performance??globalThis.performance,start=performance?.now?.();try{return await task();}finally{if(Number.isFinite(start))try{performance.clearMeasures(name);performance.measure(name,{start,duration:Math.max(0,performance.now()-start)});}catch{/* Older engines may not support measure options. */}}}
 async function restoreCurrent(snapshot,stamp){assertCurrent(stamp);message.textContent='正在恢复模型视点…';loadingViewpoint?.setPhase('正在恢复视点…');const restored=await measured('viewer.review.restore.total',()=>restoreSnapshot(snapshot,{signal:operationAbort?.signal}));assertCurrent(stamp);return restored;}
 async function run(task,{viewpoint=false}={}){
  if(disposed||busy||!accessAllowed)return;
  const job=new AbortController();operationAbort=job;busy=true;enabled();let feedback=null;
  try{
   if(viewpoint){message.textContent='正在加载视点…';feedback=reviewLoading.start({signal:job.signal,onCancel:error=>job.abort(error)});loadingViewpoint=feedback;await measured('viewer.review.feedback.paint',()=>feedback.painted);}
   if(disposed||!accessAllowed||job.signal.aborted)throw new DOMException('共享操作已取消','AbortError');
   await task();
  }catch(error){if(!disposed&&!job.signal.aborted){if(error?.status===401)setAllowed(false,{reason:'登录已失效，请重新登录',loginRequired:true});else if(error?.status===403)setAllowed(false,{reason:'当前账号没有此模型的项目权限'});else message.textContent=error.message||'共享操作失败，请重试';}}
  finally{feedback?.finish();if(loadingViewpoint===feedback)loadingViewpoint=null;if(operationAbort===job){if(viewpoint&&job.signal.aborted)message.textContent=job.signal.reason?.message==='加载已取消，请重试'?'加载已取消，请重试':'已取消打开视点';operationAbort=null;busy=false;enabled();}}
 }
 async function load(){
  message.textContent='正在读取共享记录…';
  if(!store){authorization=null;records=[];list.replaceChildren();message.textContent='团队视点与批注需在项目工作区登录后使用';return;}
  const stamp=++epoch,binding=getBinding(),options={includeDeleted:deleted.checked,offset,limit:5};authorization=null;enabled();
  let result;if(store.load)result=await store.load(binding,options);else{const verified=await store.authorize(binding);if(!verified?.capabilities.read)throw Object.assign(new Error('当前账号没有共享记录读取权限'),{status:403});result={authorization:verified,records:await store.list(binding,options)};}
  if(disposed||!accessAllowed||stamp!==epoch)return;if(!result.authorization?.capabilities.read)throw Object.assign(new Error('当前账号没有共享记录读取权限'),{status:403});authorization=result.authorization;records=result.records;render();message.textContent=records.length?'视点与批注由项目成员共享':'暂无共享记录';
 }
 function render(){rowCleanups.splice(0).forEach(fn=>fn());rowControls.length=0;list.replaceChildren();for(const record of records){
  const row=el('article');row.className='viewer-review-record';row.append(el('strong',record.name));const details=el('small',`${record.kind==='viewpoint'?'视点':'截图批注'} · ${new Date(record.updatedAt).toLocaleString()}${record.deletedAt?' · 已删除':''}`);row.append(details);const rowActions=el('div');rowActions.className='viewer-review-row';
  if(record.deletedAt){const restore=rowButton('恢复',()=>void run(async()=>{await store.restore(record.id,{binding:getBinding(),expectedVersion:record.version});await load();}),authorization?.capabilities.restore===true);rowActions.append(restore);}
  else{
   rowActions.append(rowButton(record.kind==='viewpoint'?'打开视点':'查看／编辑',()=>void run(async()=>{const stamp=epoch;message.textContent=record.kind==='viewpoint'?'正在读取视点…':'正在读取截图批注…';loadingViewpoint?.setPhase('正在读取视点…');const current=await measured('viewer.review.record.get',()=>store.get(record.id,getBinding()));assertCurrent(stamp);if(current.deletedAt)throw new Error('此共享记录已删除，请刷新列表');if(current.kind==='viewpoint'){const restored=await restoreCurrent(current.payload,stamp);message.textContent=restored===false?'已取消打开视点':'已打开共享视点';}else await editAnnotation(current);},{viewpoint:record.kind==='viewpoint'})));
   if(record.kind==='annotation')rowActions.append(rowButton('定位模型',()=>void run(async()=>{const stamp=epoch;message.textContent='正在读取视点…';loadingViewpoint?.setPhase('正在读取视点…');const current=await measured('viewer.review.record.get',()=>store.get(record.id,getBinding()));assertCurrent(stamp);if(current.deletedAt)throw new Error('此共享记录已删除，请刷新列表');const restored=await restoreCurrent(current.payload.viewpoint,stamp);message.textContent=restored===false?'已取消打开视点':'已定位截图视点';},{viewpoint:true})));
   if(record.kind==='viewpoint'&&authorization?.capabilities.edit)rowActions.append(rowButton('用当前视图更新',()=>void run(async()=>{if(!document.defaultView.confirm('用当前画面更新这个共享视点？'))return;await store.update(record.id,{name:name.value.trim()||record.name,payload:getSnapshot()},{binding:getBinding(),expectedVersion:record.version});await load();})));
   if(authorization?.capabilities.delete)rowActions.append(rowButton('删除',()=>void run(async()=>{await store.delete(record.id,{binding:getBinding(),expectedVersion:record.version});await load();})));
  }
  row.append(rowActions);list.append(row);
 }}
 async function saveViewpoint(){
  const snapshot=getSnapshot();viewpointDraft??=createViewerReviewDraft({store,kind:'viewpoint',binding:snapshot.binding,signal:lifetime.signal});
  await viewpointDraft.save({name:name.value.trim()||'共享视点',payload:snapshot});await load();viewpointDraft?.dispose();viewpointDraft=null;message.textContent='视点已共享保存';
 }
 async function newAnnotation(){
  const stamp=epoch,viewpoint=getSnapshot(),image=await captureImage();if(disposed||!accessAllowed||stamp!==epoch)return;
  activeDraft?.dispose();activeDraft=createViewerReviewDraft({store,kind:'annotation',binding:viewpoint.binding,image,signal:lifetime.signal});const draft=activeDraft;
  editorSave=async({payload,name:editedName})=>{const record=await draft.save({payload,name:editedName||'截图批注'});await load();return record;};
  annotationEditor.open({image,payload:{schemaVersion:'bim-viewer-annotation/1',viewpoint,description:'',marks:[]},name:name.value.trim()||'截图批注'});
 }
 async function editAnnotation(record){
  if(!record.imageAvailable)throw new Error('此批注图片尚未上传完成，请由创建页面重试');const stamp=epoch,image=await store.readImage(record.id,record.binding);assertCurrent(stamp);
  activeDraft?.dispose();activeDraft=createViewerReviewDraft({store,kind:'annotation',binding:getBinding(),initialRecord:record,signal:lifetime.signal});const draft=activeDraft;
  editorSave=async({payload,name:editedName})=>{if(!authorization?.capabilities.edit)throw new Error('当前项目权限不允许修改批注');const saved=await draft.save({payload,name:editedName||record.name});await load();return saved;};
  annotationEditor.open({image,payload:record.payload,name:record.name,record});
 }
 function close(){epoch++;operationAbort?.abort();loadingViewpoint?.finish();loadingViewpoint=null;operationAbort=null;busy=false;panel.hidden=true;trigger.setAttribute('aria-pressed','false');enabled();}
 function open(){if(disposed||!accessAllowed)return;onOpen();panel.hidden=false;enabled();void run(load);}
 function activate(){if(disposed)return;if(accessAllowed){if(panel.hidden)open();else close();}else if(offersLogin)onLoginRequired();}
 function setAllowed(value,{reason,loginRequired=false}={}){if(disposed)return;accessAllowed=value===true;offersLogin=!accessAllowed&&loginRequired===true&&typeof onLoginRequired==='function';disabledReason=typeof reason==='string'&&reason.trim()?reason.trim().slice(0,180):'登录并获得项目授权后使用';if(!accessAllowed){close();annotationEditor.close();activeDraft?.dispose();activeDraft=null;viewpointDraft?.dispose();viewpointDraft=null;editorSave=null;authorization=null;records=[];offset=0;name.value='';render();message.textContent=disabledReason;}enabled();}
 enabled();
 return Object.freeze({open,close,setAllowed,dispose(){if(disposed)return;disposed=true;epoch++;operationAbort?.abort();loadingViewpoint?.finish();loadingViewpoint=null;lifetime.abort();reviewLoading.dispose();activeDraft?.dispose();viewpointDraft?.dispose();annotationEditor.dispose();name.value='';rowCleanups.splice(0).forEach(fn=>fn());rowControls.length=0;panel.remove();trigger.remove();cleanups.splice(0).forEach(fn=>fn());}});
}
