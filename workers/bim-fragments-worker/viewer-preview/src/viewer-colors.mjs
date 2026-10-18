const CATEGORY_GROUP_RULES = [
  ['DUCT', /^(IFC)?(DUCT|AIRTERMINAL|DAMPER)/],
  ['PIPE', /^(IFC)?(PIPE|VALVE|PUMP|SANITARYTERMINAL)/],
  ['ELECTRICAL', /^(IFC)?(CABLE|ELECTRIC|LIGHT|OUTLET|SWITCH)/],
  ['STRUCTURE', /^(IFC)?(BEAM|COLUMN|MEMBER|FOOTING|PILE|REINFORCING)/],
  ['ARCHITECTURE', /^(IFC)?(WALL|SLAB|ROOF|DOOR|WINDOW|STAIR|RAMP|CURTAINWALL)/],
  ['EQUIPMENT', /^(IFC)?(UNITARYEQUIPMENT|FLOWTERMINAL|FLOWCONTROLLER|FLOWMOVINGDEVICE|ENERGYCONVERSIONDEVICE|FAN|BOILER|CHILLER)/],
  ['COVERING', /^(IFC)?COVERING/],
  ['PROXY', /^(IFC)?BUILDINGELEMENTPROXY/],
];

export const DEFAULT_PALETTE = Object.freeze({
  DUCT: '#5B8DB8',
  PIPE: '#6FA493',
  ELECTRICAL: '#B78D62',
  EQUIPMENT: '#7C88A5',
  ARCHITECTURE: '#9B8F7C',
  STRUCTURE: '#8A8074',
  COVERING: '#A89983',
  PROXY: '#8195A3',
  OTHER: '#8FA1B3',
});

export const DEFAULT_SELECTION_COLOR = '#FFD400';

const HEX_COLOR = /^#[0-9A-F]{6}$/i;

export function classifyIfcCategory(category) {
  const normalized = String(category ?? '').trim().toUpperCase();
  for (const [group, pattern] of CATEGORY_GROUP_RULES) {
    if (pattern.test(normalized)) return group;
  }
  return 'OTHER';
}

export function resolvePalette(overrides = {}) {
  const resolved = { ...DEFAULT_PALETTE };
  for (const group of Object.keys(DEFAULT_PALETTE)) {
    const value = overrides?.[group];
    if (typeof value === 'string' && HEX_COLOR.test(value)) {
      resolved[group] = value.toUpperCase();
    }
  }
  return resolved;
}

export function resolveViewerStyle(overrides = {}) {
  const selectionColor = typeof overrides?.selectionColor === 'string'
    && HEX_COLOR.test(overrides.selectionColor)
    ? overrides.selectionColor.toUpperCase()
    : DEFAULT_SELECTION_COLOR;
  return {
    palette: resolvePalette(overrides?.palette),
    selectionColor,
  };
}

export function resolveStoredViewerStyle(currentStyle, legacyPalette) {
  if (currentStyle && typeof currentStyle === 'object') {
    return resolveViewerStyle(currentStyle);
  }
  return resolveViewerStyle({ palette: legacyPalette });
}

export function createLatestSelectionGuard() {
  let generation = 0;
  return {
    async run(task) {
      const requestGeneration = ++generation;
      const value = await task();
      return {
        accepted: requestGeneration === generation,
        value,
      };
    },
    invalidate() {
      generation += 1;
    },
  };
}

export function buildCategoryIndex(itemsByIfcCategory, geometryIds = null) {
  const groupSets = new Map();
  const itemToGroup = new Map();
  for (const [ifcCategory, itemIds] of Object.entries(itemsByIfcCategory ?? {})) {
    const group = classifyIfcCategory(ifcCategory);
    let ids = groupSets.get(group);
    if (!ids) {
      ids = new Set();
      groupSets.set(group, ids);
    }
    for (const itemId of itemIds ?? []) {
      if (
        !Number.isInteger(itemId)
        || (geometryIds && !geometryIds.has(itemId))
        || itemToGroup.has(itemId)
      ) continue;
      itemToGroup.set(itemId, group);
      ids.add(itemId);
    }
  }
  return {
    groups: new Map(
      [...groupSets]
        .filter(([, ids]) => ids.size > 0)
        .map(([group, ids]) => [group, [...ids]]),
    ),
    itemToGroup,
  };
}
