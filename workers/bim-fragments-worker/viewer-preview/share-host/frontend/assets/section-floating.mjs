const clamp=(value,min,max)=>Math.min(Math.max(value,min),Math.max(min,max));
const positive=value=>Number.isFinite(value)&&value>0?value:null;
const sameRect=(a,b)=>a&&b&&['width','height','left','top'].every(key=>Math.abs(a[key]-b[key])<=.5);
const coordinates=value=>Math.round(value*1000)/1000;

/** Shared mobile dock gestures, adapted here for the frozen desktop runtime. */
function createFloatingDock({dock,viewport,toggle,document=dock?.ownerDocument,
  initialPosition,settleFolded,isEnabled=()=>true,isBusy=()=>false}={}){
  if(!dock||!viewport||!toggle||!document?.addEventListener)throw new TypeError('Floating dock requires its existing DOM elements.');
  let disposed=false,state=null,geometry=null,expandedSize=null,gesture=null,clickTimer=null,suppressClick=false;
  const handles=new Map(),cleanups=[];
  const listen=(target,type,callback,options)=>{
    target?.addEventListener?.(type,callback,options);
    cleanups.push(()=>target?.removeEventListener?.(type,callback,options));
  };
  const own=event=>{event.preventDefault?.();event.stopPropagation?.();};
  const usable=()=>!disposed&&isEnabled()&&!dock.hidden&&!document.hidden&&!isBusy();
  const schedule=document.defaultView?.setTimeout?.bind(document.defaultView)??globalThis.setTimeout;
  const unschedule=document.defaultView?.clearTimeout?.bind(document.defaultView)??globalThis.clearTimeout;
  const clearClick=()=>{if(clickTimer!==null)unschedule(clickTimer);clickTimer=null;suppressClick=false;};
  const suppressCompatibilityClick=()=>{clearClick();suppressClick=true;clickTimer=schedule(clearClick,600);};
  const readViewport=()=>{
    const rect=viewport.getBoundingClientRect?.()??{};
    return {width:positive(viewport.clientWidth)??positive(viewport.parentNode?.clientWidth)??positive(rect.width)??1,
      height:positive(viewport.clientHeight)??positive(viewport.parentNode?.clientHeight)??positive(rect.height)??1,
      left:Number.isFinite(rect.left)?rect.left:0,top:Number.isFinite(rect.top)?rect.top:0};
  };
  const attr=(key,value)=>{
    if(value===null){if(key in dock.dataset)delete dock.dataset[key];}
    else if(dock.dataset[key]!==String(value))dock.dataset[key]=String(value);
  };
  const clearPresentation=()=>{
    for(const key of ['floating','folded','edge','dragging'])attr(key,null);
    if(dock.style.transform){if(dock.style.removeProperty)dock.style.removeProperty('transform');else dock.style.transform='';}
    if(toggle.hidden!==true)toggle.hidden=true;
  };
  const size=()=>state?.folded?{width:44,height:44}:expandedSize;
  const render=()=>{
    if(!state||!geometry)return;
    attr('floating',true);attr('folded',state.folded);attr('edge',state.edge);attr('dragging',Boolean(gesture));
    const transform=`translate3d(${coordinates(state.x)}px, ${coordinates(state.y)}px, 0)`;
    if(dock.style.transform!==transform)dock.style.transform=transform;
    if(toggle.hidden!==!state.folded)toggle.hidden=!state.folded;
  };
  const releaseCapture=current=>{
    try{if(current?.handle?.hasPointerCapture?.(current.id)!==false)current?.handle?.releasePointerCapture?.(current.id);}catch{/* A removed handle may already have lost capture. */}
  };
  const cancel=()=>{
    if(!gesture)return;
    const current=gesture;gesture=null;state={...current.origin};releaseCapture(current);
    if(current.moved&&!disposed)suppressCompatibilityClick();
    if(!disposed&&isEnabled()&&!dock.hidden)render();
  };
  const measureExpanded=next=>{
    if(toggle.hidden!==true)toggle.hidden=true;
    const rect=dock.getBoundingClientRect?.()??{};
    expandedSize={width:Math.min(next.width,positive(dock.offsetWidth)??positive(rect.width)??Math.min(288,Math.max(44,next.width-48))),
      height:Math.min(next.height,positive(dock.offsetHeight)??positive(rect.height)??144)};
  };
  const update=()=>{
    if(disposed)return;
    if(!isEnabled()){cancel();clearPresentation();return;}
    if(dock.hidden){cancel();return;}
    attr('floating',true);
    const next=readViewport();
    // Translating a panel produces tiny getBoundingClientRect rounding changes.
    // Measure its layout at a gesture boundary, not again on every scene frame.
    if(gesture){if(sameRect(geometry,next)&&!isBusy())return;cancel();}
    const before=size()?{...size()}:null;
    if(!state?.folded)measureExpanded(next);
    if(!state)state={...initialPosition(next,expandedSize),folded:false,edge:null};
    const box=size(),changed=geometry&&(!sameRect(geometry,next)||Math.abs(before.width-box.width)>.5||Math.abs(before.height-box.height)>.5);
    if(changed){
      const nx=geometry.width>before.width?clamp(state.x/(geometry.width-before.width),0,1):0;
      const ny=geometry.height>before.height?clamp(state.y/(geometry.height-before.height),0,1):0;
      state.x=nx*Math.max(0,next.width-box.width);state.y=ny*Math.max(0,next.height-box.height);
    }
    geometry=next;
    state.x=clamp(state.x,0,next.width-box.width);state.y=clamp(state.y,0,next.height-box.height);
    if(state.folded){
      if(state.edge==='left')state.x=0;else if(state.edge==='right')state.x=Math.max(0,next.width-44);
      if(state.edge==='top')state.y=0;else if(state.edge==='bottom')state.y=Math.max(0,next.height-44);
    }
    if(state.folded)settleFolded(state,geometry);
    render();
  };
  const expand=()=>{
    if(!usable()||!state?.folded)return;
    const centerX=state.x+22,centerY=state.y+22,edge=state.edge;
    state.folded=false;state.edge=null;attr('folded',false);measureExpanded(geometry);
    state.x=clamp(edge==='left'?24:edge==='right'?geometry.width-expandedSize.width-24:centerX-expandedSize.width/2,0,geometry.width-expandedSize.width);
    state.y=clamp(edge==='top'?24:edge==='bottom'?geometry.height-expandedSize.height-24:centerY-expandedSize.height/2,0,geometry.height-expandedSize.height);
    render();
    dock.focus?.({preventScroll:true});
  };
  const collapse=preferredEdge=>{
    if(!usable())return;
    cancel();update();if(!state||!geometry)return;
    const box=size(),centerX=state.x+box.width/2,centerY=state.y+box.height/2;
    const edges=[['left',state.x],['right',geometry.width-state.x-box.width],['top',state.y],['bottom',geometry.height-state.y-box.height]];
    edges.sort((a,b)=>a[1]-b[1]);
    const edge=['left','right','top','bottom'].includes(preferredEdge)?preferredEdge:edges[0][0];
    state.folded=true;state.edge=edge;
    state.x=edge==='left'?0:edge==='right'?Math.max(0,geometry.width-44):clamp(centerX-22,0,geometry.width-44);
    state.y=edge==='top'?0:edge==='bottom'?Math.max(0,geometry.height-44):clamp(centerY-22,0,geometry.height-44);
    settleFolded(state,geometry);
    render();
  };
  const down=(handle,event)=>{
    if(!usable()||!Number.isFinite(event.pointerId)||(event.button!==undefined&&event.button!==0))return;
    own(event);if(gesture)return;
    dock.focus?.({preventScroll:true});
    if(!state||!sameRect(geometry,readViewport()))update();
    // A new grab may interrupt the previous snap animation. Read its visible
    // position once before disabling transitions, never on pointermove.
    const visible=dock.getBoundingClientRect?.();
    if(visible&&Number.isFinite(visible.left)&&Number.isFinite(visible.top)){
      const box=size();state.x=clamp(visible.left-geometry.left,0,geometry.width-box.width);state.y=clamp(visible.top-geometry.top,0,geometry.height-box.height);
    }
    gesture={id:event.pointerId,handle,startX:event.clientX-geometry.left,startY:event.clientY-geometry.top,
      origin:{...state},moved:false};
    render();
    try{handle.setPointerCapture?.(event.pointerId);}catch{/* Document capture remains available. */}
  };
  const move=event=>{
    if(!gesture||gesture.id!==event.pointerId)return;
    own(event);
    if(!usable()){cancel();return;}
    const dx=event.clientX-geometry.left-gesture.startX,dy=event.clientY-geometry.top-gesture.startY;
    if(!gesture.moved&&Math.hypot(dx,dy)<=8)return;
    gesture.moved=true;
    const box=size();state.x=clamp(gesture.origin.x+dx,0,geometry.width-box.width);state.y=clamp(gesture.origin.y+dy,0,geometry.height-box.height);
    render();
  };
  const finish=event=>{
    if(!gesture||gesture.id!==event.pointerId)return;
    if(!usable()){own(event);cancel();return;}
    own(event);const current=gesture;gesture=null;
    if(current.moved){
      const box=size(),edges=[['left',state.x],['right',geometry.width-state.x-box.width],['top',state.y],['bottom',geometry.height-state.y-box.height]];
      edges.sort((a,b)=>a[1]-b[1]);
      if(edges[0][1]<=16){
        const centerX=state.x+box.width/2,centerY=state.y+box.height/2;
        state.folded=true;state.edge=edges[0][0];
        state.x=state.edge==='left'?0:state.edge==='right'?Math.max(0,geometry.width-44):clamp(centerX-22,0,geometry.width-44);
        state.y=state.edge==='top'?0:state.edge==='bottom'?Math.max(0,geometry.height-44):clamp(centerY-22,0,geometry.height-44);
        settleFolded(state,geometry);
      }else if(state.folded){state.edge=null;expand();}
    }
    releaseCapture(current);
    if(!current.moved&&current.handle===toggle)expand();
    if(current.moved||current.handle===toggle)suppressCompatibilityClick();
    render();
  };
  const bindHandle=element=>{
    if(disposed||!element?.addEventListener)return()=>{};
    if(handles.has(element))return handles.get(element);
    const callback=event=>down(element,event);
    element.addEventListener('pointerdown',callback,{passive:false});
    const unbind=()=>{if(gesture?.handle===element)cancel();element.removeEventListener('pointerdown',callback,{passive:false});handles.delete(element);};
    handles.set(element,unbind);return unbind;
  };
  bindHandle(toggle);
  listen(toggle,'click',event=>{if(usable()&&state?.folded){own(event);expand();}});
  listen(document,'pointerdown',event=>{
    if(gesture&&event.pointerId!==gesture.id){own(event);cancel();return;}
    clearClick();
  },{capture:true,passive:false});
  listen(document,'click',event=>{if(suppressClick&&event.detail!==0){clearClick();own(event);event.stopImmediatePropagation?.();}},{capture:true});
  listen(document,'pointermove',move,{capture:true,passive:false});
  listen(document,'pointerup',finish,{capture:true,passive:false});
  for(const type of ['pointercancel','lostpointercapture'])listen(document,type,event=>{if(gesture?.id===event.pointerId){own(event);cancel();}},{capture:true,passive:false});
  listen(document.defaultView,'blur',()=>cancel());
  listen(document,'visibilitychange',()=>{if(document.hidden)cancel();});
  return {bindHandle,update,collapse,expand,
    reset(){if(gesture){releaseCapture(gesture);gesture=null;}clearClick();state=null;geometry=null;expandedSize=null;clearPresentation();},
    dispose(){if(disposed)return;disposed=true;clearClick();if(gesture){releaseCapture(gesture);gesture=null;}for(const unbind of [...handles.values()])unbind();cleanups.splice(0).forEach(cleanup=>cleanup());clearPresentation();},
  };
}

