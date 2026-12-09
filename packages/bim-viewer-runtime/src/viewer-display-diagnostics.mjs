const freeze = value => {
  if (value && typeof value === 'object') {
    for (const child of Object.values(value)) freeze(child);
    Object.freeze(value);
  }
  return value;
};

/** Bounded read-only evidence from actual visible draw groups, never SDK objects. */
export async function readDisplayedMaterialSnapshot({ model, localIds, geometryIds } = {}) {
  if (!model || !Array.isArray(localIds) || !localIds.length || localIds.length > 8
    || new Set(localIds).size !== localIds.length
    || localIds.some(id => !Number.isSafeInteger(id) || id <= 0 || !geometryIds?.has(id))) {
    throw new Error('仅支持最多8个已知构件的有界只读诊断');
  }
  const samples = [];
  let truncated = false;
  let visitedGroups = 0;
  const items = [];
  for (const localId of localIds) {
    const [chunks, box, visibility, assigned] = await Promise.all([
      model.getItemDrawChunks([localId]), model.getMergedBox?.([localId]), model.getVisible?.([localId]), model.getHighlight?.([localId]),
    ]);
    const bounds = box && !box.isEmpty() ? { min: box.min.toArray(), max: box.max.toArray() } : null;
    items.push({ localId, visible: visibility?.[0] ?? null, bounds,
      ...(Number.isFinite(assigned?.[0]?.opacity)?{assignedOpacity:assigned[0].opacity}:{}) });
    if (chunks.length > 128) truncated = true;
    for (const chunk of chunks.slice(0,128)) {
      const mesh = model.tiles.get(chunk.tileId);
      if (!mesh?.visible) continue;
      const materials = Array.isArray(mesh.material) ? mesh.material : [mesh.material];
      for (const group of mesh.geometry.groups) {
        if (++visitedGroups > 4096) { truncated = true; break; }
        if (!chunk.position.some((start,index) => Math.min(start+chunk.size[index],group.start+group.count)>Math.max(start,group.start))) continue;
        const material = materials[group.materialIndex];
        if (!material) continue;
        if (samples.length >= 256) { truncated = true; break; }
        const uniforms = {};
        for (const [name,uniform] of Object.entries(material.uniforms ?? {})) {
          if (!/opacity|lod|alpha|visibility|depth|renderedFaces/i.test(name) || name.length > 64) continue;
          const value = uniform?.value;
          if ((typeof value === 'number' && Number.isFinite(value)) || typeof value === 'boolean') uniforms[name] = value;
        }
        samples.push({localId,tileId:chunk.tileId,materialIndex:group.materialIndex,
          color: material.color?.getHexString ? `#${material.color.getHexString().toUpperCase()}` : null,
          opacity:Number.isFinite(material.opacity)?material.opacity:null,transparent:material.transparent===true,
          lodGeometry:mesh.geometry.isLODGeometry===true,uniforms});
      }
    }
  }
  return freeze({modelId:model.modelId ?? null,parentModelId:model.parentModelId ?? null,requestedLocalIds:[...localIds],items,samples,truncated});
}
