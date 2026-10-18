export type FileDetailRequest = {
  id: number;
  projectId: number;
  fileId: string;
};

export class FileDetailRequestGate {
  private requestId = 0;

  begin(projectId: number, fileId: string): FileDetailRequest {
    return {
      id: ++this.requestId,
      projectId,
      fileId
    };
  }

  isCurrent(
    request: FileDetailRequest,
    currentProjectId: number,
    currentFileId: string | null | undefined
  ): boolean {
    return request.id === this.requestId
      && request.projectId === currentProjectId
      && request.fileId === currentFileId;
  }

  invalidate(): void {
    this.requestId += 1;
  }
}
