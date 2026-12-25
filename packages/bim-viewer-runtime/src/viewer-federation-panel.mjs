/** Shared model-level presentation; commands and authorization stay with the host. */
export function createViewerFederationPanel({root,toolbar,document=root?.ownerDocument,onVisibility=()=>{},onRetry=()=>{},onRetrySystem=()=>{},onShowAll=()=>{},onOpenAlignment=null}={}){
 if(!root||!document?.createElement||!toolbar?.registerPanel)throw new TypeError('Federation panel requires its shared toolbar');
 const make=(tag,cls,text)=>{const el=document.createElement(tag);if(cls)el.className=cls;if(text!==undefined)el.textContent=text;return el;};
 const button=make('button','viewer-toolbar__button');button.id='federation-toggle';button.type='button';button.title='专业叠图';button.setAttribute('aria-label','专业叠图');button.setAttribute('aria-controls','federation-panel');button.setAttribute('aria-haspopup','dialog');
 const icon=make('span','viewer-toolbar__icon');icon.dataset.icon='federation';icon.setAttribute('aria-hidden','true');button.append(icon,make('span','viewer-toolbar__label','叠图'));
 const overview=root.querySelector('#fit');overview.parentNode.insertBefore(button,overview);
 const panel=make('aside','viewer-toolbar-panel viewer-federation-panel');panel.id='federation-panel';panel.hidden=true;panel.setAttribute('role','dialog');panel.setAttribute('aria-modal','false');panel.setAttribute('aria-labelledby','federation-panel-title');panel.tabIndex=-1;
 const heading=make('div','viewer-toolbar-panel__heading'),title=make('h2','','专业叠图');title.id='federation-panel-title';const close=make('button','viewer-toolbar-panel__close','×');close.id='close-federation';close.type='button';close.setAttribute('aria-label','关闭专业叠图');heading.append(title,close);
 const status=make('p','viewer-toolbar-panel__hint');status.id='federation-status';status.setAttribute('role','status');
 const list=make('ul','viewer-federation-list');list.setAttribute('aria-label','叠加专业模型');
 const all=make('button','','显示全部专业');all.type='button';all.id='federation-show-all';
 const alignAll=typeof onOpenAlignment==='function'?make('button','','手动对齐调整'):null;if(alignAll){alignAll.type='button';alignAll.id='federation-open-alignment';}
 const hint=make('p','viewer-toolbar-panel__hint','各专业按原共享坐标叠合；开关专业会保留该模型已隐藏的构件。');panel.append(heading,status,list,all,...(alignAll?[alignAll]:[]),hint);root.querySelector('.stage-wrap').append(panel);
 const unregister=toolbar.registerPanel({name:'federation',trigger:button,panel,close});
 const rows=new Map();let disposed=false,busy=false,allPending=false,revealPaused=false;
 const alignBadgeText=mode=>mode==='NEEDS_MANUAL_ALIGNMENT'?'需对齐':mode==='MANUAL_ALIGNED'?'手动对齐':mode==='AUTO_BUILDING_FRAME'?'基点对齐':mode==='AUTO_SHARED_COORDS'?'已对齐':'';
 const alignBadgeClass=mode=>mode==='NEEDS_MANUAL_ALIGNMENT'?'viewer-alignment-pill viewer-alignment-pill--warn':mode==='MANUAL_ALIGNED'?'viewer-alignment-pill viewer-alignment-pill--manual':'viewer-alignment-pill viewer-alignment-pill--ok';
 const refresh=()=>{let ready=0,visible=0;for(const row of rows.values()){
   const member=row.member,isReady=member.status==='ready';if(isReady)ready++;if(isReady&&member.visible!==false)visible++;
   row.input.checked=member.visible!==false;row.input.disabled=busy||allPending||row.pending||!isReady||(revealPaused&&member.visible===false);
   const systemError=isReady?member.systemMembershipError:null;
   const retrySystem=systemError?.action==='retry';
   row.retry.disabled=busy||allPending||row.pending;
   row.retry.hidden=!retrySystem&&(member.status!=='failed'||member.canRetry===false);
   row.retry.textContent=retrySystem?'重试系统':'重试';
   row.node.dataset.status=member.status;row.node.dataset.modelKey=member.key;
   row.name.textContent=member.discipline?`${member.name}`:member.name;
   const badgeLabel=isReady&&!member.isReference?alignBadgeText(member.alignmentMode):member.isReference?'基准':'';
   if(badgeLabel){row.badge.textContent=badgeLabel;row.badge.className=member.isReference?'viewer-alignment-pill viewer-alignment-pill--ok':alignBadgeClass(member.alignmentMode);row.badge.hidden=false;}else{row.badge.hidden=true;}
   row.file.textContent=member.discipline?`${member.discipline} · ${member.fileName}`:member.fileName;row.file.title=member.fileName;
   const readySummary=`${(member.geometryCount??0).toLocaleString('zh-CN')} 构件 · ${((member.byteLength??0)/1048576).toFixed(2)} MB`;
   row.meta.textContent=member.status==='failed'?(member.error||'加载失败，可重试')
     :systemError?`系统数据暂不可用 · ${systemError.message}`:isReady?readySummary:member.progress??'正在加载…';
   row.input.setAttribute('aria-label',`显示${member.name}`);
   row.retry.setAttribute('aria-label',retrySystem?`重试${member.name}系统数据`:`重试加载${member.name}`);
   if(row.alignBtn){row.alignBtn.hidden=!isReady||member.isReference===true||typeof onOpenAlignment!=='function';row.alignBtn.disabled=busy||allPending||revealPaused;}
  }status.textContent=`${ready}/${rows.size} 个专业已加载 · ${visible} 个显示`;
 const revealBlocked=revealPaused&&visible<ready;
 hint.textContent=revealBlocked?'将构件展开归零后可重新显示已隐藏的专业。':'各专业按共享坐标叠合；如存在偏移，可点「手动对齐调整」。';
 all.disabled=busy||allPending||!ready||revealBlocked;
 if(alignAll)alignAll.disabled=busy||allPending||ready<2||revealPaused;};
 const run=async(row,action)=>{if(disposed||busy||allPending||row.pending)return;row.pending=true;refresh();try{await action();}catch{if(!disposed)row.meta.textContent='操作失败，请重试';}finally{row.pending=false;if(!disposed)refresh();}};
 const showAll=async()=>{if(disposed||busy||allPending)return;allPending=true;refresh();try{await onShowAll();}finally{allPending=false;if(!disposed)refresh();}};all.addEventListener('click',showAll);
 const openAllAlign=()=>{if(!disposed&&typeof onOpenAlignment==='function'){panel.hidden=true;trigger.setAttribute('aria-pressed','false');onOpenAlignment(null);}};
 if(alignAll)alignAll.addEventListener('click',openAllAlign);
 return Object.freeze({
  setMembers(members,{revealPaused:paused=false}={}){if(disposed)return;revealPaused=paused;const ids=new Set(members.map(m=>m.key));for(const [key,row]of rows)if(!ids.has(key)){row.input.removeEventListener('change',row.change);row.retry.removeEventListener('click',row.click);if(row.alignBtn)row.alignBtn.removeEventListener('click',row.alignClick);row.node.remove();rows.delete(key);}
   for(const member of members){let row=rows.get(member.key);if(!row){const node=make('li','viewer-federation-row'),label=make('label','viewer-federation-row__label'),input=make('input');input.type='checkbox';const copy=make('span','viewer-federation-row__copy'),titleLine=make('span'),name=make('strong'),badge=make('span'),file=make('span','viewer-federation-row__file'),meta=make('small');badge.hidden=true;titleLine.append(name,badge);copy.append(titleLine,file,meta);label.append(input,copy);const retry=make('button','','重试');retry.type='button';const alignBtn=typeof onOpenAlignment==='function'?make('button','','对齐'):null;if(alignBtn)alignBtn.type='button';node.append(label,retry,...(alignBtn?[alignBtn]:[]));row={node,input,name,badge,file,meta,retry,alignBtn,pending:false,member};
     row.change=()=>{const visible=input.checked;void run(row,()=>onVisibility(row.member.key,visible));};
     row.click=()=>void run(row,()=>row.member.status==='ready'?onRetrySystem(row.member.key):onRetry(row.member.key));
     row.alignClick=()=>{panel.hidden=true;trigger.setAttribute('aria-pressed','false');onOpenAlignment(row.member.key);};
     input.addEventListener('change',row.change);retry.addEventListener('click',row.click);if(alignBtn)alignBtn.addEventListener('click',row.alignClick);rows.set(member.key,row);list.append(node);
    }row.member={...member};
   }refresh();
  },
  setBusy(value){busy=Boolean(value);if(!disposed)refresh();},
  dispose(){if(disposed)return;disposed=true;unregister();all.removeEventListener('click',showAll);if(alignAll)alignAll.removeEventListener('click',openAllAlign);for(const row of rows.values()){row.input.removeEventListener('change',row.change);row.retry.removeEventListener('click',row.click);if(row.alignBtn)row.alignBtn.removeEventListener('click',row.alignClick);}rows.clear();button.remove();panel.remove();},
 });
}
