import {VIEWER_REVIEW_BRIDGE_PROTOCOL} from '../../../../packages/bim-viewer-runtime/src/viewer-review-bridge.mjs';

/** Keep already-open strict three-field hosts working; the enriched state must be last. */
export function postViewerReviewAccountStatus(port,state){
 if(!port)return;
 const legacy={status:state.status,projectId:state.projectId,projectAccess:state.projectAccess};
 port.postMessage({protocol:VIEWER_REVIEW_BRIDGE_PROTOCOL,type:'account-status',state:legacy});
 if(Object.hasOwn(state,'profile'))port.postMessage({protocol:VIEWER_REVIEW_BRIDGE_PROTOCOL,type:'account-status',state:{...legacy,profile:state.profile}});
}
