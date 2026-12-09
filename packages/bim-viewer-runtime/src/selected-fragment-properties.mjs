// The host must have already checked VIEW_COMPONENT_PROPERTIES and the selected
// source's PROPERTIES grant. A .frag containing attributes does not confer access.
function jsonValue(value) {
  if (typeof value==='number') return Number.isFinite(value) ? value || 0 : null;
  if (value === null || ['string','boolean'].includes(typeof value)) return value;
  if (Array.isArray(value)) return value.map(jsonValue);
  if (ArrayBuffer.isView(value)) return Array.from(value,jsonValue);
  if (value instanceof Map) value=Object.fromEntries([...value].map(([k,v])=>[String(k),v]));
  if (value instanceof Set) return [...value].map(jsonValue);
  if (typeof value === 'object') return Object.fromEntries(Object.entries(value).sort(([a],[b])=>a.localeCompare(b)).map(([k,v]) => [k,jsonValue(v)]));
  return String(value);
}

function attributes(item) {
  return Object.fromEntries(Object.entries(item)
    .filter(([key,raw]) => !key.startsWith('_') && raw != null && !Array.isArray(raw) && Object.hasOwn(raw,'value'))
    .sort(([a],[b])=>a.localeCompare(b))
    .map(([key,raw]) => [key,jsonValue(raw.value)]));
}

const validId = n => Number.isSafeInteger(n) && n > 0;
const nameOf = item => typeof item.Name?.value === 'string' && item.Name.value.trim() ? item.Name.value : null;

// In Fragments 3.4.7 getItemsData([]) means ALL items: never dispatch an empty
// selection. Keep per-component ordering; deduplicate shared set/property reads.
export async function readSelectedFragmentPropertyRecords(model, {stableId,localIds,signal}) {
  signal?.throwIfAborted();
  if (typeof stableId !== 'string' || !stableId.trim() || !Array.isArray(localIds) || !localIds.length ||
      !localIds.every(validId) || ['getGuidsByLocalIds','getItemsData','getRelations'].some(fn => typeof model?.[fn] !== 'function')) return null;
  const ids = [...new Set(localIds)].sort((a,b)=>a-b);
  const guids = await model.getGuidsByLocalIds(ids);
  signal?.throwIfAborted();
  if (!Array.isArray(guids) || guids.length !== ids.length || guids.some(guid => guid !== stableId)) return null;
  async function itemsFor(keys) {
    if (!keys.length) return new Map();
    const rows = await model.getItemsData(keys);
    signal?.throwIfAborted();
    if (!Array.isArray(rows) || rows.length !== keys.length) return null;
    const byId = new Map(rows.map(row => [row?._localId?.value,row]));
    return keys.every(id => typeof byId.get(id)?._category?.value === 'string' && byId.get(id)._category.value.length) ? byId : null;
  }
  async function linksFor(keys,relation) {
    if (!keys.length) return new Map();
    const rows = await model.getRelations(keys);
    signal?.throwIfAborted();
    if (!(rows instanceof Map)) return null;
    const byId = new Map();
    for (const id of keys) {
      const data = rows.get(id)?.data;
      if (!data || typeof data !== 'object' || Array.isArray(data)) return null;
      const refs = Object.hasOwn(data,relation) ? data[relation] : [];
      if (!Array.isArray(refs) || !refs.every(validId)) return null;
      byId.set(id,[...new Set(refs)]);
    }
    return byId;
  }
  const [items,definitions] = await Promise.all([itemsFor(ids),linksFor(ids,'IsDefinedBy')]);
  if (!items || !definitions) return null;
  const definitionIds = [...new Set([...definitions.values()].flat())];
  const sets = await itemsFor(definitionIds);
  if (!sets) return null;
  const psetIds = definitionIds.filter(id => sets.get(id)._category.value === 'IFCPROPERTYSET');
  const members = await linksFor(psetIds,'HasProperties');
  if (!members) return null;
  const props = await itemsFor([...new Set([...members.values()].flat())]);
  signal?.throwIfAborted();
  if (!props) return null;
  return {records:ids.map(id => ({
    localId:id, sourceStableId:stableId, attributes:attributes(items.get(id)),
    propertySets:definitions.get(id).filter(setId => members.has(setId)).map(setId => ({
      localId:setId, name:nameOf(sets.get(setId)), attributes:attributes(sets.get(setId)),
      properties:members.get(setId).map(propertyId => {
        const item = props.get(propertyId), attrs = attributes(item);
        return {localId:propertyId, name:nameOf(item), value:attrs.NominalValue ?? null, attributes:attrs};
      })
    }))
  }))};
}
