import { z } from 'zod';
import { collaborationRequest } from './client';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const DisciplineOptionSchema = z.object({
  code: z.string().min(1),
  name: z.string().min(1),
  scope: z.string(),
  sortOrder: z.number().int()
});

const FileClassificationItemSchema = z.object({
  fileId: z.string().min(1),
  disciplineCode: z.string().nullable(),
  disciplineName: z.string().nullable(),
  storeyLabel: z.string().nullable()
});

const DirectoryClassificationItemSchema = z.object({
  directoryId: z.string().min(1),
  defaultDisciplineCode: z.string().nullable(),
  defaultDisciplineName: z.string().nullable()
});

const ClassificationSnapshotSchema = z.object({
  files: z.array(FileClassificationItemSchema),
  directories: z.array(DirectoryClassificationItemSchema)
});

export type DisciplineOption = z.infer<typeof DisciplineOptionSchema>;
export type FileClassificationItem = z.infer<typeof FileClassificationItemSchema>;
export type DirectoryClassificationItem = z.infer<typeof DirectoryClassificationItemSchema>;

export const DISCIPLINE_TONE_MAP: Record<string, string> = {
  ARCHITECTURE: 'indigo',
  STRUCTURE: 'blue',
  PLUMBING: 'teal',
  HVAC: 'cyan',
  ELECTRICAL: 'amber',
  FIRE_PROTECTION: 'red',
  INTELLIGENT: 'purple',
  GENERAL: 'emerald',
  OTHER: 'slate'
};

export async function readProjectDisciplines(
  workspace: Pick<ActiveCollaborationWorkspace, 'projectId'>,
  signal?: AbortSignal
): Promise<DisciplineOption[]> {
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${workspace.projectId}/files-v2/disciplines`,
    { method: 'GET', signal }
  );
  const parsed = z.array(DisciplineOptionSchema).safeParse(raw);
  return parsed.success ? parsed.data : [];
}

export async function readFileClassifications(
  workspace: Pick<ActiveCollaborationWorkspace, 'projectId'>,
  fileIds: string[],
  directoryIds: string[] = [],
  signal?: AbortSignal
): Promise<{
  files: Map<string, FileClassificationItem>;
  directories: Map<string, DirectoryClassificationItem>;
}> {
  if (!fileIds.length && !directoryIds.length) {
    return { files: new Map(), directories: new Map() };
  }
  const params = new URLSearchParams();
  if (fileIds.length) params.set('fileIds', fileIds.slice(0, 200).join(','));
  if (directoryIds.length) params.set('directoryIds', directoryIds.slice(0, 200).join(','));
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${workspace.projectId}/files-v2/classifications?${params}`,
    { method: 'GET', signal }
  );
  const parsed = ClassificationSnapshotSchema.safeParse(raw);
  const files = new Map<string, FileClassificationItem>();
  const directories = new Map<string, DirectoryClassificationItem>();
  if (parsed.success) {
    for (const f of parsed.data.files) files.set(f.fileId, f);
    for (const d of parsed.data.directories) directories.set(d.directoryId, d);
  }
  return { files, directories };
}

export async function updateFileClassification(
  workspace: Pick<ActiveCollaborationWorkspace, 'projectId'>,
  fileId: string,
  payload: { disciplineCode: string | null; storeyLabel?: string | null }
): Promise<FileClassificationItem> {
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${workspace.projectId}/files-v2/files/${encodeURIComponent(fileId)}/classification`,
    { method: 'PATCH', body: payload }
  );
  return FileClassificationItemSchema.parse(raw);
}

export async function batchUpdateFileClassification(
  workspace: Pick<ActiveCollaborationWorkspace, 'projectId'>,
  payload: {
    fileIds: string[];
    disciplineCode: string | null;
    storeyLabel?: string | null;
    updateStorey?: boolean;
  }
): Promise<{ updatedCount: number; disciplineCode: string | null; disciplineName: string | null }> {
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${workspace.projectId}/files-v2/files:batch-classification`,
    { method: 'POST', body: payload }
  );
  return z.object({
    updatedCount: z.number().int(),
    disciplineCode: z.string().nullable(),
    disciplineName: z.string().nullable()
  }).parse(raw);
}

export async function createPresetDisciplineDirectories(
  workspace: Pick<ActiveCollaborationWorkspace, 'projectId'>,
  parentDirectoryId: string | null,
  disciplineCodes?: string[]
): Promise<{ createdDirectoryNames: string[]; existingDirectoryNames: string[] }> {
  const raw = await collaborationRequest<unknown>(
    `/api/collaboration/projects/${workspace.projectId}/files-v2/directories:preset-disciplines`,
    {
      method: 'POST',
      body: { parentDirectoryId: parentDirectoryId || null, disciplineCodes: disciplineCodes ?? null }
    }
  );
  return z.object({
    createdDirectoryNames: z.array(z.string()),
    existingDirectoryNames: z.array(z.string())
  }).parse(raw);
}
