import {readAccessValidityMetadata} from '../../../../packages/bim-viewer-runtime/src/viewer-access-validity.mjs';
import { mountViewer } from '../../../../packages/bim-viewer-runtime/src/main.js';
import {createPublicViewerReviewBridge} from './review-bridge-host.mjs';

// The host selects a real project. Source/revision authority remains on Collab;
// neither the share credential nor a platform session enters the Viewer state.
const reviewProjectId='844';
const levelOrbitTrial=import.meta.env.VITE_VIEWER_LEVEL_ORBIT_TRIAL==='1';
const reviewStore=levelOrbitTrial?null:createPublicViewerReviewBridge({projectId:reviewProjectId});
try {
  const viewer = mountViewer({ mode: 'sample', sampleFederation: true,
    accessValidity: readAccessValidityMetadata(document),
    title: document.title.trim() || '多专业模型叠图', workerPath: new URL('./fragments-worker.mjs', window.location.href).pathname,
    enableLevelOrbit: true,
    review:reviewStore?{projectId:reviewProjectId,store:reviewStore,account:reviewStore.account}:undefined });
  window.addEventListener('pagehide',event=>{if(!event.persisted)reviewStore?.dispose();},{once:true});
  if (import.meta.hot) import.meta.hot.dispose(() => {reviewStore?.dispose();void viewer.dispose();});
} catch (error) {
  reviewStore?.dispose();
  const app = document.querySelector('#app');
  const message = document.createElement('p');
  message.textContent = '当前浏览器无法启动三维视图，请使用支持 WebGL 的浏览器重新打开。';
  message.style.cssText = 'padding:24px;line-height:1.8;color:#a22018';
  app.replaceChildren(message);
  document.documentElement.dataset.viewerReady = 'false';
}
