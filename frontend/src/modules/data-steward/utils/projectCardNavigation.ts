export type ProjectCardNavigationIntent = 'FILES' | 'DETAIL';

export function projectCardNavigationTarget(
  projectId: number,
  intent: ProjectCardNavigationIntent
) {
  if (!Number.isInteger(projectId) || projectId <= 0) {
    throw new Error('项目编号无效');
  }
  return {
    name: 'data-steward-asset-detail',
    params: { projectId },
    query: { tab: intent === 'FILES' ? 'files' : 'dashboard' }
  } as const;
}
