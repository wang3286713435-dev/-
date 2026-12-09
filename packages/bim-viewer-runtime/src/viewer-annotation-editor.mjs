import {validateAnnotationPayload,validateAnnotationMarks,REVIEW_LIMITS} from './viewer-review-contract.mjs';

const clamp=(value,min=0,max=1)=>Math.max(min,Math.min(max,value));
const defaultMarkText='文字标注';
function markBounds(mark){
 if(mark.type==='circle')return {min:mark.center.map((n,i)=>n-mark.radius[i]),max:mark.center.map((n,i)=>n+mark.radius[i])};
 const points=mark.type==='arrow'?[mark.start,mark.end]:mark.type==='freehand'?mark.points:[mark.position];
 return {min:[Math.min(...points.map(p=>p[0])),Math.min(...points.map(p=>p[1]))],max:[Math.max(...points.map(p=>p[0])),Math.max(...points.map(p=>p[1]))]};
}
const boundedDelta=(mark,delta)=>{const bounds=markBounds(mark);return delta.map((n,i)=>clamp(n,-bounds.min[i],1-bounds.max[i]));};
export function translateAnnotationMark(value,delta){
 const mark=validateAnnotationMarks([value])[0];
 if(!Array.isArray(delta)||delta.length!==2||!Number.isFinite(delta[0])||!Number.isFinite(delta[1]))throw new TypeError('移动距离必须是两个有限数');
 const move=boundedDelta(mark,delta),point=p=>p.map((n,i)=>clamp(n+move[i]));
 let result;
 if(mark.type==='circle')result={...mark,center:mark.center.map((n,i)=>clamp(n+move[i],mark.radius[i],1-mark.radius[i]))};
 else if(mark.type==='arrow')result={...mark,start:point(mark.start),end:point(mark.end)};
 else if(mark.type==='freehand')result={...mark,points:mark.points.map(point)};
 else result={...mark,position:point(mark.position)};
 return validateAnnotationMarks([result])[0];
}

/** Pure 2D commands. The undo stack shares the immutable viewpoint, never model-sized clones. */
export function createAnnotationEditModel(value){
 const original=validateAnnotationPayload(value),history=[];
 let payload=original,selectedId=null,dirty=false;
 const editable=value=>JSON.stringify([value.description,value.marks]);
 const baseline=editable(original);
 const commit=(marks,description=payload.description,nextSelection=selectedId)=>{
  if(typeof description!=='string'||description.length>REVIEW_LIMITS.description||/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f]/.test(description))throw new TypeError('说明文字超出允许范围');
  const next=Object.freeze({...original,description,marks:validateAnnotationMarks(marks)});
  if(editable(next)===editable(payload)){selectedId=nextSelection;return false;}
  history.push({payload,selectedId});if(history.length>50)history.shift();
  payload=next;selectedId=nextSelection;dirty=editable(payload)!==baseline;return true;
 };
 return Object.freeze({
  getState:()=>Object.freeze({payload,selectedId,canUndo:history.length>0,dirty}),
  select(id){if(id!==null&&!payload.marks.some(mark=>mark.id===id))return false;selectedId=id;return true;},
  addMark(mark){return commit([...payload.marks,mark],payload.description,mark.id);},
  updateMark(id,changes){
   const current=payload.marks.find(mark=>mark.id===id);if(!current)throw new TypeError('未选择标记');
   if(Object.hasOwn(changes,'id')&&changes.id!==id||Object.hasOwn(changes,'type')&&changes.type!==current.type)throw new TypeError('标记身份不能更改');
   return commit(payload.marks.map(mark=>mark.id===id?{...mark,...changes,id,type:mark.type}:mark));
  },
  updateSelectedText(text){
   const mark=payload.marks.find(mark=>mark.id===selectedId);if(mark?.type!=='text')throw new TypeError('请选择文字标记');
   return commit(payload.marks.map(value=>value.id===selectedId?{...value,text}:value));
  },
  setDescription(description){return commit(payload.marks,description);},
  deleteSelected(){return commit(payload.marks.filter(mark=>mark.id!==selectedId),payload.description,null);},
  clear(){return commit([],payload.description,null);},
  undo(){const previous=history.pop();if(!previous)return false;payload=previous.payload;selectedId=previous.selectedId;dirty=editable(payload)!==baseline;return true;},
 });
}

