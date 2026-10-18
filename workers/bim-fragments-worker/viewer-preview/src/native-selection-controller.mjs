function normalizedLocalIds(localIds) {
  return [...new Set(localIds ?? [])]
    .filter((localId) => Number.isSafeInteger(localId) && localId > 0)
    .sort((left, right) => left - right);
}

export class NativeSelectionController {
  constructor({ model, fragments, resolveBaseColor, createColor }) {
    if (!model || !fragments || !resolveBaseColor || !createColor) {
      throw new Error('native selection dependencies are required');
    }
    this.model = model;
    this.fragments = fragments;
    this.resolveBaseColor = resolveBaseColor;
    this.createColor = createColor;
    this.stableSelection = null;
    this.generation = 0;
    this.queue = Promise.resolve();
  }

  get current() {
    return this.stableSelection;
  }

  select(selection) {
    const requestGeneration = ++this.generation;
    const localIds = normalizedLocalIds(selection?.localIds);
    if (localIds.length === 0) {
      return Promise.reject(new Error('selection has no valid geometry IDs'));
    }
    const requested = {
      stableId: selection?.stableId ?? null,
      pickedLocalId: selection?.pickedLocalId ?? localIds[0],
      localIds: Object.freeze(localIds),
      color: selection.color,
    };
    const operation = this.queue.catch(() => {}).then(async () => {
      if (requestGeneration !== this.generation) {
        return { accepted: false, mode: 'NATIVE_COLOR' };
      }
      const previous = this.stableSelection;
      let requestedPainted = false;
      try {
        await this.model.setColor(
          requested.localIds,
          this.createColor(requested.color),
        );
        requestedPainted = true;
        if (requestGeneration !== this.generation) {
          await this.rollbackSupersededPaint(requested, previous);
          return { accepted: false, mode: 'NATIVE_COLOR' };
        }
        if (previous) {
          const requestedIds = new Set(requested.localIds);
          await this.restoreBaseColors(
            previous.localIds.filter((localId) => !requestedIds.has(localId)),
          );
        }
        if (requestGeneration !== this.generation) {
          await this.rollbackSupersededPaint(requested, previous);
          return { accepted: false, mode: 'NATIVE_COLOR' };
        }
        await this.fragments.update(true);
        this.stableSelection = requested;
        return { accepted: true, mode: 'NATIVE_COLOR' };
      } catch (error) {
        if (requestedPainted) {
          try {
            await this.restoreBaseColors(requested.localIds);
            if (previous) {
              await this.model.setColor(
                previous.localIds,
                this.createColor(previous.color),
              );
            }
            await this.fragments.update(true);
          } catch {
            // Preserve the original failure; a later user action can retry.
          }
        }
        throw error;
      }
    });
    this.queue = operation;
    return operation;
  }

  async rollbackSupersededPaint(requested, previous) {
    try {
      await this.restoreBaseColors(requested.localIds);
      if (previous) {
        await this.model.setColor(
          previous.localIds,
          this.createColor(previous.color),
        );
      }
    } catch {
      // The queued latest operation owns the next visible fragments update.
    }
  }

  async restoreBaseColors(localIds) {
    const idsByColor = new Map();
    for (const localId of normalizedLocalIds(localIds)) {
      const color = this.resolveBaseColor(localId);
      let ids = idsByColor.get(color);
      if (!ids) {
        ids = [];
        idsByColor.set(color, ids);
      }
      ids.push(localId);
    }
    await Promise.all(
      [...idsByColor].map(([color, ids]) =>
        this.model.setColor(ids, this.createColor(color))),
    );
  }

  clear() {
    const requestGeneration = ++this.generation;
    const operation = this.queue.catch(() => {}).then(async () => {
      if (requestGeneration !== this.generation || !this.stableSelection) {
        return false;
      }
      const previous = this.stableSelection;
      await this.restoreBaseColors(previous.localIds);
      if (requestGeneration !== this.generation) return false;
      await this.fragments.update(true);
      this.stableSelection = null;
      return true;
    });
    this.queue = operation;
    return operation;
  }
}
