const CATEGORY_GROUP_RULES = [
  ['DUCT', /^(IFC)?(DUCT|AIRTERMINAL|DAMPER)/],
  ['PIPE', /^(IFC)?(PIPE|VALVE|PUMP|SANITARYTERMINAL|FIRESUPPRESSIONTERMINAL)/],
  ['ELECTRICAL', /^(IFC)?(CABLE|ELECTRIC|LIGHT|OUTLET|SWITCH)/],
  ['STRUCTURE', /^(IFC)?(BEAM|COLUMN|MEMBER|FOOTING|PILE|REINFORCING)/],
  ['ARCHITECTURE', /^(IFC)?(WALL|SLAB|ROOF|DOOR|WINDOW|STAIR|RAMP|CURTAINWALL)/],
  ['EQUIPMENT', /^(IFC)?(UNITARYEQUIPMENT|FLOWTERMINAL|FLOWCONTROLLER|FLOWMOVINGDEVICE|ENERGYCONVERSIONDEVICE|FAN|BOILER|CHILLER)/],
  ['COVERING', /^(IFC)?COVERING/],
  ['PROXY', /^(IFC)?BUILDINGELEMENTPROXY/],
];

export const DEFAULT_PALETTE = Object.freeze({
  DUCT: '#1677FF',
  PIPE: '#58C91E',
  ELECTRICAL: '#E000A8',
  EQUIPMENT: '#F07818',
  ARCHITECTURE: '#B8C4D4',
  STRUCTURE: '#596D85',
  COVERING: '#00AFC5',
  PROXY: '#8754D8',
  OTHER: '#939DA8',
});

export const DEFAULT_SELECTION_COLOR = '#FFD400';
export const VIEWER_PALETTE_VERSION = 3;

const LEGACY_DEFAULT_PALETTE = Object.freeze({
  DUCT:'#5B8DB8', PIPE:'#6FA493', ELECTRICAL:'#B78D62', EQUIPMENT:'#7C88A5',
  ARCHITECTURE:'#9B8F7C', STRUCTURE:'#8A8074', COVERING:'#A89983', PROXY:'#8195A3', OTHER:'#8FA1B3',
});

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

const validOpacity = value => typeof value === 'number' && Number.isFinite(value) && value >= 0 && value <= 1 ? value : 1;

export function resolveViewerStyle(overrides = {}) {
  const selectionColor = typeof overrides?.selectionColor === 'string'
    && HEX_COLOR.test(overrides.selectionColor)
    ? overrides.selectionColor.toUpperCase()
    : DEFAULT_SELECTION_COLOR;
  return {
    palette: resolvePalette(overrides?.palette),
    selectionColor,
    opacity: typeof overrides?.opacity === 'number' && Number.isFinite(overrides.opacity) && overrides.opacity >= 0 && overrides.opacity <= 1 ? overrides.opacity : 1,
    categoryOpacity: Object.fromEntries(Object.keys(DEFAULT_PALETTE).map(group => [group, validOpacity(overrides?.categoryOpacity?.[group])])),
    selectionOpacity: validOpacity(overrides?.selectionOpacity),
    paletteVersion: VIEWER_PALETTE_VERSION,
  };
}

/** One display rule for base SDK writes, selection, isolation and explosion. */
export function resolveItemDisplayOpacity(style, group = 'OTHER', {selected = false, isolatedBackground = false} = {}) {
  return Math.min(validOpacity(style?.opacity), selected ? validOpacity(style?.selectionOpacity)
    : validOpacity(style?.categoryOpacity?.[group]), isolatedBackground ? .06 : 1);
}

export function resolveStoredViewerStyle(currentStyle, legacyPalette) {
  const source=currentStyle&&typeof currentStyle==='object'?currentStyle:{palette:legacyPalette};
  if(source.paletteVersion===undefined||source.paletteVersion===1||source.paletteVersion===2){
    const palette={...source.palette};
    // Only known former defaults migrate. Personal choices survive, and a new
    // versioned preference may deliberately choose any former palette color.
    for(const [group,value]of Object.entries(LEGACY_DEFAULT_PALETTE)){
      if(typeof palette[group]==='string'&&palette[group].toUpperCase()===value)delete palette[group];
    }
    return resolveViewerStyle({...source,palette});
  }
  return resolveViewerStyle(source);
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

function engineeringGroupForItem(ifcCategory, itemId, typeEvidence) {
  const baseGroup = classifyIfcCategory(ifcCategory);
  const base = { group: baseGroup, fact: null };
  const sourceClass = String(ifcCategory ?? '').trim().toUpperCase().replace(/^IFC/, '');
  if (!/^(FLOWSEGMENT|FLOWFITTING|FLOWTERMINAL|FLOWCONTROLLER|FLOWMOVINGDEVICE|FLOWSTORAGEDEVICE|FLOWTREATMENTDEVICE|ENERGYCONVERSIONDEVICE)$/.test(sourceClass)) {
    return base;
  }
  const fact = typeEvidence?.get(itemId);
  if (!fact || fact.localId !== itemId
    || String(fact.sourceIfcClass ?? '').trim().toUpperCase().replace(/^IFC/, '') !== sourceClass
    || !Number.isSafeInteger(fact.typeId) || fact.typeId <= 0
    || !Number.isSafeInteger(fact.relId) || fact.relId <= 0
    || typeof fact.sourceStableId !== 'string' || !fact.sourceStableId
    || !/^IFC[A-Z0-9]+TYPE$/i.test(fact.resolvedIfcTypeClass ?? '')) return base;
  const resolved = classifyIfcCategory(fact.resolvedIfcTypeClass);
  return resolved === 'OTHER' ? base : { group: resolved, fact };
}

/** The optional facts must come from validateEngineeringClassificationEvidence. */
export function buildCategoryIndex(itemsByIfcCategory, geometryIds = null, typeEvidence = null) {
  const groupSets = new Map();
  const itemToGroup = new Map();
  const engineeringEvidence = new Map();
  for (const [ifcCategory, itemIds] of Object.entries(itemsByIfcCategory ?? {})) {
    for (const itemId of itemIds ?? []) {
      if (
        !Number.isInteger(itemId)
        || (geometryIds && !geometryIds.has(itemId))
        || itemToGroup.has(itemId)
      ) continue;
      const resolved = engineeringGroupForItem(ifcCategory, itemId, typeEvidence);
      const group = resolved.group;
      let ids = groupSets.get(group);
      if (!ids) {
        ids = new Set();
        groupSets.set(group, ids);
      }
      itemToGroup.set(itemId, group);
      ids.add(itemId);
      if (resolved.fact) engineeringEvidence.set(itemId,
        Object.freeze({ ...resolved.fact, resolvedEngineeringGroup: group }));
    }
  }
  return {
    groups: new Map(
      [...groupSets]
        .filter(([, ids]) => ids.size > 0)
        .map(([group, ids]) => [group, [...ids]]),
    ),
    itemToGroup,
    engineeringEvidence,
  };
}
