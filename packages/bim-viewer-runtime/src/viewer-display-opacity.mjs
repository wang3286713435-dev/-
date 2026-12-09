/** Validate display overrides separately from immutable source material evidence. */
export function displayOpacityById(groups, validIds) {
  if (!Array.isArray(groups) || groups.length > 256) throw new Error('Invalid display opacity groups');
  const values = new Map();
  for (const group of groups) {
    if (!Number.isFinite(group.opacity) || group.opacity < 0 || group.opacity > 1 || !Array.isArray(group.localIds)) throw new Error('Invalid display opacity');
    for (const id of group.localIds) {
      if (!validIds.has(id) || values.has(id)) throw new Error('Invalid display opacity identities');
      values.set(id, group.opacity);
    }
  }
  return values;
}
