import { use, registerMap, registerTheme } from "echarts/core";
import { BarChart, LineChart, LinesChart, MapChart, PieChart, ScatterChart } from "echarts/charts";
import {
  GeoComponent, GridComponent, LegendComponent, TooltipComponent, VisualMapComponent,
} from "echarts/components";
import { CanvasRenderer } from "echarts/renderers";
import VChart from "vue-echarts";
import { CHINA_MARITIME_LINES, CHINA_PROVINCES } from "./china-map-data.js";

use([
  BarChart, LineChart, LinesChart, MapChart, PieChart, ScatterChart,
  GeoComponent, GridComponent, LegendComponent, TooltipComponent, VisualMapComponent,
  CanvasRenderer,
]);

// 配色经 dataviz validate_palette.js 在纸色面板（#fbfbf8）上校验：
// 前五个分类色是参考色板同一色相顺序降饱和（OKLCH C=0.13）得到的；分类色按固定顺序分配给实体，不循环。
// 单系列用墨灰；地图用青蓝单色阶；受灾程度用赤陶顺序色阶；"有效/待校核"成对使用蓝/陶土。
export const CATEGORICAL = ["#1777b8", "#cd6f49", "#00a27a", "#cd9c34", "#c1628a", "#008300", "#6250d6", "#e34948"];
export const OTHER = "#b4b2aa";
export const BAR = "#45443e";
export const SEQUENTIAL = ["#e3ecef", "#c3d7df", "#9dbfcc", "#73a3b6", "#4c869f", "#2f6b87", "#1c516b"];
export const SEVERITY = { 无: "#d9967b", 轻微: "#c87657", 中等: "#b05a3c", 严重: "#8f4329", 特别严重: "#6b2f1a" };
export const VALID = CATEGORICAL[0];
export const REVIEW = CATEGORICAL[1];
export const POINT = CATEGORICAL[1];
export const EMPTY_AREA = "#ecebe4";

export const INK = "#1a1a18";
export const SECONDARY = "#4b4a45";
export const MUTED = "#8a8983";
export const GRID = "#e8e7e0";
export const AXIS = "#cfcec6";
export const SURFACE = "#fbfbf8";

const FONT = '-apple-system, BlinkMacSystemFont, "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", sans-serif';

const SERIF = '"Newsreader Variable", "Songti SC", "Noto Serif CJK SC", "Noto Serif SC", "STSong", "SimSun", Georgia, serif';

const categoryAxis = {
  axisLine: { show: false },
  axisTick: { show: false },
  axisLabel: { color: SECONDARY, fontSize: 13, fontFamily: SERIF },
  splitLine: { show: false },
};

const valueAxis = {
  axisLine: { show: false },
  axisTick: { show: false },
  axisLabel: { color: MUTED, fontSize: 12, fontFamily: SERIF },
  splitLine: { show: true, lineStyle: { color: GRID, width: 1, type: "solid" } },
};

registerTheme("mshd", {
  color: CATEGORICAL,
  backgroundColor: "transparent",
  textStyle: { fontFamily: FONT, color: INK },
  legend: {
    icon: "roundRect",
    itemWidth: 10,
    itemHeight: 10,
    itemGap: 16,
    textStyle: { color: SECONDARY, fontSize: 13, fontFamily: SERIF },
  },
  tooltip: {
    backgroundColor: SURFACE,
    borderColor: "rgba(26,26,24,0.12)",
    borderWidth: 1,
    padding: [8, 12],
    textStyle: { color: INK, fontSize: 13, fontFamily: SERIF },
    extraCssText: "border-radius:10px;box-shadow:0 10px 30px rgba(26,26,24,0.08);",
  },
  categoryAxis,
  valueAxis,
  line: { lineStyle: { width: 2 }, symbolSize: 8, smooth: false },
});

export const THEME = "mshd";
export { SERIF };
export { VChart };

// 中文紧凑数字：12,800 → 1.28万
export function compact(value) {
  const n = Number(value);
  if (!Number.isFinite(n)) return String(value ?? "");
  const abs = Math.abs(n);
  const trim = v => String(Number(v.toFixed(2)));
  if (abs >= 1e8) return trim(n / 1e8) + "亿";
  if (abs >= 1e4) return trim(n / 1e4) + "万";
  return Number.isInteger(n) ? n.toLocaleString("zh-CN") : trim(n);
}

// 横向条形图的公共配置：数据端 4px 圆角，基线端方角，最粗 24px。
export function horizontalBar(color = BAR) {
  return {
    type: "bar",
    barMaxWidth: 10,
    itemStyle: { color, borderRadius: [0, 3, 3, 0] },
    emphasis: { focus: "none", itemStyle: { opacity: 0.85 } },
  };
}

export function tooltipRow(color, label, value) {
  const dot = color
    ? `<span style="display:inline-block;width:8px;height:8px;border-radius:2px;background:${color};margin-right:6px"></span>`
    : "";
  return `<div style="display:flex;justify-content:space-between;gap:16px"><span>${dot}${label}</span><strong>${value}</strong></div>`;
}

export function escape(text) {
  return String(text ?? "").replace(/[&<>"]/g, ch => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[ch]);
}

// ---------------------------------------------------------------------------
// 离线中国省级行政区（34 省）注册为 ECharts 地图
// ---------------------------------------------------------------------------
export const PROVINCE_BY_NAME = Object.fromEntries(CHINA_PROVINCES.map(p => [p.name, p.code]));
export { CHINA_MARITIME_LINES };

let mapRegistered = false;
export function ensureChinaMap() {
  if (mapRegistered) return "china";
  registerMap("china", {
    type: "FeatureCollection",
    features: CHINA_PROVINCES.map(p => ({
      type: "Feature",
      properties: { name: p.name, code: p.code, cp: p.center },
      geometry: { type: "MultiPolygon", coordinates: p.rings.map(ring => [ring]) },
    })),
  });
  mapRegistered = true;
  return "china";
}
