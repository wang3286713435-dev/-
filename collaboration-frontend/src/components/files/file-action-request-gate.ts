export type FileActionRequest = {
  id: number;
  projectId: number;
  actionKey: string;
};

export class FileActionRequestGate {
  private requestId = 0;

  begin(projectId: number, actionKey: string): FileActionRequest {
    return {
      id: ++this.requestId,
      projectId,
      actionKey
    };
  }

  isCurrent(
    request: FileActionRequest,
    currentProjectId: number,
    currentActionKey: string | null
  ): boolean {
    return request.id === this.requestId
      && request.projectId === currentProjectId
      && request.actionKey === currentActionKey;
  }

  invalidate(): void {
    this.requestId += 1;
  }
}
