import { reactive } from 'vue';
import { parseFileMaintenance, type FileMaintenanceAction, type FileMaintenanceCommand, type FileMaintenanceStatus } from '../api/fileMaintenance';

interface Port {
  authorized(): boolean;
  read(signal?: AbortSignal): Promise<FileMaintenanceStatus>;
  change(action: FileMaintenanceAction, command: FileMaintenanceCommand, signal?: AbortSignal): Promise<FileMaintenanceStatus>;
  confirm(action: FileMaintenanceAction): Promise<boolean>;
}
export const maintenanceModeLabel = { OPEN: '正常运行', DRAINING: '正在暂停，等待已有工作结束', QUIESCENT: '已暂停', RECOVERY_REQUIRED: '需要维护人员核查' };
export function maintenanceActionAllowed(status: FileMaintenanceStatus | null, action: FileMaintenanceAction) {
  return action === 'drain' ? status?.work.mode === 'OPEN'
    : status?.work.mode === 'QUIESCENT' && status.work.activeWork === 0;
}
function failureMessage(error: unknown) {
  const e = error as { status?: number; response?: { status?: number }; apiCode?: string; name?: string } | null;
  const status = e?.response?.status ?? e?.status;
  if (status === 404) return '当前版本暂不支持文件维护控制，请联系维护人员。';
  if (status === 403) return '你没有文件维护控制权限，已重新检查状态。';
  if (status === 401 || e?.name === 'StaleSessionResponseError') return '登录状态已变化，请刷新页面后重新操作。';
  if (status === 409 || e?.apiCode === 'FILE_MAINTENANCE_CONTROL_CONFLICT') return '维护状态已变化，已刷新状态；请核对后重新操作。';
  return '未能确认操作结果，请刷新状态后再决定是否操作。平台不会自动重试。';
}
export function createFileMaintenancePanel(port: Port) {
  const state = reactive({ snapshot: null as FileMaintenanceStatus | null, busy: false, error: '' });
  let disposed = false;
  let controller: AbortController | null = null;
  const current = () => !disposed && port.authorized();
  function can(action: FileMaintenanceAction) { return current() && !state.busy && !state.error && maintenanceActionAllowed(state.snapshot, action); }
  async function read(signal: AbortSignal) {
    const snapshot = parseFileMaintenance(await port.read(signal));
    if (current()) state.snapshot = snapshot;
    return snapshot;
  }
  async function refresh() {
    if (!current() || state.busy) return;
    state.busy = true; state.error = ''; controller = new AbortController();
    try { await read(controller.signal); }
    catch (error) { if (current()) { state.snapshot = null; state.error = failureMessage(error); } }
    finally { state.busy = false; }
  }
  async function act(action: FileMaintenanceAction) {
    if (!can(action)) return;
    state.busy = true; state.error = ''; controller = new AbortController();
    try {
      if (!await port.confirm(action) || !current()) return;
      const fresh = await read(controller.signal);
      if (!current()) return;
      if (!maintenanceActionAllowed(fresh, action)) {
        state.error = '维护状态已变化，请核对最新状态后重新操作。'; return;
      }
      const result = await port.change(action, { runId: fresh.runId, buildSha256: fresh.buildSha256, expectedVersion: fresh.work.rowVersion }, controller.signal);
      if (current()) state.snapshot = parseFileMaintenance(result);
    } catch (error) {
      if (current()) {
        state.snapshot = null;
        state.error = failureMessage(error);
        try { await read(controller.signal); } catch { /* Keep the original failure; no mutation replay. */ }
      }
    } finally { state.busy = false; }
  }
  function dispose() { disposed = true; controller?.abort(); state.snapshot = null; }
  return { state, can, refresh, act, dispose };
}
