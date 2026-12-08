export type FileReadAction = 'PREVIEW' | 'DOWNLOAD';

export type FileReadActionHandlers<PreviewResult, DownloadResult> = {
  preview: () => Promise<PreviewResult>;
  download: () => Promise<DownloadResult>;
};

export type FileReadActionResult<PreviewResult, DownloadResult> =
  | { action: 'PREVIEW'; value: PreviewResult }
  | { action: 'DOWNLOAD'; value: DownloadResult };

export async function dispatchFileReadAction<PreviewResult, DownloadResult>(
  action: FileReadAction,
  handlers: FileReadActionHandlers<PreviewResult, DownloadResult>
): Promise<FileReadActionResult<PreviewResult, DownloadResult>> {
  if (action === 'PREVIEW') {
    return { action, value: await handlers.preview() };
  }
  return { action, value: await handlers.download() };
}
