import { createApp } from 'vue';
import { createPinia } from 'pinia';
import {
  ElAlert, ElAside, ElBadge, ElButton, ElCard, ElCheckbox, ElCol, ElContainer,
  ElDatePicker, ElDescriptions, ElDescriptionsItem, ElDialog, ElDivider, ElDrawer,
  ElDropdown, ElDropdownItem, ElDropdownMenu, ElEmpty, ElForm, ElFormItem, ElHeader,
  ElIcon, ElImage, ElInput, ElInputNumber, ElLink, ElLoading, ElMain, ElMenu, ElMenuItem,
  ElMessage, ElMessageBox, ElNotification, ElOption, ElPagination, ElRadio, ElRadioButton,
  ElRadioGroup, ElRate, ElRow, ElSelect, ElStep, ElSteps, ElSwitch, ElTabPane, ElTable,
  ElTableColumn, ElTabs, ElTag, ElTimeline, ElTimelineItem, ElUpload, provideGlobalConfig,
} from 'element-plus';
import zhCn from 'element-plus/es/locale/lang/zh-cn';
import 'element-plus/dist/index.css';
import 'element-plus/theme-chalk/dark/css-vars.css';
import './style.css';
import {
  ArrowDown, ArrowLeft, Bell, ChatDotRound, ChatLineRound, CircleCheckFilled,
  DataAnalysis, Food, HomeFilled, InfoFilled, List, Money, PieChart, Printer,
  Shop, ShoppingBag, Star, Ticket, TrendCharts, Trophy, View, Wallet, WarningFilled,
} from '@element-plus/icons-vue';
import { installAssetFallback, initTheme, installLiquidGlass } from '@waimai/shared';
import App from './App.vue';
import router from './router';

initTheme();
installLiquidGlass();
installAssetFallback();
const app = createApp(App);
app.use(createPinia());
app.use(router);
provideGlobalConfig({ locale: zhCn }, app, true);

const epComponents = [
  ElAlert, ElAside, ElBadge, ElButton, ElCard, ElCheckbox, ElCol, ElContainer,
  ElDatePicker, ElDescriptions, ElDescriptionsItem, ElDialog, ElDivider, ElDrawer,
  ElDropdown, ElDropdownItem, ElDropdownMenu, ElEmpty, ElForm, ElFormItem, ElHeader,
  ElIcon, ElImage, ElInput, ElInputNumber, ElLink, ElLoading, ElMain, ElMenu, ElMenuItem,
  ElMessage, ElMessageBox, ElNotification, ElOption, ElPagination, ElRadio, ElRadioButton,
  ElRadioGroup, ElRate, ElRow, ElSelect, ElStep, ElSteps, ElSwitch, ElTabPane, ElTable,
  ElTableColumn, ElTabs, ElTag, ElTimeline, ElTimelineItem, ElUpload,
];
epComponents.forEach((c) => app.use(c as any));

const icons = {
  ArrowDown, ArrowLeft, Bell, ChatDotRound, ChatLineRound, CircleCheckFilled,
  DataAnalysis, Food, HomeFilled, InfoFilled, List, Money, PieChart, Printer,
  Shop, ShoppingBag, Star, Ticket, TrendCharts, Trophy, View, Wallet, WarningFilled,
};
for (const [key, comp] of Object.entries(icons)) app.component(key, comp);
app.mount('#app');
