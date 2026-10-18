const SAFE_ARTIFACT_NAME = /^[a-z0-9][a-z0-9.-]*$/;

export function assertSafeArtifactPath(relativePath: string): void {
  if (
    !SAFE_ARTIFACT_NAME.test(relativePath)
    || relativePath.includes("..")
    || relativePath.includes("/")
    || relativePath.includes("\\")
    || relativePath.includes("://")
  ) {
    throw new Error(`unsafe artifact path: ${relativePath}`);
  }
}
