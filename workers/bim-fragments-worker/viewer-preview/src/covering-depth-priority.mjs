export const COVERING_DEPTH_CUSTOM_ID = 'zhuoyu-relation-covering-depth-v1';

function normalizedLocalIds(localIds) {
  return [...new Set(localIds ?? [])]
    .filter((localId) => Number.isSafeInteger(localId) && localId > 0)
    .sort((left, right) => left - right);
}

function materialsOf(tile) {
  if (!tile) return [];
  return Array.isArray(tile.material) ? tile.material : [tile.material];
}

export class CoveringDepthPriorityController {
  constructor({ model, localIds, createColor, renderedFaces, onFallback = null }) {
    if (!model || !createColor) {
      throw new Error('covering depth dependencies are required');
    }
    this.model = model;
    this.localIds = Object.freeze(normalizedLocalIds(localIds));
    this.createColor = createColor;
    this.renderedFaces = renderedFaces;
    this.onFallback = onFallback;
    this.disposed = false;
    this.scanScheduled = false;
    this.lastColor = null;
    this.state = this.localIds.length > 0 ? 'PENDING' : 'INACTIVE';
    this.onTileSet = () => this.scheduleMaterialScan();
    this.onTileUpdated = () => this.scheduleMaterialScan();
    this.onViewUpdated = () => this.scheduleMaterialScan();
    if (this.localIds.length > 0) {
      this.model.tiles.onItemSet.add(this.onTileSet);
      this.model.tiles.onItemUpdated.add(this.onTileUpdated);
      this.model.onViewUpdated.add(this.onViewUpdated);
    }
  }

  materialDefinition(color) {
    return {
      color: this.createColor(color),
      renderedFaces: this.renderedFaces,
      opacity: 1,
      transparent: false,
      customId: COVERING_DEPTH_CUSTOM_ID,
      depthTest: true,
      depthWrite: true,
      preserveOriginalMaterial: true,
      _explicitProps: [
        'customId',
        'depthTest',
        'depthWrite',
        'renderedFaces',
        'opacity',
        'transparent',
      ],
    };
  }

  async apply(color) {
    if (this.disposed || this.localIds.length === 0) return false;
    try {
      await this.model.highlight(
        this.localIds,
        this.materialDefinition(color),
      );
      this.lastColor = color;
      this.state = 'READY';
      this.scanCurrentMaterials();
      return true;
    } catch (error) {
      this.state = 'FALLBACK';
      this.onFallback?.(error);
      return false;
    }
  }

  scanCurrentMaterials() {
    if (this.disposed) return 0;
    let updated = 0;
    for (const tile of this.model.tiles.values()) {
      for (const material of materialsOf(tile)) {
        if (material?.userData?.customId !== COVERING_DEPTH_CUSTOM_ID) continue;
        material.polygonOffset = true;
        material.polygonOffsetFactor = -2;
        material.polygonOffsetUnits = -2;
        material.depthTest = true;
        material.depthWrite = true;
        material.needsUpdate = true;
        updated += 1;
      }
    }
    return updated;
  }

  scheduleMaterialScan() {
    if (this.disposed || this.scanScheduled) return;
    this.scanScheduled = true;
    queueMicrotask(() => {
      this.scanScheduled = false;
      this.scanCurrentMaterials();
    });
  }

  dispose() {
    if (this.disposed) return;
    if (this.localIds.length > 0) {
      this.model.tiles.onItemSet.remove(this.onTileSet);
      this.model.tiles.onItemUpdated.remove(this.onTileUpdated);
      this.model.onViewUpdated.remove(this.onViewUpdated);
    }
    this.disposed = true;
  }
}
