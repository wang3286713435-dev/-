import { execFileSync } from 'node:child_process';
import { writeFileSync } from 'node:fs';

const environment = { ...process.env,
  VITE_DATAHUB_BASE_URL: 'https://datahub.zhuoyusmart.top/',
  VITE_COLLABORATION_ORIGIN: 'https://collab.zhuoyusmart.top',
  VITE_ENABLE_BIM_LW_V2_VIEWER: 'true'
};
execFileSync('pnpm', ['build'], { env: environment, stdio: 'inherit' });
writeFileSync('dist/entry-build.json', JSON.stringify({ schemaVersion: 1,
  bimViewerEnabled: true, datahubRoot: environment.VITE_DATAHUB_BASE_URL,
  collaborationOrigin: environment.VITE_COLLABORATION_ORIGIN
}, null, 2) + '\n');
