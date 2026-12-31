/**
 * ECharts 按需树摇入口：仅注册全站实际使用的折线/柱状/饼图与网格/提示/图例组件，
 * 相比整包 `import * as echarts from 'echarts'` 可砍掉 60%+ 打包体积。
 */
import * as echarts from 'echarts/core';
import { LineChart, BarChart, PieChart } from 'echarts/charts';
import { GridComponent, TooltipComponent, LegendComponent } from 'echarts/components';
import { CanvasRenderer } from 'echarts/renderers';

echarts.use([LineChart, BarChart, PieChart, GridComponent, TooltipComponent, LegendComponent, CanvasRenderer]);

export type { ECharts } from 'echarts/core';
export { echarts };
export default echarts;
