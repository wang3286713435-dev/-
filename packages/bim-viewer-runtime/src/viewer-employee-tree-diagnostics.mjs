const treeReadFailure = /^(COMPONENT_INDEX|RELATIONS)_(TIMEOUT|BODY_STREAM_INTERRUPTED|FETCH_FAILED|HTTP_[1-5]\d{2}|HTTP_FAILED|PARSE_FAILED|SIZE_INVALID|BUDGET_EXCEEDED|STREAM_UNAVAILABLE|STREAM_INVALID|UNAVAILABLE|CHECKSUM_INVALID|CHECKSUM_MISMATCH)$/;

/** The employee iframe keeps only the current read's allowlisted failure codes. */
export function createEmployeeTreeDiagnostics(dataset) {
  let active;
  const reset = () => {
    active?.signal.removeEventListener('abort', reset);
    active = null;
    delete dataset.employeeTreeDiagnostics;
  };
  reset();

  return {
    reset,
    begin(request, signal) {
      reset();
      if (signal.aborted || request.surface !== 'collaboration' || request.federation || request.modelSources
        || !request.allowedActions.includes('VIEW_COMPONENT_LIST')) return null;

      const attempt = { signal };
      active = attempt;
      signal.addEventListener('abort', reset, { once: true });
      return (errors) => {
        if (active !== attempt || signal.aborted) return;
        const bySlot = new Map();
        for (const error of errors ?? []) {
          const parsed = typeof error === 'string' ? treeReadFailure.exec(error) : null;
          if (!parsed || bySlot.has(parsed[1])) continue;
          const [, slot, code] = parsed;
          bySlot.set(slot, { slot, category: code.startsWith('HTTP_') ? 'HTTP_ERROR' : code });
        }
        if (bySlot.size) dataset.employeeTreeDiagnostics = JSON.stringify([...bySlot.values()]);
        else reset();
      };
    },
  };
}
