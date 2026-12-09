import { classifyViewerComponent, effectiveViewerIfcClass } from './viewer-category-tree.mjs';

const labels = Object.freeze({
  IFCWALL: '墙', IFCSLAB: '楼板', IFCROOF: '屋顶', IFCSTAIR: '楼梯', IFCRAILING: '栏杆',
  IFCBEAM: '梁', IFCCOLUMN: '柱', IFCMEMBER: '结构杆件', IFCPLATE: '板件', IFCFOOTING: '基础', IFCPILE: '桩',
});
const sourceKey = component => component.source?.modelKey ?? null;
const classKey = component => JSON.stringify([sourceKey(component), effectiveViewerIfcClass(component), classifyViewerComponent(component).key]);

/** Resolve only semantic peers from one authorized source and the active tree filters. */
export function createViewerSimilarGroupResolver({ components, getBrowseView }) {
  let classes = null;
  return (stableId, options = {}) => {
    const target = components.get(stableId);
    if (!target) return null;
    const category = classifyViewerComponent(target), ifcClass = effectiveViewerIfcClass(target);
    if (!ifcClass || category.key === 'UNKNOWN') return null;
    const view = getBrowseView(options);
    if (!view?.hasComponent?.(stableId)) return null;
    if (!classes) {
      classes = new Map();
      for (const component of components.values()) {
        const key = classKey(component);
        if (!classes.has(key)) classes.set(key, []);
        classes.get(key).push(component.stableId);
      }
    }
    const stableIds = (classes.get(classKey(target)) ?? []).filter(id => view.hasComponent(id)).sort();
    const ids = new Set();
    for (const id of stableIds) for (const localId of components.get(id).localIds) ids.add(localId);
    if (!ids.size) return null;
    return Object.freeze({
      key: JSON.stringify(['similar-components', sourceKey(target), ifcClass, category.key, options.floorId ?? '', options.systemId ?? '']),
      label: labels[ifcClass] ?? (category.classes.length === 1 || category.key === 'SPRINKLER' ? category.label : ifcClass),
      stableIds: Object.freeze(stableIds), localIds: Object.freeze([...ids].sort((a, b) => a - b)),
      componentCount: stableIds.length,
    });
  };
}
