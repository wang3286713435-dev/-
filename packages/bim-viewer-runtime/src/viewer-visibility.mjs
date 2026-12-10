export function partitionIsolation(geometryIds, selectedIds) {
  const visible = [...new Set(selectedIds)];
  if (!visible.length || visible.some((id) => !Number.isSafeInteger(id) || !geometryIds.has(id))) {
    throw new Error('所选构件几何不属于当前模型');
  }
  const selection = new Set(visible);
  return { visible, hidden: [...geometryIds].filter((id) => !selection.has(id)) };
}
