/** Keeps async click detection, selection and inspection on the same display generation. */
export function createComponentInteractions({ pick, resolveLocalId, getVersion, onSelect, onFocus }) {
  let generation = 0;
  let disposed = false;
  const apply = async (component, focus, request, version) => {
    if (disposed || request !== generation || version !== getVersion()) return false;
    await onSelect(component, { generation: request });
    if (disposed || request !== generation || version !== getVersion()) return false;
    if (focus && component) await onFocus(component, { generation: request });
    return true;
  };
  return {
    async click(point, { focus = false } = {}) {
      if (disposed) return false;
      const request = ++generation;
      const version = getVersion();
      const result = await pick(point);
      if (disposed || request !== generation || version !== getVersion()) return false;
      const component = result ? resolveLocalId(result.localId) : null;
      return apply(component, focus, request, version);
    },
    select(component, { focus = false } = {}) {
      if (disposed) return Promise.resolve(false);
      return apply(component, focus, ++generation, getVersion());
    },
    cancel() { generation += 1; },
    dispose() { generation += 1; disposed = true; },
  };
}
