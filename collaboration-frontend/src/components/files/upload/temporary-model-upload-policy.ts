import type { TemporaryWorkspaceApi, TemporaryWorkspaceError } from '@/api/temporary-workspaces';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { TemporaryModelUploadGrant } from './file-upload-controller';

/** Presentation grant only. Folder actions and all server-side checks remain required. */
export class TemporaryModelUploadPolicy {
  loading = false;
  error: TemporaryWorkspaceError | null = null;
  private workspace: ActiveCollaborationWorkspace | null = null;
  private grant: TemporaryModelUploadGrant | null = null;
  private generation = 0;
  private disposed = false;

  constructor(private readonly api: Pick<TemporaryWorkspaceApi, 'read' | 'capabilities'>) {}

  grantFor(workspace: ActiveCollaborationWorkspace): TemporaryModelUploadGrant | null {
    return this.workspace === workspace && this.grant?.projectId === workspace.projectId ? this.grant : null;
  }

  async load(workspace: ActiveCollaborationWorkspace): Promise<TemporaryWorkspaceError | null> {
    if (this.disposed) return null;
    const generation = ++this.generation;
    const projectId = workspace.projectId;
    this.workspace = workspace;
    this.grant = null;
    this.error = null;
    this.loading = true;
    let responses: Awaited<ReturnType<TemporaryModelUploadPolicy['readCapabilities']>>;
    try {
      responses = await this.readCapabilities(projectId);
    } catch (cause) {
      if (generation !== this.generation || this.workspace !== workspace || workspace.projectId !== projectId) return null;
      this.loading = false;
      return this.error = { code: 'UNAVAILABLE', message: '模型上传能力暂时不可用，请稍后重试；普通文件仍可上传。', recoverable: true, cause };
    }
    if (generation !== this.generation || this.workspace !== workspace || workspace.projectId !== projectId) return null;
    const [project, capabilities] = responses;
    this.loading = false;
    if (!project.ok && project.error.code === 'AUTH_REQUIRED') return this.error = project.error;
    if (!capabilities.ok && capabilities.error.code === 'AUTH_REQUIRED') return this.error = capabilities.error;
    if (!project.ok) return this.error = project.error;
    if (!capabilities.ok) return this.error = capabilities.error;
    if (
      project.value.projectId !== workspace.projectId
      || project.value.projectType !== 'TEMPORARY'
      || project.value.readiness !== 'READY'
      || !['SUPER_ADMIN', 'EMPLOYEE'].includes(capabilities.value.identity)
    ) return this.error = { code: 'INVALID_RESPONSE', message: '当前项目未确认模型上传能力，请刷新后重试。', recoverable: true };
    this.grant = {
      projectId: workspace.projectId,
      modelUploadFormats: [...new Set(capabilities.value.modelUploadFormats.filter((format) => ['IFC', 'OBJ'].includes(format)))]
    };
    return null;
  }

  reset(): void {
    ++this.generation;
    this.workspace = null;
    this.grant = null;
    this.error = null;
    this.loading = false;
  }

  dispose(): void {
    this.disposed = true;
    this.reset();
  }

  private readCapabilities(projectId: number) {
    return Promise.all([this.api.read(projectId), this.api.capabilities()]);
  }
}