const sectionSelector = '.viewer-tool-overlay__tool:is([data-kind="plane"],[data-kind="line"],[data-kind="box"],[data-kind="section"])';

export function attachSectionFloating(document) {
  const win = document.defaultView;
  const app = document.getElementById('app');
  const cards = new Map();
  let overlay, host, resizeObserver;
  const observer = new win.MutationObserver(sync);

  function existingRects(except, folded) {
    const origin = overlay.getBoundingClientRect();
    return [...cards.keys()].filter(card => card !== except && (!folded || card.dataset.folded === 'true')).map(card => {
      const rect = card.getBoundingClientRect();
      return {x:rect.left-origin.left, y:rect.top-origin.top, width:rect.width, height:rect.height};
    });
  }

  function bind(card) {
    const title = card.querySelector('.viewer-tool-overlay__title');
    const toggle = document.createElement('button');
    const label = title.textContent;
    toggle.type = 'button';
    toggle.className = 'section-floating-tab';
    toggle.textContent = label;
    toggle.setAttribute('aria-label', '展开' + label);
    toggle.hidden = true;
    card.dataset.desktopSection = '';
    card.setAttribute('tabindex', '-1');
    card.append(toggle);
    const dock = createFloatingDock({
      dock:card, viewport:overlay, toggle, document,
      isEnabled:() => overlay.dataset.mobile === 'false',
      isBusy:() => overlay.getAttribute('aria-busy') === 'true',
      initialPosition(view, size) {
        const occupied = existingRects(card, false);
        const right = Math.max(0, view.width-size.width-24);
        const bottom = Math.max(0, view.height-size.height-24);
        // Fill the right-hand column upwards before moving into the next column.
        for (let x=right; x>=0; x-=size.width+8) {
          for (let y=bottom; y>=0; y-=size.height+8) {
            if (!occupied.some(r=>x<r.x+r.width+4 && x+size.width+4>r.x && y<r.y+r.height+4 && y+size.height+4>r.y)) return {x,y};
          }
        }
        return {x:Math.max(0,right-occupied.length*12), y:Math.max(0,bottom-occupied.length*12)};
      },
      settleFolded(state, view) {
        const vertical = ['left','right'].includes(state.edge);
        const axis = vertical ? 'y' : 'x';
        const cross = vertical ? 'x' : 'y';
        const max = Math.max(0,(vertical ? view.height : view.width)-44);
        const neighbors = existingRects(card,true).filter(r=>Math.abs(r[cross]-state[cross])<44);
        const fits = value => neighbors.every(r=>Math.abs(value-r[axis])>=45);
        if (fits(state[axis])) return;
        const slots = [0,max,...neighbors.flatMap(r=>[r[axis]-46,r[axis]+46])];
        const best = slots.filter(v=>v>=0 && v<=max && fits(v)).sort((a,b)=>Math.abs(a-state[axis])-Math.abs(b-state[axis]))[0];
        if (best!==undefined) state[axis]=best;
      }
    });
    dock.bindHandle(title);
    cards.set(card,{dock,toggle});
    dock.update();
    resizeObserver.observe(card);
  }

  function unbind(card, entry) {
    resizeObserver.unobserve(card);
    entry.dock.dispose();
    entry.toggle.remove();
    card.removeAttribute('tabindex');
    delete card.dataset.desktopSection;
    cards.delete(card);
  }

  function sync() {
    if (!overlay) {
      overlay=app.querySelector('.viewer-tool-overlay');
      if (!overlay) return;
      host=overlay.querySelector('.viewer-tool-overlay__tools');
      observer.disconnect();
      observer.observe(host,{childList:true});
      observer.observe(overlay,{attributes:true,attributeFilter:['data-mobile']});
      resizeObserver=new win.ResizeObserver(() => {for (const {dock} of cards.values()) dock.update();});
      resizeObserver.observe(overlay);
    }
    const wanted = overlay.dataset.mobile==='false' ? new Set([...host.children].filter(el => el.matches(sectionSelector))) : new Set();
    for (const [card,entry] of cards) if (!wanted.has(card)) unbind(card,entry);
    for (const card of wanted) if (!cards.has(card)) bind(card);
  }
  observer.observe(app,{childList:true,subtree:true});
  sync();
  return {dispose(){
    observer.disconnect();
    if (!resizeObserver) return;
    for (const [card,entry] of cards) unbind(card,entry);
    resizeObserver.disconnect();
  }};
}
