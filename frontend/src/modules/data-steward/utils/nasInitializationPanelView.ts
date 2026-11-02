import type { createNasInitializationPanel } from './nasInitializationPanel';
import { nasPreflightReason } from './nasInitializationPresentation';

type PanelState = Pick<ReturnType<typeof createNasInitializationPanel>['state'], 'selectedHandle' | 'preflight' | 'run'>;

export function nasInitializationPanelReason(state: PanelState): string {
  const { preflight, run } = state;
  if (!preflight?.reasonCode) return '';
  // applyRun ties a successful creation to this candidate's currentRun; a run alone is not proof.
  const currentRun = preflight.currentRun;
  const confirmedRun = run && currentRun && preflight.candidateHandle === state.selectedHandle
    && run.runHandle === currentRun.runHandle && run.projectHandle === currentRun.projectHandle
    && (!preflight.projectHandle || preflight.projectHandle === run.projectHandle);
  if (preflight.reasonCode === 'NAS_PROJECT_CREATION_REQUIRED' && confirmedRun) {
    return preflight.disposition === 'NEW_PROJECT'
      ? '项目已创建并关联平台，文件接入进度见下方。' : '项目已关联平台，文件接入进度见下方。';
  }
  return nasPreflightReason(preflight.reasonCode);
}
