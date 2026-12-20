<script setup>
import { computed, reactive, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import { api, catalog, downloadFile, formatTime, query, shortRegion, valueText } from "@/api";
import PageHeader from "@/components/PageHeader.vue";
import RegionField from "@/components/RegionField.vue";
import StatusTag from "@/components/StatusTag.vue";
import { openRecord, ui } from "@/ui";

const PAGE_SIZE = 20;
const FIELDS = ["region_prefix", "event_id", "source_code", "carrier_code", "disaster_type_code", "indicator_code", "quality_status", "effective_from", "effective_to"];

const route = useRoute();
const router = useRouter();

const TIME_OPTIONS = [
  { label: "24 小时", value: "live:24h" },
  { label: "7 天", value: "live:7d" },
  { label: "实时窗口", value: "live:" },
  { label: "全部", value: "all:" },
  { label: "归档", value: "archive:" },
];

const majorOptions = computed(() => [
  { label: "全部", value: "" },
  ...["1", "2", "3", "4", "5"].map(code => ({ label: catalog.majors[code] || code, value: code })),
]);

const form = reactive(Object.fromEntries(FIELDS.map(f => [f, ""])));
const time = ref("all:");
const major = ref("");
const page = ref(1);
const result = ref({ total: 0, records: [] });
const loading = ref(false);
const error = ref("");
let seq = 0;

const effectiveRange = computed({
  get: () => (form.effective_from || form.effective_to ? [form.effective_from, form.effective_to] : null),
  set: v => { form.effective_from = v?.[0] || ""; form.effective_to = v?.[1] || ""; },
});

const subtypeOptions = computed(() => {
  const majors = major.value ? [major.value] : ["1", "2", "3", "4", "5"];
  return majors.flatMap(m => (catalog.subtypes[m] || []).map(s => ({ value: s.code, label: `${catalog.majors[m] || m} · ${s.name}` })));
});

const indicatorOptions = computed(() => {
  const majors = major.value ? [major.value] : ["1", "2", "3", "4", "5"];
  const map = new Map();
  for (const m of majors) {
    for (const i of catalog.indicators[m] || []) {
      if (!map.has(i.code)) map.set(i.code, `${i.code} · ${i.name}`);
      else if (!major.value) map.set(i.code, `${i.code} · 多类通用`);
    }
  }
  return [...map.entries()].sort().map(([value, label]) => ({ value, label }));
});

function filterParams() {
  const [mode, recent] = time.value.split(":");
  return { mode, recent: mode === "live" ? recent : "", major_code: major.value, ...form };
}

// 筛选条件写进 URL：刷新、前进后退、从统计/地图溯源跳转都能复现。
function pushQuery(targetPage = 1) {
  const params = filterParams();
  const q = Object.fromEntries(Object.entries({ ...params, page: targetPage > 1 ? targetPage : "" }).filter(([, v]) => v));
  if (q.mode === "all") delete q.mode;
  router.replace({ name: "records", query: q });
}

function syncFromRoute() {
  const q = route.query;
  for (const f of FIELDS) form[f] = String(q[f] || "");
  const mode = String(q.mode || "all");
  time.value = `${mode}:${mode === "live" ? String(q.recent || "") : ""}`;
  major.value = String(q.major_code || "");
  page.value = Number(q.page) || 1;
}

async function load() {
  const current = ++seq;
  loading.value = true;
  error.value = "";
  try {
    const data = await api("/records" + query({ ...filterParams(), page: page.value, size: PAGE_SIZE }));
    if (current === seq) result.value = data;
  } catch (err) {
    if (current === seq) error.value = err.message;
  } finally {
    if (current === seq) loading.value = false;
  }
}

function reset() {
  for (const f of FIELDS) form[f] = "";
  major.value = "";
  time.value = "all:";
  pushQuery(1);
}

async function exportAs(format) {
  try {
    await downloadFile("/records/export" + query({ ...filterParams(), format }), `MSHD2.0-灾情解码表.${format}`);
  } catch (err) {
    ElMessage.error(err.message);
  }
}

watch(() => route.query, () => { syncFromRoute(); load(); }, { immediate: true });
watch(() => ui.dataVersion, load);
</script>

<template>
  <PageHeader>
    <el-button @click="exportAs('csv')">导出 CSV</el-button>
    <el-button @click="exportAs('xlsx')">导出 Excel</el-button>
  </PageHeader>

  <section class="panel">
    <div class="toolbar">
      <el-segmented v-model="major" :options="majorOptions" @change="pushQuery(1)" />
      <el-segmented v-model="time" :options="TIME_OPTIONS" class="push-right" @change="pushQuery(1)" />
    </div>

    <form class="filters" @submit.prevent="pushQuery(1)">
      <RegionField v-model="form.region_prefix" placeholder="地区" />
      <el-input v-model="form.event_id" placeholder="事件编码（26 位）" maxlength="26" clearable />
      <el-select v-model="form.source_code" placeholder="来源" clearable filterable>
        <el-option v-for="(name, code) in catalog.sources" :key="code" :value="code" :label="`${code} · ${name}`" />
      </el-select>
      <el-select v-model="form.carrier_code" placeholder="载体" clearable>
        <el-option v-for="(name, code) in catalog.carriers" :key="code" :value="code" :label="name" />
      </el-select>
      <el-select v-model="form.disaster_type_code" placeholder="灾情子类" clearable filterable>
        <el-option v-for="o in subtypeOptions" :key="o.value" :value="o.value" :label="o.label" />
      </el-select>
      <el-select v-model="form.indicator_code" placeholder="指标" clearable filterable>
        <el-option v-for="o in indicatorOptions" :key="o.value" :value="o.value" :label="o.label" />
      </el-select>
      <el-select v-model="form.quality_status" placeholder="状态" clearable>
        <el-option value="有效" label="有效" />
        <el-option value="待校核" label="待校核" />
      </el-select>
      <el-date-picker
        v-model="effectiveRange"
        type="datetimerange"
        start-placeholder="时效起"
        end-placeholder="时效止"
        value-format="YYYY-MM-DDTHH:mm:ss"
        class="span-2"
      />
      <div class="filter-actions">
        <el-button type="primary" native-type="submit">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </div>
    </form>

    <el-alert v-if="error" :title="error" type="error" :closable="false" class="records-alert" />

    <el-table v-loading="loading" :data="result.records" class="records-table clickable-rows" @row-click="r => openRecord(r.record_id)">
      <el-table-column label="业务编码" width="330">
        <template #default="{ row }"><span class="mono code-cell">{{ row.business_code }}</span></template>
      </el-table-column>
      <el-table-column label="地区" min-width="170">
        <template #default="{ row }"><span :title="row.region_name">{{ shortRegion(row.region_name) }}</span></template>
      </el-table-column>
      <el-table-column label="来源" prop="source_name" min-width="150" show-overflow-tooltip />
      <el-table-column label="灾情" min-width="170">
        <template #default="{ row }">{{ row.subtype_name }} · {{ row.indicator_name }}</template>
      </el-table-column>
      <el-table-column label="值" min-width="110">
        <template #default="{ row }"><strong>{{ valueText(row) }}</strong></template>
      </el-table-column>
      <el-table-column label="状态" width="130">
        <template #default="{ row }">
          <StatusTag :status="row.quality_status" />
          <el-tag v-if="row.archived" size="small" type="info" class="ml-6">归档</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="时效时间" width="180">
        <template #default="{ row }"><span class="num nowrap">{{ formatTime(row.effective_at) }}</span></template>
      </el-table-column>
      <template #empty>没有符合条件的记录</template>
    </el-table>

    <div class="table-foot">
      <span class="muted">共 {{ result.total }} 条</span>
      <el-pagination
        :current-page="page"
        :page-size="PAGE_SIZE"
        :total="result.total"
        layout="prev, pager, next"
        background
        @current-change="pushQuery"
      />
    </div>
  </section>
</template>

<style scoped>
.push-right { margin-left: auto; }
.records-alert { margin-top: 16px; }
.records-table { margin-top: 16px; }
.code-cell { font-size: 13px; white-space: nowrap; }
</style>
