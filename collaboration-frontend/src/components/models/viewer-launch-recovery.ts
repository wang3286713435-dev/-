import type { ViewerLaunch } from '@zhuoyu/platform-contracts';

type RecoverableViewerLaunch = Omit<ViewerLaunch, 'allowedActions'> & {
  allowedActions: readonly string[];
};

const REFRESHABLE_LAUNCH_ERRORS = new Set([
  'BIM_LW_VIEWER_LAUNCH_INVALID'
]);

export async function exchangeViewerLaunchWithSingleRecovery<T>(options: {
  initialLaunch: RecoverableViewerLaunch | null;
  issueLaunch: () => Promise<RecoverableViewerLaunch>;
  exchange: (launch: RecoverableViewerLaunch) => Promise<T>;
}): Promise<{ launch: RecoverableViewerLaunch; value: T }> {
  const firstLaunch = options.initialLaunch ?? await options.issueLaunch();
  try {
    return {
      launch: firstLaunch,
      value: await options.exchange(firstLaunch)
    };
  } catch (error) {
    if (!isRefreshableLaunchError(error)) throw error;

    const replacement = await options.issueLaunch();
    if (replacement.launchCode === firstLaunch.launchCode) {
      throw new Error('Viewer 启动码刷新失败');
    }
    return {
      launch: replacement,
      value: await options.exchange(replacement)
    };
  }
}

function isRefreshableLaunchError(error: unknown): boolean {
  if (!error || typeof error !== 'object') return false;
  const code = (error as { code?: unknown }).code;
  return typeof code === 'string' && REFRESHABLE_LAUNCH_ERRORS.has(code);
}
