/** Actual server display metadata only; never an identity or project capability. */
export type ViewerReviewProfile=Readonly<{displayName:string|null;username:string|null}>;
export function validateViewerReviewProfile(value:unknown):ViewerReviewProfile;
