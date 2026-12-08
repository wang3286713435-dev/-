export const NUMERIC_BIM_ID = /^[1-9][0-9]{0,18}$/;

export async function matchesResolvedBimId(reference: string, resolved: string, kind: 'model' | 'revision') {
  if (typeof reference !== 'string' || typeof resolved !== 'string') return false;
  const opaque = kind === 'model' ? /^bmm_[a-f0-9]{64}$/ : /^bmr_[a-f0-9]{64}$/;
  if (reference === resolved) return NUMERIC_BIM_ID.test(reference) || opaque.test(reference);
  const [number, alias] = NUMERIC_BIM_ID.test(reference) ? [reference, resolved] : [resolved, reference];
  if (!NUMERIC_BIM_ID.test(number) || !opaque.test(alias)) return false;

  // Match UnifiedFileOpaqueCodec's two stable digest namespaces; the digest
  // itself is an identifier, not a credential or authority to access a resource.
  const prefix = kind === 'model' ? 'bmm_' : 'bmr_';
  const bytes = new TextEncoder().encode(`${kind}:${number}`);
  const digest = await globalThis.crypto.subtle.digest('SHA-256', bytes);
  const hex = Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, '0')).join('');
  return alias === prefix + hex;
}
