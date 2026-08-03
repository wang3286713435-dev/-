export interface FilePreviewSessionValue<TPreview, TTicket> {
  preview: TPreview;
  ticket: TTicket;
  objectUrl: string;
}

interface FilePreviewSessionEntry<TPreview, TTicket> extends FilePreviewSessionValue<TPreview, TTicket> {
  identity: string;
  expiresAt: number;
}

export function previewSourceIdentity(
  fileId: number,
  checksum: string | null | undefined,
  sizeBytes: number | null | undefined,
  updatedAt: string | null | undefined
) {
  return [fileId, checksum || 'checksum-pending', Number(sizeBytes || 0), updatedAt || 'updated-at-pending'].join(':');
}

export class FilePreviewSessionCache<TPreview, TTicket> {
  private readonly entries = new Map<number, FilePreviewSessionEntry<TPreview, TTicket>>();

  constructor(
    private readonly maxEntries: number,
    private readonly disposeObjectUrl: (objectUrl: string) => void
  ) {
  }

  get(fileId: number, identity: string, now = Date.now()): FilePreviewSessionValue<TPreview, TTicket> | null {
    const entry = this.entries.get(fileId);
    if (!entry || entry.identity !== identity) return null;
    if (entry.expiresAt <= now) {
      this.delete(fileId);
      return null;
    }
    this.entries.delete(fileId);
    this.entries.set(fileId, entry);
    return {
      preview: entry.preview,
      ticket: entry.ticket,
      objectUrl: entry.objectUrl
    };
  }

  set(
    fileId: number,
    identity: string,
    preview: TPreview,
    ticket: TTicket,
    objectUrl: string,
    expiresAt: number
  ) {
    this.delete(fileId);
    this.entries.set(fileId, { identity, preview, ticket, objectUrl, expiresAt });
    while (this.entries.size > Math.max(1, this.maxEntries)) {
      const oldestFileId = this.entries.keys().next().value as number | undefined;
      if (oldestFileId === undefined) break;
      this.delete(oldestFileId);
    }
  }

  clear() {
    for (const fileId of [...this.entries.keys()]) {
      this.delete(fileId);
    }
  }

  private delete(fileId: number) {
    const entry = this.entries.get(fileId);
    if (entry?.objectUrl) {
      this.disposeObjectUrl(entry.objectUrl);
    }
    this.entries.delete(fileId);
  }
}
