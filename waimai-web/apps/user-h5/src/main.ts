import { createApp } from 'vue';
import { createPinia } from 'pinia';
import {
  ActionSheet, Badge, Button, Cell, CellGroup, Checkbox, Dialog, Divider, Empty,
  Field, Form, Icon, Image as VanImage, ImagePreview, List, Loading, NavBar,
  NoticeBar, Notify, Popup, PullRefresh, Rate, Skeleton, Stepper, Swipe, SwipeItem,
  Switch, Tab, Tabs, Tag, Toast, Uploader,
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
  ActionSheet, Badge, Button, Cell, CellGroup, Checkbox, Dialog, Divider, Empty,
  Field, Form, Icon, VanImage, ImagePreview, List, Loading, NavBar, NoticeBar, Notify,
  Popup, PullRefresh, Rate, Skeleton, Stepper, Swipe, SwipeItem, Switch, Tab, Tabs,
  Tag, Toast, Uploader,
].forEach((c) => app.use(c));
app.mount('#app');
