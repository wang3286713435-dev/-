import { consumeLaunchFragment } from './fragment-secret';

export type ConsumedLaunch = {
  launchId: string | null;
  clearedUrl: string;
};

export function consumeLaunchIdFromHash(
  hash: string,
  pathname = '/launch',
  search = ''
): ConsumedLaunch {
  return consumeLaunchFragment({ pathname, search, hash });
}

export function normalizeProjectTargetPath(targetPath: string, projectId: number): string {
  const fallback = `/p/${projectId}/files`;
  if (!targetPath.startsWith('/') || targetPath.startsWith('//')) return fallback;
  try {
    const target = new URL(targetPath, 'https://collab.invalid');
    const projectPrefix = `/p/${projectId}/`;
    if (target.origin !== 'https://collab.invalid' || !target.pathname.startsWith(projectPrefix)) {
      return fallback;
    }
    if (target.pathname === `/p/${projectId}/overview` || target.pathname === `/p/${projectId}/bim`) {
      return fallback;
    }
    return `${target.pathname}${target.search}`;
  } catch {
    return fallback;
  }
}
