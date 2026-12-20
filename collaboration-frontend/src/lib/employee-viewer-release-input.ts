import type { EmployeeViewerRelease } from './employee-viewer-release';
import { connectViewerFrame } from './employee-viewer-channel.mjs';

// The matching receiver was sealed before this local sender was bound. Never
// choose a capability channel or executable via a runtime URL.
export const employeeViewerReleaseInput: EmployeeViewerRelease = Object.freeze({
  buildId: 'viewer-0.4.0-20ac7aea8c8d9dcc',
  frameUrl: 'https://viewer.zhuoyusmart.top/employee-viewer/viewer-0.4.0-20ac7aea8c8d9dcc/bim-viewer.html',
  receiverReceiptSha256: '5d43c7f76fddafb9a927fe18b469c38fe9cb51a8711b2647148eb3214f9d36a0',
  receiverTreeSha256: '9a1dd49d4dc61b3aaead3239a9f4ef2e9a6c119e2c6e411d65596e7e80a70291',
  channelSha256: '42e8761fe73ce98c5900c708c855d964c5ee331a0282c75550bc4e6e3cb8f462',
  connect: connectViewerFrame,
});
