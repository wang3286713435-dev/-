import { ApiError } from '@/lib/api';

interface PreviewWaitOptions {
  isCurrent: () => boolean;
  onPending?: () => void;
  canRetry?: boolean;
  sleep?: (milliseconds: number) => Promise<void>;
}

/** The caller freezes the project/file/revision before supplying requestTicket. */
export async function waitForOfficePreview<T>(
  requestTicket: () => Promise<T>,
  options: PreviewWaitOptions
): Promise<T | null> {
  const sleep = options.sleep ?? ((ms) => new Promise((resolve) => setTimeout(resolve, ms)));
  const deadline = Date.now() + 120_000;
  for (let attempt = 0; attempt < 20; attempt += 1) {
    if (!options.isCurrent()) return null;
    try {
      const ticket = await requestTicket();
      return options.isCurrent() ? ticket : null;
    } catch (error) {
      if (!options.isCurrent()) return null;
      if (!(error instanceof ApiError)
        || error.code !== 'OFFICE_PREVIEW_PROCESSING'
        || error.status !== 202
        || options.canRetry === false) throw error;
      options.onPending?.();
      const delay = Math.min(2000 * (attempt + 1), 5000);
      if (attempt === 19 || Date.now() + delay >= deadline) {
        throw new ApiError('OFFICE_PREVIEW_PROCESSING',
          '预览仍在生成，请稍后重新打开。', error.traceId, undefined, 202);
      }
      await sleep(delay);
    }
  }
  return null;
}
