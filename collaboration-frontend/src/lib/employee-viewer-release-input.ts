import type { EmployeeViewerRelease } from './employee-viewer-release';
import { connectViewerFrame } from './employee-viewer-channel.mjs';

// The matching receiver was sealed before this local sender was bound. Never
// choose a capability channel or executable via a runtime URL.
export const employeeViewerReleaseInput: EmployeeViewerRelease = Object.freeze({
  buildId: 'viewer-0.4.0-d54dde42b949209d',
  frameUrl: 'https://viewer.zhuoyusmart.top/employee-viewer/viewer-0.4.0-d54dde42b949209d/bim-viewer.html',
  receiverReceiptSha256: '742e154db3c094a19bc35ee2534b7413c8a66de896fa37efafa2d9515fc47087',
  receiverTreeSha256: '89b540b92c73c6a626b7d8fb1a4c862b293aa176c2116e89d466a186ca4887e3',
  channelSha256: '42e8761fe73ce98c5900c708c855d964c5ee331a0282c75550bc4e6e3cb8f462',
  connect: connectViewerFrame,
});
