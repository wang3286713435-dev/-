import { createApp } from 'vue';

import App from './App.vue';
import { router } from './router';
import { INTRANET_ONLY_NOTICE, isBlockedByIntranetOnlyMode } from './lib/intranet-only';
import './styles/main.css';
import './styles/messages.css';
import './styles/team.css';

if (
  typeof window !== 'undefined'
  && isBlockedByIntranetOnlyMode(
    window.location.origin,
    import.meta.env.VITE_INTRANET_ONLY === 'true',
    window.location.pathname
  )
) {
  const root = document.querySelector('#app');
  if (root) {
    const panel = document.createElement('main');
    panel.setAttribute('role', 'alert');
    panel.style.cssText =
      'min-height:100dvh;display:flex;flex-direction:column;align-items:center;justify-content:center;padding:32px;text-align:center;background:#f5f5f7;color:#1d1d1f;';
    const heading = document.createElement('h1');
    heading.style.cssText = 'margin:0 0 10px;font-size:20px;';
    heading.textContent = '仅支持公司内网访问';
    const message = document.createElement('p');
    message.style.cssText = 'margin:0;color:#64748b;font-size:14px;';
    message.textContent = INTRANET_ONLY_NOTICE;
    panel.append(heading, message);
    root.replaceChildren(panel);
  }
} else {
  createApp(App).use(router).mount('#app');
}