export function createViewerAnnotationEditor({container,document=globalThis.document,onSave,onClose=()=>{}}={}){
 if(!container?.append||!document?.createElement||typeof onSave!=='function')throw new TypeError('批注编辑器需要容器、页面和保存接口');
 const urlApi=document.defaultView?.URL??globalThis.URL;
 if(typeof urlApi?.createObjectURL!=='function'||typeof urlApi?.revokeObjectURL!=='function')throw new TypeError('当前浏览器不能预览截图');
 const listeners=[],controls=[];
 const make=(tag,className,text)=>{const element=document.createElement(tag);if(className)element.classList.add(className);if(text!==undefined)element.textContent=text;return element;};
 const on=(element,type,fn,options)=>{element.addEventListener(type,fn,options);listeners.push(()=>element.removeEventListener(type,fn,options));};
 const button=(label,fn)=>{const el=make('button','viewer-annotation-editor__button',label);el.type='button';el.setAttribute('aria-label',label);on(el,'click',()=>{if(!el.disabled)fn();});controls.push(el);return el;};
 const dialog=make('dialog','viewer-annotation-editor');dialog.hidden=true;dialog.setAttribute('aria-label','截图批注编辑器');
 const header=make('header','viewer-annotation-editor__header'),heading=make('h2','','截图批注');
 const closeButton=button('关闭批注编辑器',()=>close());header.append(heading,closeButton);
 const form=make('div','viewer-annotation-editor__fields');
 const nameLabel=make('label','','名称'),nameInput=make('input');nameInput.type='text';nameInput.maxLength=256;nameInput.setAttribute('aria-label','批注名称');nameLabel.append(nameInput);
 const descriptionLabel=make('label','','说明'),description=make('textarea');description.maxLength=REVIEW_LIMITS.description;description.rows=2;description.setAttribute('aria-label','批注说明');descriptionLabel.append(description);
 const textLabel=make('label','viewer-annotation-editor__text-label','标记文字'),textInput=make('textarea');textInput.rows=2;textInput.maxLength=REVIEW_LIMITS.markText;textInput.value=defaultMarkText;textInput.setAttribute('aria-label','标记文字');textLabel.append(textInput);textLabel.hidden=true;
 form.append(nameLabel,descriptionLabel,textLabel);controls.push(nameInput,description,textInput);
 const toolbar=make('div','viewer-annotation-editor__toolbar');toolbar.setAttribute('role','toolbar');toolbar.setAttribute('aria-label','批注工具');
 const toolButtons=new Map();
 for(const [type,label,caption]of [['select','选择标记','选择'],['circle','绘制圆圈','圆圈'],['freehand','绘制画笔','画笔'],['arrow','绘制箭头','箭头'],['text','添加文字','文字']]){
  const control=button(label,()=>{cancelGesture();tool=type;error='';sync();});control.textContent=caption;toolButtons.set(type,control);toolbar.append(control);
 }
 const editCommand=command=>{if(!model||busy)return;cancelGesture();try{model[command]();description.value=model.getState().payload.description;error='';renderMarks();sync();}catch(cause){report(cause);}};
 const undoButton=button('撤销修改',()=>editCommand('undo')),deleteButton=button('删除选中标记',()=>editCommand('deleteSelected')),clearButton=button('清空标记',()=>editCommand('clear'));
 undoButton.textContent='撤销';deleteButton.textContent='删除';clearButton.textContent='清空';toolbar.append(undoButton,deleteButton,clearButton);
 const stage=make('div','viewer-annotation-editor__stage'),frame=make('div','viewer-annotation-editor__frame'),imageElement=make('img','viewer-annotation-editor__image');
 const svgMake=(tag,attributes={})=>{const el=document.createElementNS('http://www.w3.org/2000/svg',tag);for(const [key,value]of Object.entries(attributes))el.setAttribute(key,String(value));return el;};
 const svg=svgMake('svg',{'aria-label':'截图标记画布',role:'img',preserveAspectRatio:'none'}),marksLayer=svgMake('g'),previewLayer=svgMake('g',{'pointer-events':'none'});
 svg.classList.add('viewer-annotation-editor__canvas');svg.append(marksLayer,previewLayer);
 imageElement.alt='原始模型截图';imageElement.draggable=false;frame.append(imageElement,svg);stage.append(frame);
 const markList=make('div','viewer-annotation-editor__marks');markList.setAttribute('aria-label','已有标记');
 const status=make('p','viewer-annotation-editor__status');status.setAttribute('role','status');status.setAttribute('aria-live','polite');
 const footer=make('footer','viewer-annotation-editor__footer'),saveButton=button('保存批注',()=>void save());footer.append(status,saveButton);
 dialog.append(header,toolbar,stage,markList,form,footer);container.append(dialog);
 let model=null,image=null,blobUrl=null,editing=false,opened=false,busy=false,disposed=false,error='',generation=0;
 let tool='select',gesture=null,nextMarkId=1,imageWidth=1000,imageHeight=750;
 const markElements=new Map(),color='#E34545';
 const fitImage=()=>{
  if(!opened)return;const rect=stage.getBoundingClientRect(),width=stage.clientWidth||rect.width,height=stage.clientHeight||rect.height;
  if(!(width>0&&height>0))return;const scale=Math.min(width/imageWidth,height/imageHeight);
  frame.style.width=`${imageWidth*scale}px`;frame.style.height=`${imageHeight*scale}px`;
 };
 const releaseImage=()=>{if(blobUrl!==null){urlApi.revokeObjectURL(blobUrl);blobUrl=null;}imageElement.removeAttribute('src');image=null;};
 const sync=()=>{
  for(const el of controls)el.disabled=busy;for(const [type,el]of toolButtons)el.setAttribute('aria-pressed',String(tool===type));const state=model?.getState();
  undoButton.disabled=busy||!state?.canUndo;deleteButton.disabled=busy||!state?.selectedId;clearButton.disabled=busy||!state?.payload.marks.length;
  for(const el of markList.children)el.disabled=busy;
  textLabel.hidden=tool!=='text'&&!state?.payload.marks.some(mark=>mark.id===state.selectedId&&mark.type==='text');dialog.setAttribute('aria-busy',String(busy));status.textContent=busy?'正在保存…':error;
 };
 const report=cause=>{error=cause instanceof Error?cause.message:'保存失败，请重试';sync();};
 const newMarkId=()=>{const ids=new Set(model.getState().payload.marks.map(mark=>mark.id));let id;do{id=`mark-${generation}-${nextMarkId++}`;}while(ids.has(id));return id;};
 const consume=event=>{event.preventDefault();event.stopPropagation();};
 const pointerPoint=(event,rect=gesture?.rect??svg.getBoundingClientRect())=>{if(!(rect.width>0&&rect.height>0)||![event.clientX,event.clientY].every(Number.isFinite))return null;return [clamp((event.clientX-rect.left)/rect.width),clamp((event.clientY-rect.top)/rect.height)];};
 const targetMarkId=target=>{for(let el=target;el&&el!==svg;el=el.parentNode){const id=el.getAttribute?.('data-mark-id');if(id)return id;}return null;};
 function drawMark(mark){
  const group=svgMake('g',{'data-mark-id':mark.id}),w=imageWidth,h=imageHeight,unit=Math.min(w,h);
  const attrs={fill:'none',stroke:mark.color,'stroke-width':mark.strokeWidth*unit,'stroke-linecap':'round','stroke-linejoin':'round'};
  if(mark.type==='circle')group.append(svgMake('ellipse',{...attrs,cx:mark.center[0]*w,cy:mark.center[1]*h,rx:mark.radius[0]*w,ry:mark.radius[1]*h}));
  else if(mark.type==='freehand')group.append(svgMake('path',{...attrs,d:mark.points.map((p,i)=>`${i?'L':'M'}${p[0]*w} ${p[1]*h}`).join(' ')}));
  else if(mark.type==='arrow'){
   const start=[mark.start[0]*w,mark.start[1]*h],end=[mark.end[0]*w,mark.end[1]*h],dx=end[0]-start[0],dy=end[1]-start[1],length=Math.hypot(dx,dy),head=Math.min(unit*.025,length*.4);
   group.append(svgMake('line',{...attrs,x1:start[0],y1:start[1],x2:end[0],y2:end[1]}));
   if(length>0){const a=[end[0]-head*dx/length-head*.5*dy/length,end[1]-head*dy/length+head*.5*dx/length],b=[end[0]-head*dx/length+head*.5*dy/length,end[1]-head*dy/length-head*.5*dx/length];group.append(svgMake('path',{...attrs,'data-arrow-head':'true',d:`M${a.join(' ')} L${end.join(' ')} L${b.join(' ')}`}));}
  }
  else if(mark.type==='text'){
   const el=svgMake('text',{x:mark.position[0]*w,y:mark.position[1]*h,fill:mark.color,'font-size':mark.fontSize*unit,'font-family':'sans-serif','dominant-baseline':'hanging'});
   for(const [index,line]of mark.text.split('\n').entries()){const span=svgMake('tspan',{x:mark.position[0]*w,dy:index?'1.2em':'0'});span.textContent=line;el.append(span);}group.append(el);
  }
  return group;
 }
 function renderMarks(){
  marksLayer.replaceChildren();previewLayer.replaceChildren();markList.replaceChildren();markElements.clear();
  if(!model)return;const state=model.getState();
  for(const [index,mark]of state.payload.marks.entries()){
   const group=drawMark(mark),bounds=markBounds(mark),hit=svgMake('rect',{x:bounds.min[0]*imageWidth,y:bounds.min[1]*imageHeight,width:Math.max((bounds.max[0]-bounds.min[0])*imageWidth,1),height:Math.max((bounds.max[1]-bounds.min[1])*imageHeight,1),fill:'transparent',stroke:mark.id===state.selectedId?'#2563EB':'none','stroke-width':1,'vector-effect':'non-scaling-stroke','stroke-dasharray':'4 3'});
   group.append(hit);marksLayer.append(group);markElements.set(mark.id,group);
   const el=make('button','viewer-annotation-editor__mark',`${index+1}`);el.type='button';el.dataset.markId=mark.id;
   el.setAttribute('aria-label',`选择标记 ${index+1}`);el.setAttribute('aria-pressed',String(mark.id===state.selectedId));markList.append(el);
  }
  const selected=state.payload.marks.find(mark=>mark.id===state.selectedId);if(selected?.type==='text')textInput.value=selected.text;
 }
 function cancelGesture(){const active=gesture;gesture=null;previewLayer.replaceChildren();active?.element?.removeAttribute('transform');if(active&&svg.hasPointerCapture?.(active.id))svg.releasePointerCapture(active.id);}
 function previewGesture(event){
  if(!gesture||event.pointerId!==gesture.id)return;const point=pointerPoint(event);if(!point)return;
  gesture.end=point;
  if(gesture.mode==='move'){
   gesture.delta=boundedDelta(gesture.mark,point.map((n,i)=>n-gesture.start[i]));
   gesture.element.setAttribute('transform',`translate(${gesture.delta[0]*imageWidth} ${gesture.delta[1]*imageHeight})`);return;
  }
  const [start,end]=[gesture.start,gesture.end];
  if(gesture.tool==='freehand'){
   const last=gesture.points.at(-1),rect=gesture.rect;
   if(Math.hypot((point[0]-last[0])*rect.width,(point[1]-last[1])*rect.height)>=2){if(gesture.points.length<REVIEW_LIMITS.pointsPerMark)gesture.points.push(point);else gesture.points[gesture.points.length-1]=point;}
   gesture.preview={id:'draft',type:'freehand',color,strokeWidth:.003,points:gesture.points};
  }else if(gesture.tool==='text'){previewLayer.replaceChildren();return;}
  else if(gesture.tool==='arrow')gesture.preview={id:'draft',type:'arrow',color,strokeWidth:.003,start,end};
  else gesture.preview={id:'draft',type:'circle',color,strokeWidth:.003,center:start.map((v,i)=>(v+end[i])/2),radius:start.map((v,i)=>Math.abs(end[i]-v)/2)};
  previewLayer.replaceChildren(drawMark(gesture.preview));
 }
 on(svg,'pointerdown',event=>{
  consume(event);if(!model||busy||event.button!==0)return;
  if(event.isPrimary===false||gesture){cancelGesture();return;}
  const rect=svg.getBoundingClientRect(),point=pointerPoint(event,rect);if(!point)return;
  if(tool==='select'){
   const id=targetMarkId(event.target);model.select(id);renderMarks();sync();if(!id)return;
   const mark=model.getState().payload.marks.find(mark=>mark.id===id);if(!mark)return;
   gesture={id:event.pointerId,start:point,end:point,mode:'move',mark,delta:[0,0],element:markElements.get(id),rect};
   try{svg.setPointerCapture?.(event.pointerId);}catch{cancelGesture();}return;
  }
  if(!['circle','freehand','arrow','text'].includes(tool))return;
  gesture={id:event.pointerId,start:point,end:point,preview:null,points:[point],tool,rect};
  try{svg.setPointerCapture?.(event.pointerId);}catch{cancelGesture();}
 });
 on(svg,'pointermove',event=>{consume(event);previewGesture(event);});
 on(svg,'pointerup',event=>{
  consume(event);if(!gesture||event.pointerId!==gesture.id)return;
  previewGesture(event);const current=gesture;cancelGesture();
  if(current.mode==='move'){
   if(Math.hypot(current.delta[0]*current.rect.width,current.delta[1]*current.rect.height)<4)return;
   try{model.updateMark(current.mark.id,translateAnnotationMark(current.mark,current.delta));error='';renderMarks();sync();}catch(cause){report(cause);}return;
  }
  if(current.tool==='text'){
   if(Math.hypot(...current.end.map((n,i)=>n-current.start[i]))>.02)return;
   try{model.addMark({id:newMarkId(),type:'text',color,position:current.end,text:textInput.value,fontSize:.03});error='';renderMarks();sync();}catch(cause){report(cause);}return;
  }
  if(!current.preview||current.tool==='circle'&&current.preview.radius.some(v=>v<.002)||current.tool==='freehand'&&current.preview.points.length<2||current.tool==='arrow'&&Math.hypot(...current.end.map((n,i)=>n-current.start[i]))<.005)return;
  try{model.addMark({...current.preview,id:newMarkId()});error='';renderMarks();sync();}catch(cause){report(cause);}
 });
 for(const type of ['pointercancel','lostpointercapture'])on(svg,type,event=>{consume(event);if(gesture?.id===event.pointerId)cancelGesture();});
 on(imageElement,'load',()=>{if(!opened)return;imageWidth=Number.isFinite(imageElement.naturalWidth)&&imageElement.naturalWidth>0?imageElement.naturalWidth:1000;imageHeight=Number.isFinite(imageElement.naturalHeight)&&imageElement.naturalHeight>0?imageElement.naturalHeight:750;svg.setAttribute('viewBox',`0 0 ${imageWidth} ${imageHeight}`);renderMarks();fitImage();});
 const Resize=document.defaultView?.ResizeObserver??globalThis.ResizeObserver;
 if(typeof Resize==='function'){const observer=new Resize(()=>{cancelGesture();fitImage();});observer.observe(stage);listeners.push(()=>observer.disconnect());}
 for(const target of [document.defaultView,document.defaultView?.visualViewport])if(target?.addEventListener)on(target,'resize',()=>{cancelGesture();fitImage();});
 function close(){
  nameInput.value='';description.value='';textInput.value=defaultMarkText;
  if(!opened)return;cancelGesture();opened=false;generation++;busy=false;model=null;error='';editing=false;tool='select';releaseImage();renderMarks();
  dialog.close?.();dialog.hidden=true;sync();onClose();
 }
 async function save(){
  if(!opened||busy||disposed)return;
  const attempt=generation;
  try{
   const name=nameInput.value.trim();if(!name||name.length>256||/[\u0000-\u001f\u007f]/.test(name))throw new TypeError('请输入有效批注名称');
   model.setDescription(description.value);
   const selected=model.getState().payload.marks.find(mark=>mark.id===model.getState().selectedId);if(selected?.type==='text')model.updateSelectedText(textInput.value);
   const payload=validateAnnotationPayload(model.getState().payload),request={payload,name};if(!editing)request.image=image;
   busy=true;error='';sync();await onSave(request);
   if(opened&&!disposed&&generation===attempt)close();
  }catch(cause){if(opened&&!disposed&&generation===attempt){busy=false;report(cause);}}
 }
 on(description,'change',()=>{if(!model||busy)return;try{model.setDescription(description.value);error='';sync();}catch(cause){report(cause);}});
 on(textInput,'change',()=>{if(!model||busy)return;const state=model.getState();if(!state.payload.marks.some(mark=>mark.id===state.selectedId&&mark.type==='text'))return;try{model.updateSelectedText(textInput.value);error='';renderMarks();sync();}catch(cause){report(cause);}});
 on(markList,'click',event=>{if(!model||busy)return;const id=event.target?.dataset?.markId;if(!id)return;cancelGesture();model.select(id);tool='select';renderMarks();sync();});
 on(dialog,'cancel',event=>{event.preventDefault();if(!busy)close();});
 for(const type of ['pointerdown','pointermove','pointerup','click','dblclick','wheel','keydown'])on(dialog,type,event=>event.stopPropagation());
 return Object.freeze({
  open(value){
   if(disposed)throw new Error('批注编辑器已关闭');if(busy)throw new Error('批注正在保存');
   if(!value?.image||typeof value.image.arrayBuffer!=='function'||value.image.type!=='image/png'||!(value.image.size>0))throw new TypeError('需要原始 PNG 截图');
   const next=createAnnotationEditModel(value.payload);if(opened)close();
   model=next;editing=Boolean(value.record);image=value.image;nameInput.value=typeof value.name==='string'?value.name:'';description.value=model.getState().payload.description;textInput.value=defaultMarkText;
   blobUrl=urlApi.createObjectURL(image);imageElement.src=blobUrl;opened=true;error='';generation++;tool='select';dialog.hidden=false;
   imageWidth=1000;imageHeight=750;svg.setAttribute('viewBox','0 0 1000 750');renderMarks();dialog.showModal?.();sync();fitImage();nameInput.focus?.({preventScroll:true});
  },
  close,
  dispose(){if(disposed)return;close();disposed=true;for(const cleanup of listeners.splice(0))cleanup();dialog.remove();},
  getState:()=>Object.freeze({open:opened,busy,error,name:nameInput.value,payload:model?.getState().payload??null,selectedId:model?.getState().selectedId??null}),
 });
}
