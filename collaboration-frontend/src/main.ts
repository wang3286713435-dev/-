import { createApp } from 'vue';

import App from './App.vue';
import { router } from './router';
import './styles/main.css';
import './styles/messages.css';
import './styles/team.css';

createApp(App).use(router).mount('#app');
