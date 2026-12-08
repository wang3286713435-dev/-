import type { BimLwV2ViewerArtifact } from '@/types/assets';

// These slots must come from the same validated catalog. An absent manifest or
// attenuated property grant keeps the normal sidecar path.
export function propertyRecordProofFields(artifactSetDigest: string, fragment: BimLwV2ViewerArtifact,
  properties: BimLwV2ViewerArtifact | undefined, manifest: BimLwV2ViewerArtifact | undefined) {
  if (!properties || !manifest) return {};
  return { propertyRecordProof: Object.freeze({ manifest: manifest.artifactHandle,
    manifestSizeBytes: manifest.sizeBytes, manifestSha256: manifest.checksum,
    fragmentSha256: fragment.checksum, propertiesSha256: properties.checksum, artifactSetDigest }) };
}
