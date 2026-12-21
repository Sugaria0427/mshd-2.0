<script setup>
import { computed, onMounted, reactive, ref, shallowRef, watch } from "vue";
import { useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import { api, catalog, provinceName, query, shortRegion } from "@/api";
import {
  AXIS, CHINA_MARITIME_LINES, EMPTY_AREA, MUTED, POINT, PROVINCE_BY_NAME, SEQUENTIAL, THEME, VChart,
  ensureChinaMap, escape, tooltipRow, SURFACE,
} from "@/charts/echarts";
import PageHeader from "@/components/PageHeader.vue";
import RegionField from "@/components/RegionField.vue";
import { openRecord, ui } from "@/ui";

const router = useRouter();
const mapName = ensureChinaMap();
const BASE_ZOOM = 1;

const filter = reactive({ mode: "all", region_prefix: "", source_code: "" });
const data = shallowRef(null);
const loading = ref(false);
const chart = ref(null);

async function load() {
  loading.value = true;
  try {
    data.value = await api("/map" + query(filter));
  } catch (err) {
    ElMessage.error("加载地图失败：" + err.message);
  } finally {
    loading.value = false;
  }
}

const features = computed(() => data.value?.features || []);
const summary = computed(() => [...(data.value?.province_summary || [])].sort((a, b) => b.total - a.total));
const summaryByCode = computed(() => Object.fromEntries(summary.value.map(s => [s.code, s])));

const option = computed(() => {
  const max = Math.max(1, ...summary.value.map(s => s.total));
  return {
    tooltip: {
      trigger: "item",
      formatter: p => {
        if (p.seriesType === "scatter") {
          const d = p.data;
          return `<div style="margin-bottom:4px">#${d.record_id} · ${escape(d.name)}</div>`
            + tooltipRow(null, "坐标", `${d.value[0].toFixed(3)}°E, ${d.value[1].toFixed(3)}°N`)
            + tooltipRow(null, "坐标来源", escape(d.source));
        }
        const s = summaryByCode.value[PROVINCE_BY_NAME[p.name]];
        if (!s) return escape(p.name);
        return `<div style="margin-bottom:4px">${escape(p.name)}</div>` + tooltipRow(null, "记录", s.total)
          + tooltipRow(null, "有坐标", s.mapped) + tooltipRow(null, "缺坐标", s.unmapped);
      },
    },
    visualMap: {
      type: "continuous",
      seriesIndex: 0,
      min: 0,
      max,
      left: 16,
      bottom: 16,
      itemWidth: 10,
      itemHeight: 110,
      text: [String(max), "0"],
      textStyle: { color: MUTED, fontSize: 12, fontFamily: "Newsreader Variable, Songti SC, serif" },
      inRange: { color: SEQUENTIAL },
      calculable: false,
    },
    geo: {
      map: mapName,
      roam: true,
      zoom: BASE_ZOOM,
      layoutCenter: ["50%", "52%"],
      layoutSize: "112%",
      scaleLimit: { min: 0.8, max: 24 },
      triggerEvent: true,
      label: { show: false },
      itemStyle: { areaColor: EMPTY_AREA, borderColor: SURFACE, borderWidth: 1 },
      emphasis: { label: { show: false }, itemStyle: { areaColor: "#c3d7df" } },
      select: { disabled: true },
    },
    series: [
      {
        type: "map",
        geoIndex: 0,
        data: summary.value.map(s => ({ name: provinceName(s.code), value: s.total })),
      },
      {
        type: "lines",
        coordinateSystem: "geo",
        polyline: true,
        silent: true,
        lineStyle: { color: AXIS, width: 1 },
        data: CHINA_MARITIME_LINES.map(coords => ({ coords })),
      },
      {
        type: "scatter",
        coordinateSystem: "geo",
        symbolSize: 11,
        z: 5,
        itemStyle: { color: POINT, borderColor: SURFACE, borderWidth: 2 },
        emphasis: { scale: 1.4 },
        data: features.value.map(f => ({
          name: f.properties.region,
          value: f.geometry.coordinates,
          record_id: f.properties.record_id,
          source: f.properties.source,
        })),
      },
    ],
  };
});

function goProvince(code) {
  router.push({ name: "records", query: { region_prefix: code, mode: filter.mode === "all" ? undefined : filter.mode } });
}

function onClick(p) {
  if (p.seriesType === "scatter") {
    openRecord(p.data.record_id);
    return;
  }
  const code = PROVINCE_BY_NAME[p.name];
  if (code) goProvince(code);
}

function resetView() {
  chart.value?.setOption(option.value, { notMerge: true });
}

function focusPoints() {
  if (!features.value.length) return;
  const lons = features.value.map(f => f.geometry.coordinates[0]);
  const lats = features.value.map(f => f.geometry.coordinates[1]);
  const lonSpan = Math.max(3, Math.max(...lons) - Math.min(...lons));
  const latSpan = Math.max(3, Math.max(...lats) - Math.min(...lats));
  const zoom = Math.min(16, Math.max(BASE_ZOOM, Math.min(62 / (lonSpan * 1.6), 36 / (latSpan * 1.6))));
  chart.value?.setOption({
    geo: {
      center: [(Math.max(...lons) + Math.min(...lons)) / 2, (Math.max(...lats) + Math.min(...lats)) / 2],
      zoom,
    },
  });
}

onMounted(load);
watch(() => ui.dataVersion, load);
</script>

<template>
  <PageHeader>
    <el-button :disabled="!features.length" @click="focusPoints">聚焦点位</el-button>
    <el-button @click="resetView">全国</el-button>
  </PageHeader>

  <form class="toolbar map-toolbar" @submit.prevent="load">
    <el-segmented
      v-model="filter.mode"
      :options="[{ label: '全部', value: 'all' }, { label: '实时窗口', value: 'live' }, { label: '归档', value: 'archive' }]"
      @change="load"
    />
    <RegionField v-model="filter.region_prefix" placeholder="地区" class="w-220" />
    <el-select v-model="filter.source_code" placeholder="来源" clearable filterable class="w-220">
      <el-option v-for="(name, code) in catalog.sources" :key="code" :value="code" :label="`${code} · ${name}`" />
    </el-select>
    <el-button type="primary" native-type="submit" :loading="loading">刷新</el-button>
  </form>

  <div class="grid grid-main-side">
    <section class="panel map-panel">
      <v-chart ref="chart" class="chart map" :theme="THEME" :option="option" autoresize @click="onClick" />
    </section>

    <aside class="panel side">
      <div class="side-figures">
        <div><strong>{{ data?.matched_count ?? 0 }}</strong><span>匹配记录</span></div>
        <div><strong>{{ features.length }}</strong><span>坐标点位</span></div>
        <div><strong>{{ data?.unmapped_count ?? 0 }}</strong><span>缺坐标</span></div>
        <div><strong>{{ summary.length }}</strong><span>覆盖省份</span></div>
      </div>

      <h2>坐标点位</h2>
      <ul v-if="features.length" class="side-list">
        <li v-for="f in features" :key="f.properties.record_id" @click="openRecord(f.properties.record_id)">
          <span class="truncate" :title="f.properties.region">{{ shortRegion(f.properties.region) }}</span>
          <span class="muted num nowrap">{{ f.geometry.coordinates[0].toFixed(2) }}, {{ f.geometry.coordinates[1].toFixed(2) }}</span>
        </li>
      </ul>
      <p v-else class="muted empty">暂无带坐标的记录</p>

      <h2>省份</h2>
      <ul v-if="summary.length" class="side-list">
        <li v-for="s in summary" :key="s.code" @click="goProvince(s.code)">
          <span>{{ provinceName(s.code) }}</span>
          <strong class="num">{{ s.total }}</strong>
        </li>
      </ul>
      <p v-else class="muted empty">暂无记录</p>
    </aside>
  </div>
</template>

<style scoped>
.map-toolbar { margin-bottom: 16px; }
.w-220 { width: 220px; }
.map-panel { padding: 8px; }

.side { display: flex; flex-direction: column; }
.side h2 { font-size: 19px; margin: 28px 0 8px; }

.side-figures {
  display: grid;
  grid-template-columns: 1fr 1fr;
  row-gap: 14px;
}
.side-figures strong { display: block; font-family: var(--serif); font-size: 34px; font-weight: 400; letter-spacing: -0.02em; line-height: 1.1; }
.side-figures span { color: var(--muted); font-family: var(--serif); font-size: 13.5px; }

.side-list {
  list-style: none;
  margin: 0;
  padding: 0;
  max-height: 200px;
  overflow-y: auto;
}
.side-list li {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  padding: 8px 4px;
  border-bottom: 1px solid var(--line);
  cursor: pointer;
}
.side-list li:last-child { border-bottom: 0; }
.side-list li:hover { background: var(--bg); }
.truncate { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; min-width: 0; }
.empty { margin: 0; font-size: 13px; }
</style>
