import { createApp } from 'vue';
import { createPinia } from 'pinia';
import {
  ElAlert, ElAside, ElButton, ElCard, ElCheckbox, ElCheckboxGroup, ElCol, ElContainer,
  ElDatePicker, ElDescriptions, ElDescriptionsItem, ElDialog, ElDrawer, ElDropdown,
  ElDropdownItem, ElDropdownMenu, ElEmpty, ElForm, ElFormItem, ElHeader, ElIcon, ElImage,
  ElInput, ElInputNumber, ElLoading, ElMain, ElMenu, ElMenuItem, ElMessage, ElMessageBox,
  ElNotification, ElOption, ElPagination, ElPopconfirm, ElRadio, ElRadioButton, ElRadioGroup, ElRow,
  ElSelect, ElSwitch, ElTabPane, ElTable, ElTableColumn, ElTabs, ElTag, ElTimeline,
  ElTimelineItem, ElTooltip, provideGlobalConfig,
} from 'element-plus';
import zhCn from 'element-plus/es/locale/lang/zh-cn';
import 'element-plus/dist/index.css';
import 'element-plus/theme-chalk/dark/css-vars.css';
import './style.css';
import {
  ArrowDown, Bell, ChatDotRound, Cpu, DataAnalysis, Document, List, Money,
  Monitor, Odometer, PieChart, Setting, Shop, ShoppingBag, TrendCharts, User, Van, View,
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
  ElAlert, ElAside, ElButton, ElCard, ElCheckbox, ElCheckboxGroup, ElCol, ElContainer,
  ElDatePicker, ElDescriptions, ElDescriptionsItem, ElDialog, ElDrawer, ElDropdown,
  ElDropdownItem, ElDropdownMenu, ElEmpty, ElForm, ElFormItem, ElHeader, ElIcon, ElImage,
  ElInput, ElInputNumber, ElLoading, ElMain, ElMenu, ElMenuItem, ElMessage, ElMessageBox,
  ElNotification, ElOption, ElPagination, ElPopconfirm, ElRadio, ElRadioButton, ElRadioGroup, ElRow,
  ElSelect, ElSwitch, ElTabPane, ElTable, ElTableColumn, ElTabs, ElTag, ElTimeline,
  ElTimelineItem, ElTooltip,
];
epComponents.forEach((c) => app.use(c as any));

const icons = {
  ArrowDown, Bell, ChatDotRound, Cpu, DataAnalysis, Document, List, Money,
  Monitor, Odometer, PieChart, Setting, Shop, ShoppingBag, TrendCharts, User, Van, View,
};
for (const [key, comp] of Object.entries(icons)) app.component(key, comp);
app.mount('#app');
