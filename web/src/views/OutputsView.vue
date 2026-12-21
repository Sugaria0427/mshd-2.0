<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import {
  api, apiJson, catalog, downloadText, fetchBlob, formatTime, majorName, newBatchId,
  sourceName, subtypeLabel, valueText,
} from "@/api";
import { session } from "@/session";
import PageHeader from "@/components/PageHeader.vue";
import RegionField from "@/components/RegionField.vue";
import StatusTag from "@/components/StatusTag.vue";

const MODES = [
  { label: "全部", value: "all" },
  { label: "实时", value: "live" },
  { label: "归档", value: "archive" },
];
const MODE_LABELS = Object.fromEntries(MODES.map(m => [m.value, m.label]));
const QUALITIES = [
  { label: "有效", value: "有效" },
  { label: "待校核", value: "待校核" },
  { label: "全部", value: "ALL" },
];
const FILTER_KEYS = ["region_prefix", "source_code", "carrier_code", "disaster_type_code"];
const PAGE_SIZE = 20;

// ---------- 请求列表与详情 ----------
const requests = ref([]);
const listLoading = ref(false);
const activeNo = ref("");
const detail = ref(null);
const detailLoading = ref(false);
const busy = ref("");

function criteriaText(criteria) {
  const f = criteria?.filter || {};
  const parts = [MODE_LABELS[f.mode] || f.mode || "实时"];
  if (f.quality_status) parts.push(f.quality_status);
  if (f.region_prefix) parts.push(f.region_prefix);
  if (f.event_id) parts.push(f.event_id);
  if (f.source_code) parts.push(sourceName(f.source_code));
  if (f.carrier_code) parts.push(catalog.carriers[f.carrier_code] || f.carrier_code);
  if (f.disaster_type_code) parts.push(subtypeLabel(f.disaster_type_code));
  if (f.indicator_code) parts.push("指标 " + f.indicator_code);
  return parts.join(" · ");
}

async function loadList() {
  listLoading.value = true;
  try {
    requests.value = (await api("/outputs?limit=50")) || [];
    if (!activeNo.value && requests.value.length) selectRequest(requests.value[0].request_no);
  } catch (err) {
    ElMessage.error("加载输出请求失败：" + err.message);
  } finally {
    listLoading.value = false;
  }
}

async function loadDetail(no) {
  detailLoading.value = true;
  try {
    const data = await api("/outputs/" + encodeURIComponent(no));
    if (activeNo.value === no) detail.value = data;
  } catch (err) {
    if (activeNo.value === no) detail.value = null;
    ElMessage.error(err.message);
  } finally {
    detailLoading.value = false;
  }
}

function selectRequest(no) {
  if (!no || (no === activeNo.value && detail.value)) return;
  activeNo.value = no;
  detail.value = null;
  closePayload();
  loadDetail(no);
}

function refresh() {
  loadList();
  if (activeNo.value) loadDetail(activeNo.value);
}

function batchPath(no, batchNo) {
  return `/outputs/${encodeURIComponent(no)}/batches/${batchNo}`;
}

async function fetchBatch(b) {
  const no = activeNo.value;
  busy.value = `${b.batch_no}:fetch`;
  try {
    const data = await api(batchPath(no, b.batch_no));
    if (activeNo.value !== no) return;
    closeMedia();
    payload.value = { requestNo: no, batchNo: b.batch_no, data };
    payloadPage.value = 1;
    ElMessage.success(`第 ${b.batch_no} 批 · ${data.record_count} 条`);
    loadDetail(no);
    loadList();
  } catch (err) {
    ElMessage.error(err.message);
    loadDetail(no);
  } finally {
    busy.value = "";
  }
}

const OP_DONE = { ack: "已确认", fail: "已标记失败", retry: "已重置为 READY" };

async function transition(b, op) {
  const no = activeNo.value;
  let body = {};
  if (op === "fail") {
    try {
      const { value } = await ElMessageBox.prompt("", `第 ${b.batch_no} 批标记失败`, {
        inputPlaceholder: "失败原因",
        inputValidator: v => (!!v && !!v.trim() && v.trim().length <= 240) || "请填写原因（不超过 240 字）",
        confirmButtonText: "标记失败",
        cancelButtonText: "取消",
      });
      body = { reason: value.trim() };
    } catch {
      return;
    }
  }
  busy.value = `${b.batch_no}:${op}`;
  try {
    const data = await apiJson(`${batchPath(no, b.batch_no)}/${op}`, "POST", body);
    if (activeNo.value === no) detail.value = data;
    ElMessage.success(`第 ${b.batch_no} 批${OP_DONE[op]}`);
    loadList();
  } catch (err) {
    ElMessage.error(err.message);
    loadDetail(no);
  } finally {
    busy.value = "";
  }
}

