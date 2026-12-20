<script setup>
import { computed, onMounted, reactive, ref, watch } from "vue";
import { useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import {
  LEVELS, api, downloadText, indicatorLabel, provinceName, query, sourceName, subtypeLabel, subtypeName, toCsv,
} from "@/api";
import {
  CATEGORICAL, MUTED, OTHER, SEVERITY, THEME, VChart, compact, escape, horizontalBar, tooltipRow, SURFACE,
} from "@/charts/echarts";
import LevelRows from "@/charts/figures/LevelRows.vue";
import RangeBars from "@/charts/figures/RangeBars.vue";
import RankBars from "@/charts/figures/RankBars.vue";
import PageHeader from "@/components/PageHeader.vue";
import RegionField from "@/components/RegionField.vue";
import { ui } from "@/ui";

const router = useRouter();

const MODE_OPTIONS = [
  { label: "全部", value: "all" },
  { label: "实时窗口", value: "live" },
  { label: "归档", value: "archive" },
];
const GROUP_OPTIONS = [
  { label: "按来源", value: "source" },
  { label: "按省份", value: "province" },
  { label: "按地级市", value: "city" },
  { label: "按区县", value: "county" },
  { label: "按灾情类别", value: "disaster_type" },
  { label: "按地震事件", value: "event" },
];

const filter = reactive({ mode: "all", group_by: "source", region_prefix: "" });
const applied = ref({ ...filter });
const stats = ref(null);
const provinces = ref([]);
const loading = ref(false);
const selectedMetric = ref("");

function groupLabel(groupBy, group) {
  if (groupBy === "source") return sourceName(group);
  if (groupBy === "province") return provinceName(group);
  if (groupBy === "disaster_type") return subtypeLabel(group);
  if (groupBy === "event" && group?.length === 26) return `${provinceName(group.slice(0, 2))} ${group.slice(12, 16)}-${group.slice(16, 18)}-${group.slice(18, 20)}`;
  return group;
}

async function load() {
  loading.value = true;
  const params = { ...filter };
  try {
    const [statsData, mapData] = await Promise.all([
      api("/statistics" + query(params)),
      api("/map" + query({ mode: params.mode, quality_status: "有效", region_prefix: params.region_prefix })),
    ]);
    stats.value = statsData;
    provinces.value = mapData.province_summary || [];
    applied.value = params;
    if (!metrics.value.some(m => m.key === selectedMetric.value)) selectedMetric.value = metrics.value[0]?.key || "";
  } catch (err) {
    ElMessage.error("统计失败：" + err.message);
  } finally {
    loading.value = false;
  }
}

const rows = computed(() => stats.value?.data || []);
const groupBy = computed(() => applied.value.group_by);

// 来源颜色按来源码固定分配，切换指标不会重新上色；超过 8 个来源的归入灰色。
const sourceColors = computed(() => {
  const codes = [...new Set([...rows.value, ...(stats.value?.distributions || [])].map(r => r.source))].sort();
  return Object.fromEntries(codes.map((c, i) => [c, CATEGORICAL[i] || OTHER]));
});

const metrics = computed(() => {
  const map = new Map();
  for (const r of rows.value) {
    const key = `${r.disaster_type}|${r.indicator}|${r.unit}`;
    if (!map.has(key)) {
      map.set(key, { key, label: `${subtypeName(r.disaster_type)} · ${indicatorLabel(r.disaster_type, r.indicator)}（${r.unit}）`, rows: [] });
    }
    map.get(key).rows.push(r);
  }
  // 默认先看样本分组最多的指标，避免一上来只有一根柱子。
  return [...map.values()].sort((a, b) => b.rows.length - a.rows.length);
});

const metric = computed(() => metrics.value.find(m => m.key === selectedMetric.value));

function statTooltip(r) {
  if (r.aggregation === "MAX_AVG") {
    return tooltipRow(null, "最大", r.max_value) + tooltipRow(null, "均值", r.avg_value)
      + tooltipRow(null, "最小", r.min_value) + tooltipRow(null, "样本", r.record_count + " 条");
  }
  return tooltipRow(null, "合计", `${r.value} ${r.unit}`) + tooltipRow(null, "样本", r.record_count + " 条");
}

const metricView = computed(() => {
  const m = metric.value;
  if (!m) return null;
  const by = groupBy.value;
  const sources = [...new Set(m.rows.map(r => r.source))];
  if (by !== "source" && sources.length > 1) return { kind: "chart" };
  const unit = m.rows[0].unit;
  if (m.rows[0].aggregation === "MAX_AVG") {
    return {
      kind: "range",
      unit,
      items: m.rows.map(r => ({
        key: r.group + "|" + r.source, row: r, label: groupLabel(by, r.group),
        min: Number(r.min_value), max: Number(r.max_value), avg: Number(r.avg_value), count: r.record_count,
      })),
    };
  }
  return {
    kind: "rank",
    unit,
    items: m.rows.map(r => ({ key: r.group + "|" + r.source, row: r, label: groupLabel(by, r.group), value: Number(r.value), note: `${r.record_count} 条记录` })),
  };
});

function onMetricSelect(item) {
  const r = item.row;
  drill({ group: r.group, type: r.disaster_type, indicator: r.indicator, source: r.source });
}

const provinceItems = computed(() => provinces.value.map(p => ({ key: p.code, label: provinceName(p.code), value: p.total })));

const severityRows = computed(() => levelDists.value.map((d, i) => ({ key: i, label: distLabel(d), counts: d.counts || {}, d })));

const metricChart = computed(() => {
  const m = metric.value;
  if (!m) return null;
  const by = groupBy.value;
  const isRange = m.rows[0].aggregation === "MAX_AVG";
  const groups = [...new Set(m.rows.map(r => r.group))];
  const sources = [...new Set(m.rows.map(r => r.source))].sort();
  const single = by === "source" || sources.length === 1;
  const valueOf = r => Number(isRange ? r.max_value : r.value);
  if (single) groups.sort((a, b) => valueOf(m.rows.find(r => r.group === b)) - valueOf(m.rows.find(r => r.group === a)));
  const labels = groups.map(g => groupLabel(by, g));
  const rowAt = (g, s) => m.rows.find(r => r.group === g && (single || r.source === s));

  const base = {
    grid: { left: 8, right: 48, top: single && !isRange ? 4 : 36, bottom: 4, containLabel: true },
    xAxis: { type: "value", splitNumber: 4, axisLabel: { formatter: v => compact(v) } },
    yAxis: { type: "category", inverse: true, data: labels, axisLabel: { width: 160, overflow: "truncate" } },
  };

  let option;
  if (single && isRange) {
    // 非可加指标：浮动条表示最小–最大范围，圆点为均值，不做求和。
    const list = groups.map(g => rowAt(g));
    option = {
      ...base,
      legend: { top: 0, right: 0, data: ["最小–最大", "均值"] },
      tooltip: {
        trigger: "axis",
        axisPointer: { type: "shadow", shadowStyle: { color: "rgba(26,26,24,0.04)" } },
        formatter: ps => `<div style="margin-bottom:4px">${escape(ps[0].axisValue)}</div>` + statTooltip(list[ps[0].dataIndex]),
      },
      series: [
        { type: "bar", stack: "range", silent: true, itemStyle: { color: "transparent" }, barMaxWidth: 18, data: list.map(r => Number(r.min_value)) },
        {
          name: "最小–最大",
          type: "bar",
          stack: "range",
          barMaxWidth: 18,
          barMinWidth: 4,
          itemStyle: { color: CATEGORICAL[0], borderRadius: 4, opacity: 0.35 },
          data: list.map(r => Number(r.max_value) - Number(r.min_value)),
        },
        {
          name: "均值",
          type: "scatter",
          symbolSize: 10,
          itemStyle: { color: CATEGORICAL[0], borderColor: SURFACE, borderWidth: 2 },
          label: { show: true, position: "right", color: MUTED, formatter: p => compact(p.value[0]) },
          data: list.map((r, i) => [Number(r.avg_value), labels[i]]),
        },
      ],
    };
  } else if (single) {
    const list = groups.map(g => rowAt(g));
    option = {
      ...base,
      tooltip: { trigger: "item", formatter: p => `<div style="margin-bottom:4px">${escape(p.name)}</div>` + statTooltip(list[p.dataIndex]) },
      series: [{
        ...horizontalBar(),
        data: list.map(r => Number(r.value)),
        label: { show: true, position: "right", color: MUTED, formatter: p => compact(p.value) },
      }],
    };
  } else {
    option = {
      ...base,
      legend: { top: 0, right: 0, data: sources.map(sourceName) },
      tooltip: {
        trigger: "item",
        formatter: p => `<div style="margin-bottom:4px">${escape(p.name)} · ${escape(p.seriesName)}</div>`
          + statTooltip(rowAt(groups[p.dataIndex], sources[p.seriesIndex])),
      },
      series: sources.map(s => ({
        ...horizontalBar(sourceColors.value[s]),
        name: sourceName(s),
        barGap: "20%",
        data: groups.map(g => { const r = rowAt(g, s); return r ? valueOf(r) : null; }),
      })),
    };
  }
  const bandHeight = single ? 34 : 18 * sources.length + 16;
  return { option, height: Math.max(280, groups.length * bandHeight + 48) + "px" };
});

// 交叉表：同一分组、指标、单位、口径为一行，来源为列。
const crossSources = computed(() => [...new Set(rows.value.map(r => r.source))].sort());
const crossRows = computed(() => {
  const map = new Map();
  for (const r of rows.value) {
    // 按来源分组时，分组就是来源本身，同一指标合并为一行、来源作列。
    const group = groupBy.value === "source" ? "" : r.group;
    const key = `${group}|${r.disaster_type}|${r.indicator}|${r.unit}|${r.aggregation}`;
    if (!map.has(key)) map.set(key, { key, group, type: r.disaster_type, indicator: r.indicator, unit: r.unit, aggregation: r.aggregation, bySrc: {} });
    map.get(key).bySrc[r.source] = r;
  }
  return [...map.values()];
});

const distributions = computed(() => stats.value?.distributions || []);
const levelDists = computed(() => distributions.value.filter(d => Object.keys(d.counts || {}).every(k => LEVELS.includes(k))));
const otherDists = computed(() => distributions.value.filter(d => !levelDists.value.includes(d)));

function distLabel(d) {
  const parts = [`${subtypeName(d.disaster_type)} · ${indicatorLabel(d.disaster_type, d.indicator)}`];
  if (groupBy.value !== "source") parts.push(groupLabel(groupBy.value, d.group));
  parts.push(sourceName(d.source));
  return parts.join(" · ");
}

function drill({ group, type, indicator, source }) {
  const by = groupBy.value;
  const q = {
    mode: applied.value.mode,
    region_prefix: ["province", "city", "county"].includes(by) ? group : applied.value.region_prefix,
    event_id: by === "event" ? group : "",
    source_code: source || (by === "source" ? group : ""),
    disaster_type_code: type,
    major_code: type?.[0] || "",
    indicator_code: indicator,
    quality_status: "有效",
  };
  router.push({ name: "records", query: Object.fromEntries(Object.entries(q).filter(([, v]) => v && v !== "all")) });
}

function goProvince(code) {
  if (code) router.push({ name: "records", query: { region_prefix: code, quality_status: "有效", mode: applied.value.mode === "all" ? undefined : applied.value.mode } });
}

function exportCsv() {
  const lines = [["分组", "来源码", "来源", "灾情类别", "指标", "口径", "统计值/分布", "最小值", "均值", "单位", "样本数"]];
  for (const r of rows.value) {
    lines.push([groupLabel(groupBy.value, r.group), r.source, sourceName(r.source), subtypeLabel(r.disaster_type),
      indicatorLabel(r.disaster_type, r.indicator), r.aggregation, r.value, r.min_value ?? "", r.avg_value ?? "", r.unit, r.record_count]);
  }
  for (const d of distributions.value) {
    const text = Object.entries(d.counts || {}).map(([k, v]) => `${k}:${v}`).join("; ");
    lines.push([groupLabel(groupBy.value, d.group), d.source, sourceName(d.source), subtypeLabel(d.disaster_type),
      indicatorLabel(d.disaster_type, d.indicator), "DISTRIBUTION", text, "", "", "", d.record_count]);
  }
  if (lines.length === 1) {
    ElMessage.warning("暂无可导出的统计数据");
    return;
  }
  downloadText(toCsv(lines), "MSHD2.0-统计汇总.csv");
}

onMounted(load);
watch(() => ui.dataVersion, load);
</script>

<template>
  <PageHeader>
    <el-button @click="exportCsv">导出 CSV</el-button>
  </PageHeader>

  <form class="toolbar stats-toolbar" @submit.prevent="load">
    <el-segmented v-model="filter.mode" :options="MODE_OPTIONS" @change="load" />
    <el-select v-model="filter.group_by" class="w-160" @change="load">
      <el-option v-for="o in GROUP_OPTIONS" :key="o.value" v-bind="o" />
    </el-select>
    <RegionField v-model="filter.region_prefix" placeholder="地区" class="w-220" />
    <el-button type="primary" native-type="submit" :loading="loading">统计</el-button>
    <span v-if="stats" class="muted push-right">
      有效样本 {{ stats.total_valid_records }} 条，已排除待校核 {{ stats.excluded_review_count }} 条
    </span>
  </form>

  <div v-loading="loading && !stats">
    <div class="grid grid-2">
      <section class="panel">
        <div class="panel-head">
          <h2>指标对比</h2>
          <el-select v-if="metrics.length" v-model="selectedMetric" class="w-280">
            <el-option v-for="m in metrics" :key="m.key" :value="m.key" :label="m.label" />
          </el-select>
        </div>
        <RankBars v-if="metricView?.kind === 'rank'" :key="'r' + selectedMetric + groupBy" :items="metricView.items" :unit="metricView.unit" :format="compact" @select="onMetricSelect" />
        <RangeBars v-else-if="metricView?.kind === 'range'" :key="'g' + selectedMetric + groupBy" :items="metricView.items" :unit="metricView.unit" @select="onMetricSelect" />
        <v-chart v-else-if="metricChart" :key="selectedMetric + groupBy" :style="{ height: metricChart.height }" :theme="THEME" :option="metricChart.option" autoresize />
        <el-empty v-else :image-size="64" description="没有数值型统计" />
      </section>
      <section class="panel">
        <h2>省份覆盖</h2>
        <RankBars v-if="provinces.length" :items="provinceItems" unit="条" @select="it => goProvince(it.key)" />
        <el-empty v-else :image-size="64" description="暂无记录" />
      </section>
    </div>

    <section class="panel">
      <h2>明细</h2>
      <el-table :data="crossRows" :key="groupBy + crossSources.join()">
        <el-table-column v-if="groupBy !== 'source'" label="分组" min-width="140">
          <template #default="{ row }"><strong>{{ groupLabel(groupBy, row.group) }}</strong></template>
        </el-table-column>
        <el-table-column label="灾情 · 指标" min-width="190">
          <template #default="{ row }">{{ subtypeName(row.type) }} · {{ indicatorLabel(row.type, row.indicator) }}</template>
        </el-table-column>
        <el-table-column label="口径" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="row.aggregation === 'MAX_AVG' ? 'primary' : 'info'" disable-transitions>
              {{ row.aggregation === "MAX_AVG" ? "极值/均值" : "求和" }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column v-for="s in crossSources" :key="s" :label="sourceName(s)" min-width="120" align="right">
          <template #default="{ row }">
            <template v-if="row.bySrc[s]">
              <template v-if="row.aggregation === 'MAX_AVG'">
                <strong class="num">{{ row.bySrc[s].max_value }}</strong>
                <span class="cell-sub num">均 {{ row.bySrc[s].avg_value }} · 小 {{ row.bySrc[s].min_value }} · {{ row.bySrc[s].record_count }} 条</span>
              </template>
              <template v-else>
                <strong class="num">{{ compact(row.bySrc[s].value) }}</strong>
                <span class="cell-sub num">{{ row.bySrc[s].record_count }} 条</span>
              </template>
            </template>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
        <el-table-column label="单位" prop="unit" width="80" />
        <el-table-column width="80" align="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="drill(row)">溯源</el-button>
          </template>
        </el-table-column>
        <template #empty>没有数值型统计</template>
      </el-table>
    </section>

    <section v-if="distributions.length" class="panel">
      <h2>受灾程度</h2>
      <LevelRows v-if="levelDists.length" :rows="severityRows" :levels="LEVELS" :colors="SEVERITY" @select="r => drill({ group: r.d.group, type: r.d.disaster_type, indicator: r.d.indicator, source: r.d.source })" />
      <el-table v-if="otherDists.length" :data="otherDists" class="dist-table">
        <el-table-column label="指标" min-width="260">
          <template #default="{ row }">{{ distLabel(row) }}</template>
        </el-table-column>
        <el-table-column label="取值" min-width="260">
          <template #default="{ row }">
            <span v-for="(n, label) in row.counts" :key="label" class="dist-value">{{ label }} <span class="muted">×{{ n }}</span></span>
          </template>
        </el-table-column>
        <el-table-column width="80" align="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="drill({ group: row.group, type: row.disaster_type, indicator: row.indicator, source: row.source })">溯源</el-button>
          </template>
        </el-table-column>
      </el-table>
    </section>
  </div>
</template>

<style scoped>
.stats-toolbar { margin-bottom: 16px; }
.push-right { margin-left: auto; }
.w-160 { width: 160px; }
.w-220 { width: 220px; }
.w-280 { width: 280px; }
.dist-table { margin-top: 12px; }
.dist-value + .dist-value { margin-left: 14px; }
</style>
