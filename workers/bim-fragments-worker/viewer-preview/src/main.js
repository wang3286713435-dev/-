import { mountViewer } from '../../../../packages/bim-viewer-runtime/src/main.js';

try {
  const viewer = mountViewer({
    mode: 'sample', title: '鹏投泰润学府 · 02地块 B1机电', workerPath: '/fragments-worker.mjs',
    // Independently crosschecked against the exact IFC profile/extrusions and
    // the pinned converter's SI vertex conversion. Only these fragment bytes.
    geometryUnit: { evidence:'CONVERTER_GEOMETRY_FRAME',symbol:'m',metersPerUnit:1,
      fragmentSha256:'0108d7dd4095eee04d4113485fd5c159069813be9702d38c921df64b8d1774cc' },
    sampleSidecars: {
      classification: { path: '/assets/engineering-classification-v2.json', sizeBytes: 5638526,
        checksum: '6f9bd7e20779f763c8cfbcdd7215390a294473e44af12ec1c53bcc8ba6d9b05b' },
      material: { path: '/assets/model-appearance.json', sizeBytes: 89547,
        checksum: '8967c72734f6e54ccfdda70a25040739a70667a78b879e7878fba66f00a5da1b' },
    },
  });
  if (import.meta.hot) import.meta.hot.dispose(() => void viewer.dispose());
} catch (error) {
  const app = document.querySelector('#app');
  app.replaceChildren();
  const message = document.createElement('p');
  message.textContent = '当前浏览器无法启动三维视图，请使用支持 WebGL 的浏览器重新打开。';
  message.style.cssText = 'padding:24px;line-height:1.8;color:#a22018';
  app.append(message);
  document.documentElement.dataset.viewerReady = 'false';
}
