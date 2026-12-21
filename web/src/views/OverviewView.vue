<script setup>
import { computed, onMounted, ref, watch } from "vue";
import { useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import { api, shortRegion, valueText } from "@/api";
import { CATEGORICAL } from "@/charts/echarts";
import DayColumns from "@/charts/figures/DayColumns.vue";
import FigureTile from "@/charts/figures/FigureTile.vue";
import ProvinceGrid from "@/charts/figures/ProvinceGrid.vue";
import RankBars from "@/charts/figures/RankBars.vue";
import SegmentBar from "@/charts/figures/SegmentBar.vue";
import TrackMeter from "@/charts/figures/TrackMeter.vue";
import { OCHRE } from "@/charts/figures/motion";
import PageHeader from "@/components/PageHeader.vue";
import StatusTag from "@/components/StatusTag.vue";
import { hasRole } from "@/session";
import { openRecord, ui } from "@/ui";

const router = useRouter();
const mode = ref("all");
const ov = ref(null);
const provinces = ref([]);
const loading = ref(false);
const isEditor = computed(() => hasRole("ADMIN", "MANAGER"));

async function load() {
  loading.value = true;
  try {
    const [overview, map] = await Promise.all([
      api("/overview?mode=" + mode.value),
      api("/map?mode=" + mode.value),
    ]);
    ov.value = overview;
    provinces.value = map.province_summary || [];
    if (isEditor.value) ui.exceptionCount = overview.exception_count ?? 0;
  } catch (err) {
    ElMessage.error("加载态势总览失败：" + err.message);
  } finally {
    loading.value = false;
  }
}

const total = computed(() => ov.value?.total_count ?? 0);
const reviewShare = computed(() => (total.value ? Math.round(((ov.value?.review_count ?? 0) / total.value) * 100) : 0));

const majors = computed(() => [...(ov.value?.by_major || [])]
  .sort((a, b) => a.major_code.localeCompare(b.major_code))
  .map(r => ({ key: r.major_code, label: r.major_name, value: r.count, color: CATEGORICAL[Number(r.major_code) - 1] || CATEGORICAL[0] })));

const sources = computed(() => (ov.value?.by_source || []).map(s => ({ key: s.source_code, label: s.source_name, value: s.count })));

function toRecords(query) {
  router.push({ name: "records", query: { ...query, mode: mode.value === "all" ? undefined : mode.value } });
}

onMounted(load);
watch(mode, load);
watch(() => ui.dataVersion, load);
</script>

<template>
  <PageHeader>
    <el-segmented v-model="mode" :options="[{ label: '全部', value: 'all' }, { label: '实时窗口', value: 'live' }]" />
    <el-button v-if="isEditor && ov?.exception_count" class="alert-pill" @click="router.push({ name: 'ingest' })">
      {{ ov.exception_count }} 行异常待处理
    </el-button>
    <el-button v-if="isEditor" type="primary" @click="router.push({ name: 'ingest' })">导入灾情</el-button>
  </PageHeader>

  <div v-loading="loading && !ov">
    <div class="figures">
      <FigureTile tag="01 · 有效记录" :value="ov?.valid_count ?? 0" unit="条" link @open="toRecords({ quality_status: '有效' })">
        <DayColumns v-if="ov?.by_day?.length" :days="ov.by_day" />
      </FigureTile>
      <FigureTile tag="02 · 待校核" :value="ov?.review_count ?? 0" unit="条" tone="caution" link @open="toRecords({ quality_status: '待校核' })">
        <TrackMeter :value="ov?.review_count ?? 0" :total="total" :color="OCHRE" :chip="`占 ${reviewShare}%`" unit="条" />
      </FigureTile>
      <FigureTile tag="03 · 坐标点位" :value="ov?.mapped_count ?? 0" unit="个" link @open="router.push({ name: 'map' })">
        <TrackMeter :value="ov?.mapped_count ?? 0" :total="total" :chip="`${ov?.mapped_count ?? 0} / ${total}`" unit="条" />
      </FigureTile>
      <FigureTile tag="04 · 覆盖省份" :value="ov?.province_count ?? 0" unit="个">
        <ProvinceGrid :summary="provinces" @select="code => toRecords({ region_prefix: code })" />
      </FigureTile>
    </div>

    <div class="grid grid-2">
      <section class="panel">
        <h2>灾情构成</h2>
        <SegmentBar v-if="majors.length" :segments="majors" @select="s => toRecords({ major_code: s.key, quality_status: '有效' })" />
        <el-empty v-else :image-size="64" description="暂无有效记录" />
      </section>
      <section class="panel">
        <h2>数据来源</h2>
        <RankBars v-if="sources.length" :items="sources" unit="条" @select="s => toRecords({ source_code: s.key })" />
        <el-empty v-else :image-size="64" description="暂无记录" />
      </section>
    </div>

    <section class="panel">
      <div class="panel-head">
        <h2>最新记录</h2>
        <el-button link type="primary" @click="router.push({ name: 'records' })">全部记录</el-button>
      </div>
      <el-table :data="ov?.latest_records || []" class="clickable-rows" @row-click="r => openRecord(r.record_id)">
        <el-table-column label="地区" min-width="180">
          <template #default="{ row }"><span :title="row.region_name">{{ shortRegion(row.region_name) || row.region_code }}</span></template>
        </el-table-column>
        <el-table-column label="来源" prop="source_name" min-width="160" show-overflow-tooltip />
        <el-table-column label="灾情" min-width="180">
          <template #default="{ row }">{{ row.subtype_name }} · {{ row.indicator_name }}</template>
        </el-table-column>
        <el-table-column label="值" min-width="110">
          <template #default="{ row }"><strong>{{ valueText(row) }}</strong></template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }"><StatusTag :status="row.quality_status" /></template>
        </el-table-column>
        <template #empty>暂无记录</template>
      </el-table>
    </section>
  </div>
</template>

<style scoped>
.figures {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
  margin-bottom: 20px;
}
.alert-pill.el-button:not(.is-link):not(.is-text) {
  --el-button-text-color: var(--alert);
  --el-button-border-color: rgba(181, 69, 47, 0.35);
  --el-button-hover-text-color: var(--alert);
  --el-button-hover-border-color: var(--alert);
  --el-button-hover-bg-color: rgba(181, 69, 47, 0.05);
}
@media (max-width: 1100px) { .figures { grid-template-columns: minmax(0, 1fr); } }
</style>
