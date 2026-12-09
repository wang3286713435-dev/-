import {displayOpacityById} from './viewer-display-opacity.mjs';
/** Display-only alpha composition; no component names, formats or source IDs. */
export function buildGhostOpacityPlan({ geometryIds, targetIds = null, sourceOpacityGroups,
  sourceMinimumOpacityGroups = [], skippedMixedIds = [], baseCeiling = 1, ghostCeiling = .06, overrideSourceOpacity = true, displayOpacityGroups = [] }) {
  if (![baseCeiling, ghostCeiling].every(x => Number.isFinite(x) && x >= 0 && x <= 1)) throw new Error('Invalid opacity ceiling');
  const ids = [...geometryIds], valid = new Set(ids);
  if (ids.length > 500000 || valid.size !== ids.length || ids.some(id => !Number.isSafeInteger(id) || id <= 0)) throw new Error('Invalid geometry identities');
  const display = displayOpacityById(displayOpacityGroups, valid);
  const targets = targetIds === null ? null : new Set(targetIds);
  if (targets && (!targets.size || targets.size !== targetIds.length || [...targets].some(id => !valid.has(id)))) throw new Error('Invalid isolation target');
  const mixed = new Set(skippedMixedIds), source = new Map(), minimum = new Map();
  const read = (groups, map) => {
    for (const {opacity, localIds} of groups) {
      if (!Number.isFinite(opacity) || opacity < 0 || opacity > 1) throw new Error('Invalid source alpha');
      for (const id of localIds) {
        if (!valid.has(id) || map.has(id)) throw new Error('Invalid alpha coverage');
        map.set(id, opacity);
      }
    }
  };
  read(sourceOpacityGroups, source); read(sourceMinimumOpacityGroups, minimum);
  if ([...mixed].some(id => !valid.has(id) || source.has(id)) || source.size + mixed.size !== ids.length) throw new Error('Incomplete alpha coverage');
  const grouped = new Map(), resetIds = [];
  for (const id of ids) {
    const background = targets && !targets.has(id);
    if (mixed.has(id) && !background && !overrideSourceOpacity) { resetIds.push(id); continue; }
    const original = mixed.has(id) ? minimum.get(id) : source.get(id);
    if (original === undefined && !overrideSourceOpacity) throw new Error('Mixed material minimum alpha unavailable');
    const ceiling = Math.min(baseCeiling, display.get(id) ?? 1, background ? ghostCeiling : 1);
    const opacity = overrideSourceOpacity ? ceiling : Math.min(original, ceiling);
    if (!grouped.has(opacity)) grouped.set(opacity, []);
    grouped.get(opacity).push(id);
  }
  return { groups: [...grouped].sort(([a],[b]) => a-b).map(([opacity, localIds]) => ({opacity,localIds: localIds.sort((a,b)=>a-b)})),
    resetIds, mixedBackgroundPolicy: overrideSourceOpacity ? 'USER_DISPLAY_OPACITY' : 'CONSERVATIVE_MINIMUM_SOURCE_ALPHA' };
}

/** Serialized public SDK writes; model replacement is supplied by the host. */
export function createGhostIsolationController({getModel, ...source}) {
  let targetIds = null, generation = 0, disposed = false, queue = Promise.resolve();
  const apply = () => {
    if (disposed) return Promise.resolve(false);
    const version = generation;
    const operation = queue.catch(()=>{}).then(async()=>{
      if(disposed || version !== generation) return false;
      const model=getModel(); if(!model) return false;
      const plan=buildGhostOpacityPlan({...source,targetIds});
      const current=()=>!disposed && version===generation && getModel()===model;
      if(plan.resetIds.length) { await model.resetOpacity(plan.resetIds); if(!current())return false; }
      for(const group of plan.groups) { if(!current())return false; await model.setOpacity(group.localIds,group.opacity); }
      return current();
    });
    queue=operation;return operation;
  };
  return Object.freeze({
    setTarget(ids, style = {}) { if(disposed)return Promise.resolve(false); const next=ids===null ? null : [...ids];
      const options={...source,...(style.baseCeiling===undefined?{}:{baseCeiling:style.baseCeiling}),
        ...(style.overrideSourceOpacity===undefined?{}:{overrideSourceOpacity:style.overrideSourceOpacity}),
        ...(style.displayOpacityGroups===undefined?{}:{displayOpacityGroups:style.displayOpacityGroups})};buildGhostOpacityPlan({...options,targetIds:next});
      source=options;targetIds=next;generation++;return apply(); },
    apply,
    target:()=>targetIds && [...targetIds],
    settled:()=>queue.catch(()=>{}),
    dispose(){disposed=true;generation++;},
  });
}
