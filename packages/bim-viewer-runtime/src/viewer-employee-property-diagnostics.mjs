const downloadFailures = new Map([
  ['INSPECTION_READ_TIMEOUT', 'READ_TIMEOUT'],
  ['INSPECTION_SIZE_INVALID', 'SIZE_INVALID'],
  ['INSPECTION_SIZE_MISMATCH', 'SIZE_MISMATCH'],
  ['INSPECTION_FETCH_FAILED', 'HTTP_ERROR'],
  ['INSPECTION_STREAM_UNAVAILABLE', 'STREAM_UNAVAILABLE'],
  ['INSPECTION_BODY_STREAM_INTERRUPTED', 'BODY_STREAM_INTERRUPTED'],
]);
const workerFailures = new Map([
  ['PROPERTIES_TIMEOUT', 'TIMEOUT'],
  ['PROPERTIES_PARSE_FAILED', 'PARSE_FAILED'],
  ['PROPERTIES_SCHEMA_INVALID', 'SCHEMA_INVALID'],
  ['PROPERTIES_SIZE_MISMATCH', 'SIZE_MISMATCH'],
]);

class EmployeePropertyFailure extends Error {
  constructor(stage, category) {
    super('EMPLOYEE_PROPERTY_READ_FAILED');
    this.diagnostic = Object.freeze({ stage, category });
  }
}

export function employeePropertyFailure(stage, error) {
  if (error?.name === 'AbortError') return error;
  if (stage === 'DOWNLOAD') {
    return new EmployeePropertyFailure(stage, downloadFailures.get(error?.message) ?? 'FETCH_FAILED');
  }
  const workerStage = stage === 'WORKER_INITIALIZE' ? stage : 'WORKER_QUERY';
  return new EmployeePropertyFailure(workerStage, workerFailures.get(error?.code) ?? 'WORKER_FAILED');
}

/** Store only the active employee inspection's fixed failure stage and category. */
export function createEmployeePropertyDiagnostics(dataset) {
  let active;
  const reset = () => {
    active?.signal.removeEventListener('abort', reset);
    active = null;
    delete dataset.employeePropertyDiagnostics;
  };
  reset();

  return {
    reset,
    begin(request, signal) {
      reset();
      if (signal.aborted || request.surface !== 'collaboration' || request.federation || request.modelSources
        || !request.allowedActions.includes('VIEW_COMPONENT_PROPERTIES')) return null;

      const attempt = { signal };
      active = attempt;
      signal.addEventListener('abort', reset, { once: true });
      return (error) => {
        if (active !== attempt || signal.aborted) return;
        if (error?.name === 'AbortError') { reset(); return; }
        const failure = error instanceof EmployeePropertyFailure ? error : employeePropertyFailure('WORKER_QUERY', error);
        dataset.employeePropertyDiagnostics = JSON.stringify(failure.diagnostic);
      };
    },
  };
}
