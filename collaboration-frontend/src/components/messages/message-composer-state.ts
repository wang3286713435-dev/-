import type {
  CollaborationMessageMention,
  SendCollaborationMessageRequest
} from '@/types/messages';

export const MAX_COLLABORATION_MESSAGE_LENGTH = 4_000;

export type SendMessagePayload = Omit<
  SendCollaborationMessageRequest,
  'clientMessageKey'
>;

export function reconcileMentionTokens(
  content: string,
  selectedMentions: CollaborationMessageMention[]
): CollaborationMessageMention[] {
  const occurrenceCount = new Map<string, number>();
  const consumedCount = new Map<string, number>();
  const seenMemberIds = new Set<string>();
  const reconciled: CollaborationMessageMention[] = [];

  for (const mention of selectedMentions) {
    if (seenMemberIds.has(mention.memberId)) continue;
    seenMemberIds.add(mention.memberId);
    const displayName = mention.displayName.trim();
    if (!displayName) continue;
    let available = occurrenceCount.get(displayName);
    if (available === undefined) {
      available = findMentionOccurrences(content, displayName).length;
      occurrenceCount.set(displayName, available);
    }
    const consumed = consumedCount.get(displayName) ?? 0;
    if (consumed >= available) continue;
    consumedCount.set(displayName, consumed + 1);
    reconciled.push(mention);
  }
  return reconciled;
}

export function removeMentionToken(
  content: string,
  selectedMentions: CollaborationMessageMention[],
  memberId: string
): { content: string; selectedMentions: CollaborationMessageMention[] } {
  const uniqueMentions = [...new Map(
    selectedMentions.map((mention) => [mention.memberId, mention])
  ).values()];
  const targetIndex = uniqueMentions.findIndex(
    (mention) => mention.memberId === memberId
  );
  if (targetIndex < 0) {
    return {
      content,
      selectedMentions: reconcileMentionTokens(content, uniqueMentions)
    };
  }

  const target = uniqueMentions[targetIndex];
  const sameNameIndex = uniqueMentions
    .slice(0, targetIndex)
    .filter((mention) => mention.displayName === target.displayName)
    .length;
  const occurrence = findMentionOccurrences(content, target.displayName)[sameNameIndex];
  let nextContent = content;
  if (occurrence) {
    let end = occurrence.end;
    if (/\s/u.test(content.slice(end, end + 1))) end += 1;
    nextContent = `${content.slice(0, occurrence.start)}${content.slice(end)}`;
  }
  const remaining = uniqueMentions.filter((mention) => mention.memberId !== memberId);
  return {
    content: nextContent,
    selectedMentions: reconcileMentionTokens(nextContent, remaining)
  };
}

export function buildSendMessagePayload(input: {
  content: string;
  selectedMentions: CollaborationMessageMention[];
}): SendMessagePayload {
  const content = input.content.trim();
  if (!content) throw new Error('请输入消息内容');
  if (Array.from(content).length > MAX_COLLABORATION_MESSAGE_LENGTH) {
    throw new Error(`消息不能超过 ${MAX_COLLABORATION_MESSAGE_LENGTH} 个字符`);
  }
  const mentionedMemberIds = reconcileMentionTokens(
    content,
    input.selectedMentions
  ).map((mention) => mention.memberId);
  return {
    type: 'TEXT',
    text: content,
    mentionedMemberIds
  };
}

type MentionOccurrence = { start: number; end: number };

function findMentionOccurrences(
  content: string,
  displayName: string
): MentionOccurrence[] {
  const token = `@${displayName}`;
  const occurrences: MentionOccurrence[] = [];
  let fromIndex = 0;
  while (fromIndex < content.length) {
    const start = content.indexOf(token, fromIndex);
    if (start < 0) break;
    const end = start + token.length;
    const nextCharacter = content.slice(end, end + 1);
    if (!nextCharacter || !/[\p{L}\p{N}_]/u.test(nextCharacter)) {
      occurrences.push({ start, end });
    }
    fromIndex = end;
  }
  return occurrences;
}

export function buildSendMessageRequest(input: {
  content: string;
  selectedMentions: CollaborationMessageMention[];
  clientMessageKey: string;
}): SendCollaborationMessageRequest {
  const payload = buildSendMessagePayload(input);
  const clientMessageKey = input.clientMessageKey.trim();
  if (!/^[A-Za-z0-9_-]{8,160}$/.test(clientMessageKey)) {
    throw new Error('消息请求标识无效');
  }
  return {
    clientMessageKey,
    ...payload
  };
}
