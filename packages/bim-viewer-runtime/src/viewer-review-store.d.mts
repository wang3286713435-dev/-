import type {ReviewStore} from './viewer-review-contract.mjs';
/** Concrete Collab transport; the host retains its project session. */
export function createViewerReviewStore(options:{baseUrl?:string;projectId:string;fetchImpl?:typeof fetch;headers?:()=>Record<string,string>}):ReviewStore;