// ---------- 拉取结果 ----------
const payload = ref(null);
const payloadPage = ref(1);
const payloadRows = computed(() => {
  const all = payload.value?.data.records || [];
  const start = (payloadPage.value - 1) * PAGE_SIZE;
  return all.slice(start, start + PAGE_SIZE);
});

function closePayload() {
  closeMedia();
  payload.value = null;
}

function downloadPayload() {
  const { requestNo, batchNo, data } = payload.value;
  downloadText(JSON.stringify(data, null, 2), `MSHD2.0-${requestNo}-batch-${batchNo}.json`, "application/json;charset=utf-8");
}

// ---------- 授权载体预览 ----------
const media = reactive({ open: false, name: "", ref: "", url: "", type: "", text: "", error: "", loading: false });
let mediaSeq = 0;

const mediaKind = computed(() => {
  const t = media.type;
  if (t.startsWith("image/")) return "image";
  if (t.startsWith("audio/")) return "audio";
  if (t.startsWith("video/")) return "video";
  if (media.text) return "text";
  return media.url ? "file" : "";
});

function releaseMedia() {
  mediaSeq++;
  if (media.url) URL.revokeObjectURL(media.url);
  Object.assign(media, { url: "", type: "", text: "", error: "", loading: false });
}

function closeMedia() {
  media.open = false;
  releaseMedia();
}

function onMediaClosed() {
  if (!media.open) releaseMedia();
}

async function previewMedia(record) {
  releaseMedia();
  const seq = mediaSeq;
  Object.assign(media, { open: true, name: record.media_name || record.media_ref, ref: record.media_ref, loading: true });
  try {
    const blob = await fetchBlob(record.media_ref);
    if (seq !== mediaSeq) return;
    const type = blob.type || "";
    if (type.startsWith("text/") || type.includes("json")) {
      const text = await blob.text();
      if (seq !== mediaSeq) return;
      media.text = text;
    } else {
      media.url = URL.createObjectURL(blob);
    }
    media.type = type;
  } catch (err) {
    if (seq === mediaSeq) media.error = err.message;
  } finally {
    if (seq === mediaSeq) media.loading = false;
  }
}

// ---------- 新建快照 ----------
const createOpen = ref(false);
const creating = ref(false);
const formRef = ref();
const form = reactive(blankForm());
const rules = {
  request_no: [
    { required: true, message: "请输入请求编号", trigger: "blur" },
    { pattern: /^[A-Za-z0-9_-][A-Za-z0-9._-]{0,63}$/, message: "字母、数字、. _ -，不超过 64 位", trigger: "blur" },
  ],
  receiver: [{ max: 100, message: "不超过 100 字", trigger: "blur" }],
};

function blankForm() {
  return {
    request_no: newBatchId("OUT"),
    mode: "all",
    quality_status: "有效",
    region_prefix: "",
    source_code: "",
    carrier_code: "",
    disaster_type_code: "",
    receiver: "",
  };
}

const sourceOptions = computed(() => Object.entries(catalog.sources).map(([code, name]) => ({ code, name })));
const carrierOptions = computed(() => Object.entries(catalog.carriers).map(([code, name]) => ({ code, name })));
const subtypeGroups = computed(() =>
  Object.entries(catalog.subtypes).map(([major, items]) => ({ major, label: majorName(major), items })),
);

function openCreate() {
  createOpen.value = true;
}

async function submitCreate() {
  try {
    await formRef.value.validate();
  } catch {
    return;
  }
  const filter = { mode: form.mode };
  if (form.quality_status !== "ALL") filter.quality_status = form.quality_status;
  for (const k of FILTER_KEYS) {
    const v = String(form[k] ?? "").trim();
    if (v) filter[k] = v;
  }
  const body = { request_no: form.request_no.trim(), filter };
  if (form.receiver.trim()) body.receiver = form.receiver.trim();
  creating.value = true;
  try {
    const res = await apiJson("/outputs", "POST", body);
    ElMessage.success(`${res.request_no} 已冻结 ${res.total_count} 条`);
    createOpen.value = false;
    Object.assign(form, blankForm());
    closePayload();
    activeNo.value = res.request_no;
    detail.value = res;
    loadList();
  } catch (err) {
    ElMessage.error(err.message);
  } finally {
    creating.value = false;
  }
}

