import { createApp } from 'vue';
import { createPinia } from 'pinia';
import {
  ActionSheet, Button, Cell, CellGroup, Checkbox, Dialog, Divider, Empty, Field,
  Form, Icon, ImagePreview, Loading, NavBar, NoticeBar, Notify, Popup, PullRefresh,
  Switch, Tag, Toast,
} from 'vant';
import 'vant/lib/index.css';
import { installAssetFallback, initTheme, installLiquidGlass } from '@waimai/shared';
import App from './App.vue';
import router from './router';
import './style.css';

initTheme();
installLiquidGlass();
installAssetFallback();
const app = createApp(App);
app.use(createPinia());
app.use(router);
[
  ActionSheet, Button, Cell, CellGroup, Checkbox, Dialog, Divider, Empty, Field,
  Form, Icon, ImagePreview, Loading, NavBar, NoticeBar, Notify, Popup, PullRefresh,
  Switch, Tag, Toast,
].forEach((c) => app.use(c));
app.mount('#app');
