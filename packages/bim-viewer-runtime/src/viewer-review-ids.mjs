/** getRandomValues also works in a same-LAN HTTP candidate; never substitute Math.random. */
export function createViewerReviewOperationId(cryptoObject=globalThis.crypto){
 if(typeof cryptoObject?.randomUUID==='function')return cryptoObject.randomUUID();
 if(typeof cryptoObject?.getRandomValues!=='function')throw new Error('浏览器缺少安全随机数能力');
 const value=new Uint8Array(16);cryptoObject.getRandomValues(value);value[6]=(value[6]&15)|64;value[8]=(value[8]&63)|128;
 const text=Array.from(value,v=>v.toString(16).padStart(2,'0')).join('');return `${text.slice(0,8)}-${text.slice(8,12)}-${text.slice(12,16)}-${text.slice(16,20)}-${text.slice(20)}`;
}
