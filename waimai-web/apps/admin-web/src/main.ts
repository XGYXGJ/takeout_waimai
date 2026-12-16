import { createApp } from 'vue';
import { createPinia } from 'pinia';
import ElementPlus from 'element-plus';
import 'element-plus/dist/index.css';
import 'element-plus/theme-chalk/dark/css-vars.css';
import './style.css';
import * as ElementPlusIconsVue from '@element-plus/icons-vue';
import { installAssetFallback, initTheme } from '@waimai/shared';
import App from './App.vue';
import router from './router';

initTheme();
installAssetFallback();
const app = createApp(App);
app.use(createPinia());
app.use(router);
app.use(ElementPlus);
for (const [key, component] of Object.entries(ElementPlusIconsVue)) {
  app.component(key, component);
}
app.mount('#app');
