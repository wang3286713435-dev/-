import {createViewerRoamNavigation,quantizeRoamJoystick} from './viewer-roam-navigation.mjs';
import {createPointerTapGuard} from './viewer-touch-guard.mjs';

/** Exclusive first-person input owner. Does not own model geometry or Orbit internals. */
export function createViewerRoam({root,container,canvas,button,camera,controls,document=root?.ownerDocument,
  isTouch=()=>document.defaultView.matchMedia('(pointer: coarse)').matches,getMetersPerUnit=()=>1,canEnter=()=>true,
  onBeforeEnter=()=>{},onExit=()=>{},onChange=()=>{},onCameraChange=()=>{},onSpeedChange=()=>{},onPick=()=>{},onInteractionStart=()=>{},now=()=>performance.now(),requestRender=()=>{}}={}) {
  if(!root||!container||!canvas||!button||!document||!controls)throw new TypeError('Roaming host is required');
  const nav=createViewerRoamNavigation({camera,target:controls.target}),tap=createPointerTapGuard({now}),cleanups=[],keys=new Set();
  const ui=document.createElement('div');ui.className='viewer-roam-ui';ui.hidden=true;
  const hint=document.createElement('p');hint.className='viewer-roam-hint';hint.setAttribute('role','status');
  const reticle=document.createElement('span');reticle.className='viewer-roam-reticle';reticle.setAttribute('aria-hidden','true');
  const speedPanel=document.createElement('details');speedPanel.className='viewer-roam-speed-panel';speedPanel.open=false;
  const speedSummary=document.createElement('summary');speedSummary.className='viewer-roam-speed-summary';
  const speedLabel=document.createElement('span');speedLabel.textContent='漫游速度 ';
  const speedValue=document.createElement('output');speedValue.className='viewer-roam-speed-value';
  const preparingBadge=document.createElement('small');preparingBadge.className='viewer-roam-preparing';preparingBadge.textContent=' · 准备中';preparingBadge.hidden=true;
  speedSummary.append(speedLabel,speedValue,preparingBadge);
  const speedInputLabel=document.createElement('label');speedInputLabel.textContent='设定速度（m/s）';speedInputLabel.setAttribute('for','viewer-roam-speed-input');
  const speedRange=document.createElement('input');speedRange.className='viewer-roam-speed-range';speedRange.type='range';speedRange.min='.2';speedRange.max='10';speedRange.step='.1';speedRange.setAttribute('id','viewer-roam-speed-input');
  speedPanel.append(speedSummary,speedInputLabel,speedRange);
  const joystick=document.createElement('button');joystick.className='viewer-roam-joystick';joystick.type='button';
  joystick.setAttribute('aria-label','八向移动摇杆，按住并拖动移动');
  for(let i=0;i<8;i++){const mark=document.createElement('span');mark.className='viewer-roam-direction';mark.setAttribute('aria-hidden','true');mark.style.setProperty('--roam-direction',`${i*45}deg`);joystick.append(mark);}
  const thumb=document.createElement('span');thumb.className='viewer-roam-thumb';thumb.setAttribute('aria-hidden','true');joystick.append(thumb);ui.append(hint,reticle,joystick,speedPanel);container.append(ui);
  let active=false,disposed=false,touch=false,cursor=true,orbitEnabled=true,generation=0,lastFrame=null,dirty=false;
  let joystickPointer=null,lookPointer=null,stick={forward:0,strafe:0},unlockToCursor=false,wasLocked=false;
  let ownsFullscreen=false,seenFullscreen=false,ownsExpanded=false,lockGeneration=0;
  let pointerLockUnavailable=false,pausedForCursor=false,press=null;
  const listen=(target,type,fn,options)=>{target?.addEventListener(type,fn,options);cleanups.push(()=>target?.removeEventListener(type,fn,options));};
  const own=event=>{event.preventDefault?.();event.stopImmediatePropagation?.();event.stopPropagation?.();};
  const state=()=>Object.freeze({...nav.getState(),input:touch?'touch':'mouse',cursorVisible:active&&!touch&&cursor});
  function sync(){
    root.dataset.viewerRoaming=String(active);root.dataset.viewerRoamInput=touch?'touch':'mouse';root.dataset.viewerRoamCursor=String(cursor);reticle.hidden=touch||cursor;
    button.setAttribute('aria-pressed',String(active));button.setAttribute('aria-label',active?'退出漫游':'漫游');
    button.title=active?'退出漫游':'漫游';ui.hidden=!active;joystick.hidden=!touch;
    const speed=nav.getState().speedMetersPerSecond;speedRange.value=String(speed);speedValue.textContent=`${speed.toFixed(1)} m/s`;
    speedRange.setAttribute('aria-valuetext',`${speed.toFixed(1)} 米每秒`);speedPanel.title=touch?'调整漫游速度':'中键显示指针后可调整速度';
    hint.textContent=touch?'摇杆移动 · 右侧滑动转向 · 短按查看构件':cursor?'短按查看构件 · 拖动继续转向 · 中键切换指针':'WASD 移动 · 短按查看构件 · 中键显示指针 · Esc 退出';
    onChange(state());requestRender();
  }
  function capture(element,id){try{element.setPointerCapture?.(id);return true;}catch{return false;}}
  function release(element,id){if(id==null)return;try{if(element.hasPointerCapture?.(id))element.releasePointerCapture(id);}catch{/* Already cancelled. */}}
  function resetStick(){stick={forward:0,strafe:0};joystick.style.setProperty('--roam-stick-x','0px');joystick.style.setProperty('--roam-stick-y','0px');}
  function clearMotion(){
    keys.clear();nav.clearInput();lastFrame=null;onSpeedChange(0);tap.cancelAll();press=null;
    const oldStick=joystickPointer,oldLook=lookPointer;joystickPointer=lookPointer=null;resetStick();
    release(joystick,oldStick);release(canvas,oldLook?.id);requestRender();
  }
  function showCursor(){
    if(!active||touch)return;
    cursor=pausedForCursor=unlockToCursor=true;clearMotion();
    if(document.pointerLockElement===canvas)document.exitPointerLock?.();sync();
  }
  function movement(){
    nav.move({forward:stick.forward+Number(keys.has('KeyW'))-Number(keys.has('KeyS')),
      strafe:stick.strafe+Number(keys.has('KeyD'))-Number(keys.has('KeyA'))});onSpeedChange(nav.getState().actualSpeedMetersPerSecond);dirty=true;requestRender();
  }
  function lockFailure(epoch){if(!active||disposed||epoch!==generation)return;pointerLockUnavailable=true;cursor=true;wasLocked=false;clearMotion();sync();}
  function requestLock(){
    const epoch=generation;lockGeneration=epoch;unlockToCursor=false;
    if(typeof canvas.requestPointerLock!=='function'){lockFailure(epoch);return;}
    try{
      const pending=canvas.requestPointerLock();
      Promise.resolve(pending).then(()=>{
        if((!active||disposed||epoch!==generation)&&document.pointerLockElement===canvas&&!(active&&lockGeneration===generation))document.exitPointerLock?.();
      }).catch(()=>lockFailure(epoch));
    }catch{lockFailure(epoch);}
  }
  function fallbackFullscreen(epoch){
    if(!active||disposed||epoch!==generation)return;
    ownsFullscreen=false;
    if(!document.documentElement.classList.contains('viewer-expanded')){document.documentElement.classList.add('viewer-expanded');ownsExpanded=true;}
    sync();
  }
  function requestFullscreen(){
    if(document.fullscreenElement)return;
    const epoch=generation;ownsFullscreen=true;
    try{
      if(typeof root.requestFullscreen!=='function')throw new Error('Fullscreen unavailable');
      const pending=root.requestFullscreen();
      Promise.resolve(pending).then(()=>{
        if((!active||disposed||epoch!==generation)&&document.fullscreenElement===root&&!(active&&ownsFullscreen))Promise.resolve(document.exitFullscreen?.()).catch(()=>{});
      }).catch(()=>fallbackFullscreen(epoch));
    }catch{fallbackFullscreen(epoch);}
  }
  function enter(){
    if(disposed||active||!canEnter())return false;
    const unit=getMetersPerUnit();if(!Number.isFinite(unit)||unit<=0)throw new Error('模型比例尚未校准，暂无法开启漫游');
    onBeforeEnter();orbitEnabled=controls.enabled;nav.enter({metersPerUnit:unit});
    active=true;generation++;touch=Boolean(isTouch());cursor=!touch;lastFrame=null;dirty=true;speedPanel.open=false;
    ownsFullscreen=seenFullscreen=ownsExpanded=wasLocked=unlockToCursor=pointerLockUnavailable=pausedForCursor=false;controls.enabled=false;
    canvas.focus?.({preventScroll:true});sync();
    // Fullscreen consumes transient activation. Both requests stay in this user gesture.
    if(!touch)requestLock();requestFullscreen();return true;
  }
  function exit({restoreFocus=true}={}){
    if(!active)return false;
    active=false;generation++;clearMotion();nav.exit();controls.enabled=orbitEnabled;
    if(document.pointerLockElement===canvas)document.exitPointerLock?.();wasLocked=false;
    if(ownsFullscreen&&document.fullscreenElement===root)Promise.resolve(document.exitFullscreen?.()).catch(()=>{});
    if(ownsExpanded)document.documentElement.classList.remove('viewer-expanded');
    ownsExpanded=ownsFullscreen=seenFullscreen=false;sync();onExit();
    if(restoreFocus&&!disposed)button.focus?.({preventScroll:true});return true;
  }
  listen(button,'click',()=>{try{active?exit():enter();}catch(error){hint.textContent=error.message;onChange(Object.freeze({...state(),error:error.message}));}});
  const setSpeed=value=>{const result=nav.setSpeed(value);sync();return result;};
  listen(speedRange,'input',()=>{if(!disposed)setSpeed(Number(speedRange.value));});
  listen(document,'pointerlockchange',()=>{
    if(document.pointerLockElement===canvas){
      if(!active||disposed){document.exitPointerLock?.();return;}
      wasLocked=true;cursor=pausedForCursor=false;sync();return;
    }
    if(!active||!wasLocked)return;wasLocked=false;
    if(unlockToCursor){unlockToCursor=false;cursor=true;clearMotion();sync();}else exit();
  });
  listen(document,'pointerlockerror',()=>lockFailure(lockGeneration));
  listen(document,'fullscreenchange',()=>{
    if(!active)return;
    if(document.fullscreenElement===root){seenFullscreen=true;sync();}
    else if(ownsFullscreen&&seenFullscreen)exit();
  });
  listen(document,'keydown',event=>{
    if(!active)return;
    if(event.key==='Escape'){own(event);exit();return;}
    if(!['KeyW','KeyA','KeyS','KeyD'].includes(event.code)||event.ctrlKey||event.metaKey||event.altKey)return;
    const target=event.target;
    if(target?.isContentEditable||['INPUT','TEXTAREA','SELECT'].includes(target?.tagName)||!touch&&cursor&&(!pointerLockUnavailable||pausedForCursor))return;
    own(event);keys.add(event.code);movement();
  },true);
  listen(document,'keyup',event=>{if(!active||!keys.has(event.code))return;own(event);keys.delete(event.code);movement();},true);
  listen(document,'mousemove',event=>{
    if(active&&!touch&&document.pointerLockElement===canvas){
      if(press?.locked){press.dx+=event.movementX||0;press.dy+=event.movementY||0;tap.move({pointerId:press.id,clientX:press.x+press.dx,clientY:press.y+press.dy});}
      if(nav.look(event.movementX,event.movementY)){onInteractionStart();dirty=true;requestRender();}
    }
  });
  listen(canvas,'pointerdown',event=>{
    if(!active)return;own(event);
    onInteractionStart();
    if(!touch&&event.button===1){if(document.pointerLockElement===canvas||!cursor)showCursor();else{pausedForCursor=false;requestLock();}return;}
    tap.down(event);
    if(joystickPointer!==null)tap.cancelAll();
    if(press||event.button!==0)return;
    const locked=!touch&&document.pointerLockElement===canvas;
    press={id:event.pointerId,x:event.clientX,y:event.clientY,dx:0,dy:0,locked};
    if(locked)return;
    const rect=canvas.getBoundingClientRect();if(touch&&event.clientX<rect.left+rect.width/2)return;
    canvas.focus?.({preventScroll:true});
    lookPointer={id:event.pointerId,x:event.clientX,y:event.clientY};
    if(!capture(canvas,event.pointerId)){lookPointer=null;tap.cancelAll();press=null;return;}
  },{capture:true,passive:false});
  listen(canvas,'pointermove',event=>{
    if(!active)return;own(event);if(document.pointerLockElement===canvas)return;
    tap.move(event);if(lookPointer?.id!==event.pointerId)return;
    if(!lookPointer.dragging&&press&&Math.hypot(event.clientX-press.x,event.clientY-press.y)<=8)return;
    lookPointer.dragging=true;
    pausedForCursor=false;
    if(nav.look(event.clientX-lookPointer.x,event.clientY-lookPointer.y)){onInteractionStart();dirty=true;requestRender();}
    lookPointer.x=event.clientX;lookPointer.y=event.clientY;
    if(!touch&&!pointerLockUnavailable)requestLock();
  },{capture:true,passive:false});
  const lookEnd=event=>{
    if(!active)return;own(event);
    const current=press?.id===event.pointerId?press:null;
    const accepted=event.type==='pointerup'?tap.up(current?.locked?{pointerId:event.pointerId,clientX:current.x+current.dx,clientY:current.y+current.dy}:event):(tap.cancel(event),false);
    const pick=current&&accepted&&tap.consumeTap();if(current)press=null;
    if(lookPointer?.id===event.pointerId){lookPointer=null;release(canvas,event.pointerId);}
    if(pick){
      const rect=canvas.getBoundingClientRect(),point=current.locked?{clientX:rect.left+rect.width/2,clientY:rect.top+rect.height/2}:{clientX:event.clientX,clientY:event.clientY};
      clearMotion();showCursor();onPick(point);
    }
  };
  for(const type of ['pointerup','pointercancel','lostpointercapture'])listen(canvas,type,lookEnd,{capture:true});
  for(const type of ['click','dblclick','auxclick','contextmenu','wheel'])listen(canvas,type,event=>{if(active)own(event);},{capture:true,passive:false});
  listen(document,'pointerdown',event=>{if(active&&press&&event.pointerId!==press.id)tap.cancelAll();},{capture:true});
  function updateStick(event){
    const r=joystick.getBoundingClientRect(),value=quantizeRoamJoystick(event.clientX-r.left-r.width/2,event.clientY-r.top-r.height/2,Math.max(1,r.width/2-22));
    stick=value;joystick.style.setProperty('--roam-stick-x',`${value.x}px`);joystick.style.setProperty('--roam-stick-y',`${value.y}px`);movement();
  }
  listen(joystick,'pointerdown',event=>{
    if(!active||!touch)return;own(event);onInteractionStart();tap.cancelAll();if(joystickPointer!==null)return;
    joystickPointer=event.pointerId;if(!capture(joystick,event.pointerId)){joystickPointer=null;return;}updateStick(event);
  },{passive:false});
  listen(joystick,'pointermove',event=>{if(!active||joystickPointer!==event.pointerId)return;own(event);updateStick(event);},{passive:false});
  const stickEnd=event=>{if(joystickPointer!==event.pointerId)return;own(event);joystickPointer=null;resetStick();release(joystick,event.pointerId);movement();};
  for(const type of ['pointerup','pointercancel','lostpointercapture'])listen(joystick,type,stickEnd);
  listen(document.defaultView,'blur',()=>{if(active)clearMotion();});
  for(const type of ['resize','orientationchange'])listen(document.defaultView,type,()=>{if(active)clearMotion();});
  listen(document,'visibilitychange',()=>{if(document.hidden)exit({restoreFocus:false});});
  sync();
  return Object.freeze({enter,exit,setSpeed,isActive:()=>active,getState:state,
    setPreparing(value){preparingBadge.hidden=!value;},
    update(now){
      if(!active)return false;
      const delta=lastFrame===null?0:Math.max(0,(now-lastFrame)/1000);lastFrame=now;
      const changed=nav.step(delta)||dirty;dirty=false;
      if(changed){onSpeedChange(nav.getState().actualSpeedMetersPerSecond);onCameraChange(state());}
      const moving=nav.isMoving();if(!moving)lastFrame=null;return moving;
    },
    dispose(){if(disposed)return;disposed=true;exit({restoreFocus:false});cleanups.splice(0).forEach(fn=>fn());ui.remove();},
  });
}
