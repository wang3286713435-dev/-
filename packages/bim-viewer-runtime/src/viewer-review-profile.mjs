/** Display-only account metadata. These fields never grant project or source authority. */
const invalid=()=>{throw new TypeError('账号显示资料无效');};
const text=(value,max)=>{if(value===null)return null;if(typeof value!=='string'||value.length>max||/[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/.test(value))invalid();const clean=value.trim();return clean||null;};
export function validateViewerReviewProfile(value){
 if(!value||typeof value!=='object'||Array.isArray(value)||![Object.prototype,null].includes(Object.getPrototypeOf(value)))invalid();
 const keys=['displayName','username'];for(const key of Reflect.ownKeys(value))if(typeof key!=='string'||!keys.includes(key)||!('value'in Object.getOwnPropertyDescriptor(value,key)))invalid();for(const key of keys)if(!Object.hasOwn(value,key))invalid();
 return Object.freeze({displayName:text(value.displayName,160),username:text(value.username,256)});
}
