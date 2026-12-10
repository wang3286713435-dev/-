const PANELS=Object.freeze([
  {name:'sections',trigger:'sections-toggle',panel:'section-menu',close:'close-sections'},
  {name:'explode',trigger:'explode-toggle',panel:'explode-panel',close:'close-explode'},
  {name:'settings',trigger:'tools-toggle',panel:'extra-tools',close:'close-tools'},
]);

/** Presentation only. Tree state and model commands remain with their owners. */
export function createViewerToolbar({root,document=root?.ownerDocument??globalThis.document,onOpen=()=>{},onClose=()=>{}}={}) {
  if(!root?.querySelector||!document?.addEventListener||typeof onOpen!=='function'||typeof onClose!=='function')throw new TypeError('Viewer toolbar requires its root, document and callbacks');
  const get=id=>{const element=root.querySelector(`#${id}`);if(!element)throw new Error(`Viewer toolbar markup missing: ${id}`);return element;};
  const entries=PANELS.map(value=>({...value,trigger:get(value.trigger),panel:get(value.panel),close:get(value.close)}));
  let disposed=false;
  const cleanups=[];
  const listen=(target,type,callback,options)=>{if(!target?.addEventListener)return;target.addEventListener(type,callback,options);cleanups.push(()=>target.removeEventListener(type,callback,options));};
  const sync=entry=>{entry.trigger.setAttribute('aria-expanded',String(!entry.panel.hidden));entry.trigger.setAttribute('aria-pressed',String(!entry.panel.hidden));};
  for(const entry of entries){entry.panel.hidden=true;sync(entry);}
  const visible=()=>entries.find(entry=>!entry.panel.hidden);
  function position(entry){
    const host=root.getBoundingClientRect?.(),button=entry.trigger.getBoundingClientRect?.(),panel=entry.panel.getBoundingClientRect?.();
    if(!host||!button||!panel)return;
    const left=Math.min(Math.max(button.left,host.left+8),Math.max(host.left+8,host.right-panel.width-8));
    const top=Math.min(button.bottom+8,Math.max(host.top+8,host.bottom-64));
    entry.panel.style.setProperty('--viewer-panel-left',`${left}px`);
    entry.panel.style.setProperty('--viewer-panel-top',`${top}px`);
  }
  function closePanels({restoreFocus=false,notify=true}={}){
    const previous=entries.filter(entry=>!entry.panel.hidden);
    for(const entry of entries){entry.panel.hidden=true;sync(entry);}
    if(notify)for(const entry of previous)onClose(entry.name);
    if(restoreFocus&&previous.length){const trigger=previous[0].trigger;(!trigger.hidden&&!trigger.disabled?trigger:root.querySelector('#stage'))?.focus?.({preventScroll:true});}
    return previous.length>0;
  }
  function closeAll(options){return disposed?false:closePanels(options);}
  function open(name){
    if(disposed)return false;
    const entry=entries.find(value=>value.name===name);if(!entry)throw new RangeError('Unknown Viewer toolbar panel');
    if(entry.trigger.disabled)return false;if(!entry.panel.hidden)return true;
    closeAll();if(onOpen(name)===false||disposed)return false;
    entry.panel.hidden=false;sync(entry);position(entry);
    ([...entry.panel.querySelectorAll('button,input,select,textarea,a[href],[tabindex]')].find(element=>!element.disabled&&!element.hidden)??entry.close).focus?.({preventScroll:true});
    return true;
  }
  function bindEntry(entry,bind=listen){
    bind(entry.trigger,'click',()=>{if(disposed||entry.trigger.disabled)return;if(entry.panel.hidden)open(entry.name);else closeAll({restoreFocus:true});});
    bind(entry.close,'click',()=>closeAll({restoreFocus:true}));
  }
  for(const entry of entries)bindEntry(entry);
  function registerPanel({name,trigger,panel,close}={}){
    if(disposed)throw new Error('Viewer toolbar disposed');
    if(typeof name!=='string'||!/^[-a-z]{1,32}$/.test(name)||entries.some(entry=>entry.name===name)
      ||entries.length>=8||[trigger,panel,close].some(node=>!node?.addEventListener||!root.contains(node)))throw new TypeError('Invalid or duplicate Viewer toolbar panel');
    const entry={name,trigger,panel,close},releases=[];entries.push(entry);panel.hidden=true;sync(entry);
    bindEntry(entry,(target,type,callback)=>{target.addEventListener(type,callback);const release=()=>target.removeEventListener(type,callback);releases.push(release);cleanups.push(release);});
    let released=false;
    return ()=>{if(released)return;released=true;const wasOpen=!panel.hidden;panel.hidden=true;sync(entry);
      const at=entries.indexOf(entry);if(at>=0)entries.splice(at,1);releases.forEach(release=>release());if(wasOpen&&!disposed)onClose(name);};
  }
  const treeToggle=get('component-tree-toggle');
  listen(treeToggle,'click',()=>closeAll());
  listen(document,'keydown',event=>{
    if(disposed||event.key!=='Escape'||!visible())return;
    event.preventDefault();event.stopPropagation();closeAll({restoreFocus:true});
  },true);
  listen(document,'pointerdown',event=>{
    const entry=visible();if(disposed||!entry)return;
    if(entry.panel.contains(event.target)||entries.some(value=>value.trigger.contains(event.target))||treeToggle.contains(event.target))return;
    closeAll();
  },true);
  const reposition=()=>{const entry=visible();if(!disposed&&entry)position(entry);};
  listen(document.defaultView,'resize',reposition);listen(document.defaultView?.visualViewport,'resize',reposition);
  return Object.freeze({
    open,closeAll,registerPanel,
    dispose(){if(disposed)return;closePanels({notify:false});disposed=true;cleanups.splice(0).forEach(cleanup=>cleanup());},
  });
}