onMounted(loadList);
onBeforeUnmount(releaseMedia);
</script>

<template>
  <PageHeader>
    <el-button @click="refresh">刷新</el-button>
    <el-button type="primary" @click="openCreate">新建快照</el-button>
  </PageHeader>

  <section class="panel">
    <h2>输出请求</h2>
    <el-table
      v-loading="listLoading"
      :data="requests"
      row-key="request_no"
      :current-row-key="activeNo"
      highlight-current-row
      max-height="360"
      empty-text="暂无输出请求"
      class="clickable"
      @row-click="row => selectRequest(row.request_no)"
    >
      <el-table-column label="请求编号" min-width="220">
        <template #default="{ row }"><span class="mono">{{ row.request_no }}</span></template>
      </el-table-column>
      <el-table-column label="接收方" min-width="140">
        <template #default="{ row }">{{ row.criteria?.receiver || "—" }}</template>
      </el-table-column>
      <el-table-column label="筛选条件" min-width="220">
        <template #default="{ row }">{{ criteriaText(row.criteria) }}</template>
      </el-table-column>
      <el-table-column label="记录" width="90" align="right">
        <template #default="{ row }"><span class="num">{{ row.total_count }}</span></template>
      </el-table-column>
      <el-table-column label="已确认" width="120">
        <template #default="{ row }">
          <span class="num">{{ row.acknowledged_batches }}/{{ row.batch_count }}</span>
          <el-tag v-if="row.failed_batches" type="danger" size="small" class="ml-6" disable-transitions>{{ row.failed_batches }} 失败</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="创建时间" width="170">
        <template #default="{ row }">{{ formatTime(row.created_at) }}</template>
      </el-table-column>
    </el-table>
  </section>

  <section v-if="activeNo" v-loading="detailLoading" class="panel">
    <div class="panel-head">
      <h2 class="mono">{{ activeNo }}</h2>
      <span v-if="detail" class="muted num">{{ detail.total_count }} 条 · {{ detail.batches.length }} 批</span>
    </div>
    <el-table :data="detail?.batches || []" empty-text="无匹配记录">
      <el-table-column label="批次" width="80">
        <template #default="{ row }"><span class="num">{{ row.batch_no }}</span></template>
      </el-table-column>
      <el-table-column label="记录" width="80" align="right">
        <template #default="{ row }"><span class="num">{{ row.item_count }}</span></template>
      </el-table-column>
      <el-table-column label="状态" width="140">
        <template #default="{ row }"><StatusTag :status="row.state" /></template>
      </el-table-column>
      <el-table-column label="尝试" width="70" align="right">
        <template #default="{ row }"><span class="num">{{ row.attempts }}</span></template>
      </el-table-column>
      <el-table-column label="发送时间" width="170">
        <template #default="{ row }">{{ formatTime(row.sent_at) }}</template>
      </el-table-column>
      <el-table-column label="失败原因" min-width="160">
        <template #default="{ row }">{{ row.failure_reason || "—" }}</template>
      </el-table-column>
      <el-table-column label="" width="250" align="right">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            :disabled="row.state === 'FAILED' || !!busy"
            :loading="busy === `${row.batch_no}:fetch`"
            @click="fetchBatch(row)"
          >{{ row.state === "READY" ? "拉取" : "查看" }}</el-button>
          <el-button
            link
            type="primary"
            :disabled="row.state !== 'SENT' || !!busy"
            :loading="busy === `${row.batch_no}:ack`"
            @click="transition(row, 'ack')"
          >确认</el-button>
          <el-button
            link
            type="danger"
            :disabled="row.state !== 'SENT' || !!busy"
            :loading="busy === `${row.batch_no}:fail`"
            @click="transition(row, 'fail')"
          >标记失败</el-button>
          <el-button
            link
            type="primary"
            :disabled="row.state !== 'FAILED' || !!busy"
            :loading="busy === `${row.batch_no}:retry`"
            @click="transition(row, 'retry')"
          >重试</el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>

  <section v-if="payload" class="panel">
    <div class="panel-head">
      <h2>第 {{ payload.batchNo }} 批 · {{ payload.data.record_count }} 条</h2>
      <div class="form-actions">
        <el-button size="small" @click="downloadPayload">下载 JSON</el-button>
        <el-button size="small" @click="closePayload">收起</el-button>
      </div>
    </div>
    <el-table :data="payloadRows" empty-text="本批无记录">
      <el-table-column label="记录" min-width="320">
        <template #default="{ row }">
          <span class="mono">{{ row.business_code }}</span>
          <span class="cell-sub">{{ row.region_name }}</span>
        </template>
      </el-table-column>
      <el-table-column label="类别 / 指标" min-width="180">
        <template #default="{ row }">
          {{ row.major_name ? `${row.major_name} · ${row.subtype_name}` : row.subtype_name }}
          <span class="cell-sub">{{ row.indicator_name }}</span>
        </template>
      </el-table-column>
      <el-table-column label="值" min-width="120">
        <template #default="{ row }">
          {{ valueText(row) }}
          <span class="cell-sub">v{{ row.version_no }}</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }"><StatusTag :status="row.quality_status" /></template>
      </el-table-column>
      <el-table-column label="载体" width="130">
        <template #default="{ row }">
          <el-button v-if="row.media_ref" link type="primary" @click="previewMedia(row)">{{ row.carrier_name || "预览" }}</el-button>
          <span v-else>{{ row.carrier_name || "—" }}</span>
        </template>
      </el-table-column>
    </el-table>
    <div v-if="payload.data.records.length > PAGE_SIZE" class="table-foot">
      <span />
      <el-pagination
        v-model:current-page="payloadPage"
        :page-size="PAGE_SIZE"
        :total="payload.data.records.length"
        layout="prev, pager, next"
      />
    </div>
  </section>

  <el-dialog v-model="media.open" :title="media.name" width="720px" @closed="onMediaClosed">
    <div v-loading="media.loading" class="media-stage">
      <el-alert v-if="media.error" :title="media.error" type="error" :closable="false" />
      <img v-else-if="mediaKind === 'image'" :src="media.url" alt="">
      <audio v-else-if="mediaKind === 'audio'" :src="media.url" controls />
      <video v-else-if="mediaKind === 'video'" :src="media.url" controls />
      <pre v-else-if="mediaKind === 'text'" class="code-block">{{ media.text }}</pre>
      <a v-else-if="mediaKind === 'file'" :href="media.url" :download="media.name">
        <el-button>下载</el-button>
      </a>
    </div>
    <template #footer>
      <span class="mono muted media-ref">{{ media.ref }}</span>
    </template>
  </el-dialog>

  <el-dialog v-model="createOpen" title="新建快照" width="640px">
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" class="create-form" @submit.prevent="submitCreate">
      <el-form-item label="请求编号" prop="request_no" class="span-2">
        <el-input v-model="form.request_no" maxlength="64" class="mono" />
      </el-form-item>
      <el-form-item label="范围">
        <el-segmented v-model="form.mode" :options="MODES" />
      </el-form-item>
      <el-form-item label="数据状态">
        <el-segmented v-model="form.quality_status" :options="QUALITIES" />
      </el-form-item>
      <el-form-item label="地区">
        <RegionField v-model="form.region_prefix" placeholder="全部" />
      </el-form-item>
      <el-form-item label="来源">
        <el-select v-model="form.source_code" placeholder="全部" filterable clearable>
          <el-option v-for="s in sourceOptions" :key="s.code" :value="s.code" :label="`${s.code} ${s.name}`" />
        </el-select>
      </el-form-item>
      <el-form-item label="载体">
        <el-select v-model="form.carrier_code" placeholder="全部" clearable>
          <el-option v-for="c in carrierOptions" :key="c.code" :value="c.code" :label="`${c.code} ${c.name}`" />
        </el-select>
      </el-form-item>
      <el-form-item label="灾情类别">
        <el-select v-model="form.disaster_type_code" placeholder="全部" filterable clearable>
          <el-option-group v-for="g in subtypeGroups" :key="g.major" :label="g.label">
            <el-option v-for="s in g.items" :key="s.code" :value="s.code" :label="`${s.code} ${s.name}`" />
          </el-option-group>
        </el-select>
      </el-form-item>
      <el-form-item label="接收方" prop="receiver" class="span-2">
        <el-input v-model="form.receiver" maxlength="100" :placeholder="session.username" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="createOpen = false">取消</el-button>
      <el-button type="primary" :loading="creating" @click="submitCreate">创建</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.create-form {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  column-gap: 16px;
}

.create-form :deep(.el-select),
.create-form :deep(.el-segmented) { width: 100%; }

.media-ref {
  display: block;
  text-align: left;
  font-size: 12px;
  word-break: break-all;
}
</style>
