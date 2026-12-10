/** Official SDK item boxes are already world transformed, conservative bounds. */
export async function readUnexplodedComponentBounds({ model, localIds, hiddenLocalIds = new Set(),
  geometryLocalIds, explosion, explosionTarget, maxLocalIds = 256 } = {}) {
  if (explosion !== 0 || explosionTarget !== 0) return null;
  return readNativeComponentBounds({ model, localIds, hiddenLocalIds, geometryLocalIds, maxLocalIds });
}

/** Native Editor delta models own their transformed boxes in the public SDK. */
export async function readNativeComponentBounds({ model, localIds, hiddenLocalIds = new Set(), geometryLocalIds, maxLocalIds = 256 } = {}) {
  if (!model || !Array.isArray(localIds) || localIds.length < 1 || localIds.length > maxLocalIds
    || new Set(localIds).size !== localIds.length
    || localIds.some((id) => !Number.isSafeInteger(id) || id <= 0 || !geometryLocalIds?.has(id))) {
    throw new Error('所选构件超出有界定位支持范围');
  }
  const visible = localIds.filter((id) => !hiddenLocalIds.has(id));
  if (!visible.length) return null;
  model.object.updateMatrixWorld(true);
  // A missing IDs argument means "whole model" in the SDK: always supply it.
  const box = await model.getMergedBox(visible);
  if (!box || box.isEmpty()) return null;
  const min = box.min.toArray(), max = box.max.toArray();
  if (min.length !== 3 || max.length !== 3 || ![...min, ...max].every(Number.isFinite)
    || min.some((value, index) => value > max[index]) || !min.some((value, index) => value < max[index])) {
    throw new Error('所选构件定位边界无效');
  }
  return { bounds: { min, max }, source: 'CONSERVATIVE_ITEM_BOX', localIdCount: visible.length };
}
