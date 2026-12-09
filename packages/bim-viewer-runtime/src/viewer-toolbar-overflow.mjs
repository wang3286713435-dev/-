/** Show a small edge affordance only when more touch tools remain off screen. */
export function createViewerToolbarOverflow({toolbar,window=toolbar.ownerDocument.defaultView}={}){
 let disposed=false;
 const update=()=>{if(disposed)return;const overflow=toolbar.scrollWidth>toolbar.clientWidth+2;toolbar.dataset.moreTools=String(overflow&&toolbar.scrollWidth-toolbar.clientWidth-toolbar.scrollLeft>2);toolbar.setAttribute('aria-label',overflow?'模型查看工具，可左右滑动查看更多':'模型查看工具');};
 const observer=typeof window.ResizeObserver==='function'?new window.ResizeObserver(update):null;observer?.observe(toolbar);
 const mutations=typeof window.MutationObserver==='function'?new window.MutationObserver(update):null;mutations?.observe(toolbar,{childList:true,subtree:true,attributes:true,attributeFilter:['hidden']});
 toolbar.addEventListener('scroll',update,{passive:true});window.addEventListener('resize',update);update();
 return Object.freeze({update,dispose(){if(disposed)return;disposed=true;observer?.disconnect();mutations?.disconnect();toolbar.removeEventListener('scroll',update);window.removeEventListener('resize',update);}});
}
