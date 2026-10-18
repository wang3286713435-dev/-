export type ProjectSidebarMode = 'STATIC' | 'OFF_CANVAS';

export function projectSidebarMode(projectId: number | null): ProjectSidebarMode {
  return projectId && projectId > 0 ? 'OFF_CANVAS' : 'STATIC';
}
