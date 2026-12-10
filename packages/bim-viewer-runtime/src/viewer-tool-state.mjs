/** Revision-scoped independent tools and composable visibility ownership. */
export function createViewerToolState({revisionKey, geometryIds}) {
  if (typeof revisionKey !== 'string' || !revisionKey) throw new Error('Tool revision is required');
  const geometry = new Set(geometryIds), tools = new Map();
  if(!geometry.size || geometry.size>500000 || [...geometry].some(id=>!Number.isSafeInteger(id)||id<=0))throw new Error('Invalid geometry identities');
  let manual = new Set(), serial = 0, disposed = false;
  const check = ids => {
    if (!Array.isArray(ids) || !ids.length || ids.length > geometry.size || new Set(ids).size !== ids.length
      || ids.some(id => !Number.isSafeInteger(id) || !geometry.has(id))) throw new Error('Invalid tool geometry');
    return Object.freeze([...ids].sort((a,b)=>a-b));
  };
  return Object.freeze({
    extendGeometry(ids) {
      if(disposed)throw new Error('Tool session disposed');
      if(!Array.isArray(ids)||ids.some(id=>!Number.isSafeInteger(id)||id<=0))throw new Error('Invalid geometry identities');
      const combined=new Set([...geometry,...ids]);if(combined.size>500000)throw new Error('Invalid geometry identities');
      for(const id of combined)geometry.add(id);
    },
    activate(kind, target) {
      if (disposed) throw new Error('Tool session disposed');
      if (!['hide','dimensions','isolate'].includes(kind) || !target || typeof target.key !== 'string' || !target.key) throw new Error('Invalid component tool');
      const ids = check(target.localIds);
      if (kind !== 'hide') {
        for (const [id,t] of tools) if (t.kind === kind) tools.delete(id);
      }
      if (kind === 'hide') {
        const existing = [...tools.values()].find(t => t.kind === kind && t.target.key === target.key);
        if (existing) {
          const previous=new Set(existing.target.localIds);
          if (ids.every(id=>previous.has(id))) return existing;
          const entry=Object.freeze({...existing,target:Object.freeze({...existing.target,
            localIds:check([...new Set([...existing.target.localIds,...ids])])})});
          tools.set(entry.id,entry);return entry;
        }
        if ([...tools.values()].filter(t=>t.kind==='hide').length >= 100) throw new Error('最多保留100项可撤销隐藏，请先恢复部分构件');
      }
      const entry = Object.freeze({id:`${kind}-${++serial}`,kind,revisionKey,
        target:Object.freeze({key:target.key,label:String(target.label ?? '构件'),localIds:ids,pickedLocalId:target.pickedLocalId ?? ids[0],
          ...(target.scope==='similar'?{scope:'similar'}:{})})});
      tools.set(entry.id,entry); return entry;
    },
    close(id) { const entry=tools.get(id); tools.delete(id); return entry ?? null; },
    list: () => [...tools.values()],
    get: id => tools.get(id) ?? null,
    find: kind => [...tools.values()].find(t=>t.kind===kind) ?? null,
    checkpoint() {
      const entries=new Map(tools), hidden=new Set(manual);
      return () => {if(disposed)return false;tools.clear();for(const [id,t]of entries)tools.set(id,t);manual=new Set(hidden);return true;};
    },
    setManualHidden(ids) { if(disposed) return; const next = new Set(ids); if([...next].some(id=>!geometry.has(id))) throw new Error('Unknown hidden geometry'); manual=next; },
    revealIds(ids,{groupsOnly=false}={}) {
      if(disposed)throw new Error('Tool session disposed');
      const reveal=new Set(check(ids));
      for(const id of reveal)manual.delete(id);
      for(const [id,entry] of tools)if(entry.kind==='hide'&&(!groupsOnly||entry.target.scope==='similar')) {
        const remaining=entry.target.localIds.filter(localId=>!reveal.has(localId));
        if(remaining.length===entry.target.localIds.length)continue;
        if(!remaining.length){tools.delete(id);continue;}
        tools.set(id,Object.freeze({...entry,target:Object.freeze({...entry.target,
          localIds:Object.freeze(remaining),pickedLocalId:remaining.includes(entry.target.pickedLocalId)?entry.target.pickedLocalId:remaining[0]})}));
      }
    },
    manualHiddenIds: () => [...manual].sort((a,b)=>a-b),
    hiddenIds() { const ids = new Set(manual); for (const t of tools.values()) if(t.kind==='hide') for(const id of t.target.localIds) ids.add(id); return [...ids].sort((a,b)=>a-b); },
    clearHidden() { manual.clear(); for(const [id,t] of tools) if(t.kind==='hide')tools.delete(id); },
    dispose() { disposed=true; tools.clear(); manual.clear(); },
  });
}
