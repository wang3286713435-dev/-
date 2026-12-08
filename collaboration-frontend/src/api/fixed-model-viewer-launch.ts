import { BIM_LW_VIEWER_ACTIONS, type ViewerLaunch } from '@zhuoyu/platform-contracts';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import { ApiError } from '@/lib/api';
import { matchesResolvedBimId, NUMERIC_BIM_ID } from './bim-lw-viewer-reference';
import { createBimLwV2ViewerLaunch } from './models';

const actions = new Set<string>(BIM_LW_VIEWER_ACTIONS);
const modelReference = /^(?:[1-9][0-9]{0,18}|bmm_[a-f0-9]{64})$/;
const revisionReference = /^(?:[1-9][0-9]{0,18}|bmr_[a-f0-9]{64})$/;
const changed = () => new ApiError('BIM_LW_SOURCE_CHANGED', '模型版本或权限已变化，请返回目录重新选择。', '', undefined, 409);

function sameReference(expected: string, returned: string, kind: 'model' | 'revision') {
  const pattern = kind === 'model' ? modelReference : revisionReference;
  if (typeof returned !== 'string' || !pattern.test(returned)) return false;
  if (expected === returned) return true;
  return NUMERIC_BIM_ID.test(returned)
    ? matchesResolvedBimId(expected, returned, kind)
    : matchesResolvedBimId(returned, expected, kind);
}

export async function requestFixedModelViewerLaunch(
  workspace: ActiveCollaborationWorkspace,
  modelId: unknown,
  revisionId: unknown,
  issue: typeof createBimLwV2ViewerLaunch = createBimLwV2ViewerLaunch,
): Promise<ViewerLaunch> {
  const projectId = String(workspace.projectId);
  const hasWorkspace = () => Date.parse(workspace.expiresAt) > Date.now();
  if (!hasWorkspace() || !NUMERIC_BIM_ID.test(projectId)
    || typeof modelId !== 'string' || !modelReference.test(modelId)
    || typeof revisionId !== 'string' || !revisionReference.test(revisionId)) throw changed();

  const launch = await issue(workspace, modelId, revisionId);
  if (launch?.projectId !== projectId || typeof launch.launchCode !== 'string' || !launch.launchCode
    || typeof launch.artifactSetDigest !== 'string' || !/^[a-f0-9]{64}$/.test(launch.artifactSetDigest)
    || !Array.isArray(launch.allowedActions) || launch.allowedActions.some(action => !actions.has(action))
    || new Set(launch.allowedActions).size !== launch.allowedActions.length
    || !await sameReference(modelId, launch.modelId, 'model')
    || !await sameReference(revisionId, launch.revisionId, 'revision')
    || !hasWorkspace() || !(Date.parse(launch.expiresAt) > Date.now())) throw changed();

  const fromLaunch = new Set<string>(launch.allowedActions);
  // Only the dedicated employee launch grants Viewer capabilities.
  const allowedActions = BIM_LW_VIEWER_ACTIONS.filter(action => fromLaunch.has(action));
  if (!allowedActions.includes('VIEW_MODEL')) throw changed();
  return { ...launch, modelId, revisionId, allowedActions };
}
