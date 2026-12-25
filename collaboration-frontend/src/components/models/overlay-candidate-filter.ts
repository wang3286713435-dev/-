import type { OverlayCandidateItem } from '@/api/project-overlays';

export type OverlayCandidateStatusFilter = 'ALL' | 'READY' | 'NEEDS_LIGHTWEIGHT';

function isOrderedSubsequence(needle: string, haystack: string): boolean {
  if (!needle) return true;
  let i = 0;
  for (let j = 0; j < haystack.length && i < needle.length; j += 1) {
    if (haystack[j] === needle[i]) i += 1;
  }
  return i === needle.length;
}

function tokenMatchesField(token: string, field: string): boolean {
  if (!field) return false;
  if (field.includes(token)) return true;
  // Allow compact fuzzy match for >= 2 chars (e.g. "s6" matches "_s(6)", "b2mep" matches "b2-mep").
  if (token.length >= 2) {
    const compactField = field.replace(/[\s_\-()（）[\]【】.·/]+/g, '');
    const compactToken = token.replace(/[\s_\-()（）[\]【】.·/]+/g, '');
    if (compactToken && (compactField.includes(compactToken) || isOrderedSubsequence(compactToken, compactField))) {
      return true;
    }
  }
  return false;
}

export function matchesOverlayCandidate(
  candidate: OverlayCandidateItem,
  rawQuery: string,
  disciplineFilter: string,
  statusFilter: OverlayCandidateStatusFilter
): boolean {
  if (statusFilter === 'READY' && candidate.lightweightState !== 'READY') {
    return false;
  }
  if (statusFilter === 'NEEDS_LIGHTWEIGHT' && candidate.lightweightState === 'READY') {
    return false;
  }

  const normalizedDiscipline = (candidate.disciplineCode ?? '').trim().toUpperCase();
  if (disciplineFilter === '__UNCLASSIFIED__') {
    if (normalizedDiscipline && normalizedDiscipline !== 'RESUMABLE_UPLOAD') {
      return false;
    }
  } else if (disciplineFilter) {
    if (normalizedDiscipline !== disciplineFilter.toUpperCase()) {
      return false;
    }
  }

  const trimmed = rawQuery.trim().toLowerCase();
  if (!trimmed) {
    return true;
  }
  const tokens = trimmed.split(/\s+/).filter(Boolean);
  const fields = [
    candidate.name.toLowerCase(),
    (candidate.disciplineName ?? '').toLowerCase(),
    normalizedDiscipline.toLowerCase(),
    (candidate.storeyLabel ?? '').toLowerCase(),
    (candidate.directoryPath ?? '').toLowerCase()
  ];
  return tokens.every((token) => fields.some((field) => tokenMatchesField(token, field)));
}

export function formatCandidateSize(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '';
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

export function formatCandidateFullTooltip(candidate: OverlayCandidateItem): string {
  const lines = [candidate.name];
  const meta: string[] = [];
  if (candidate.disciplineName) meta.push(`专业：${candidate.disciplineName}`);
  if (candidate.storeyLabel) meta.push(`楼层：${candidate.storeyLabel}`);
  if (candidate.versionLabel) meta.push(`版本：${candidate.versionLabel}`);
  const size = formatCandidateSize(candidate.sizeBytes);
  if (size) meta.push(`大小：${size}`);
  if (candidate.directoryPath) meta.push(`目录：${candidate.directoryPath}`);
  if (meta.length) {
    lines.push(meta.join(' · '));
  }
  return lines.join('\n');
}
