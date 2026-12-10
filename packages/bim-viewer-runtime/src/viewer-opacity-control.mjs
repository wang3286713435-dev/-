const escapeText = value => String(value).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));

/** Native disclosure supplies keyboard and touch semantics without a second popup. */
export function opacityControlMarkup({id,label,summary='不透明度',percent=100,resetId=`reset-${id}`}) {
  if (!/^[a-zA-Z][-_a-zA-Z0-9]*$/.test(id) || !/^[a-zA-Z][-_a-zA-Z0-9]*$/.test(resetId)) throw new TypeError('Invalid opacity control identity');
  const value=Number.isFinite(percent)?Math.max(0,Math.min(100,Math.round(percent))):100;
  return `<details class="viewer-opacity-control" data-opacity-control="${id}"><summary><span>${escapeText(summary)}</span><output id="${id}-value" for="${id}">${value}%</output></summary><div class="viewer-opacity-control__range"><input id="${id}" type="range" min="0" max="100" step="1" value="${value}" aria-label="${escapeText(label)}" aria-valuetext="${value}% 不透明度" /><button id="${resetId}" type="button" aria-label="${escapeText(label)}恢复100%">恢复</button></div></details>`;
}

export function createOpacityControl({document,id,label,value,onInput,onChange,onReset}) {
  const host=document.createElement('div');host.innerHTML=opacityControlMarkup({id,label,percent:value*100});
  const element=host.firstElementChild,input=element.querySelector('input'),output=element.querySelector('output'),reset=element.querySelector('button');
  const update=alpha=>{const percent=Math.round(alpha*100);input.value=String(percent);input.setAttribute('aria-valuetext',`${percent}% 不透明度`);output.value=`${percent}%`;};
  input.addEventListener('input',()=>{const value=Number(input.value)/100;update(value);onInput(value);});
  input.addEventListener('change',()=>onChange(Number(input.value)/100));
  reset.addEventListener('click',()=>{update(1);onReset();});
  return {element,update};
}
