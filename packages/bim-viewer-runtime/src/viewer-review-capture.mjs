export function composeViewerMeasurementLabels(ctx,{container,canvasRect,width,height}){
 const sx=width/canvasRect.width,sy=height/canvasRect.height;
 ctx.save();
 for(const node of container.querySelectorAll('[data-measurement-label],[data-axis-dimensions] [data-axis],[data-dimension-summary] > div')){
  if(node.hidden||node.closest('[hidden]')||!node.getClientRects().length)continue;
  const rect=node.getBoundingClientRect(),x=(rect.left-canvasRect.left)*sx,y=(rect.top-canvasRect.top)*sy;
  if(rect.width<=0||rect.height<=0||x>=width||y>=height||x+rect.width*sx<=0||y+rect.height*sy<=0)continue;
  ctx.fillStyle='rgba(255,255,255,.95)';ctx.fillRect(x,y,rect.width*sx,rect.height*sy);
  ctx.fillStyle='#123451';ctx.font=`${12*sy}px sans-serif`;ctx.textBaseline='middle';ctx.fillText(node.textContent,x+4*sx,y+rect.height*sy/2);
 }
 for(const guide of container.querySelectorAll('[data-axis-guide]')){
  if(guide.hidden||guide.closest('[hidden]')||!guide.getClientRects().length)continue;
  const values=['anchorX','anchorY','labelX','labelY'].map(key=>Number(guide.dataset[key]));if(!values.every(Number.isFinite))continue;
  const parent=container.getBoundingClientRect();ctx.strokeStyle='#64748b';ctx.lineWidth=Math.max(1,sx);ctx.beginPath();
  ctx.moveTo((parent.left+values[0]-canvasRect.left)*sx,(parent.top+values[1]-canvasRect.top)*sy);
  ctx.lineTo((parent.left+values[2]-canvasRect.left)*sx,(parent.top+values[3]-canvasRect.top)*sy);ctx.stroke();
 }
 ctx.restore();
}

/** Render and copy synchronously: the WebGL buffer is not retained between frames. */
export async function captureViewerReviewImage({canvas,container,scene,render,document=canvas.ownerDocument,maxPixels=2_000_000}={}){
 const rect=canvas.getBoundingClientRect(),ratio=Math.min(1,Math.sqrt(maxPixels/(canvas.width*canvas.height)));
 if(rect.width<=0||rect.height<=0||!Number.isFinite(ratio)||ratio<=0)throw new Error('当前画面不可截图');
 const output=document.createElement('canvas');output.width=Math.max(1,Math.floor(canvas.width*ratio));output.height=Math.max(1,Math.floor(canvas.height*ratio));
 const ctx=output.getContext('2d');if(!ctx)throw new Error('截图画布不可用');
 const helpers=[];scene.traverse(node=>{if(node.userData.viewerSectionHelper){helpers.push([node,node.visible]);node.visible=false;}});
 try{render();ctx.drawImage(canvas,0,0,output.width,output.height);}finally{for(const [node,visible]of helpers)node.visible=visible;render();}
 composeViewerMeasurementLabels(ctx,{container,canvasRect:rect,width:output.width,height:output.height});
 try{return await new Promise((resolve,reject)=>output.toBlob(blob=>blob?resolve(blob):reject(new Error('截图失败')),'image/png'));}
 finally{output.width=1;output.height=1;}
}
