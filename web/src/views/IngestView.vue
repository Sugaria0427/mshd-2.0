<script>
// 提供方密钥只留在内存：页面间切换保留，刷新或关闭标签页即清除。
let providerKeyMemory = "";
</script>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { ElMessage } from "element-plus";
import { api, apiForm, apiJson, catalog, formatBytes, formatTime, newBatchId } from "@/api";
import { hasRole } from "@/session";
import { notifyDataChanged, openRecord, ui } from "@/ui";
import PageHeader from "@/components/PageHeader.vue";
import StatusTag from "@/components/StatusTag.vue";
import ItemTable from "@/components/IngestView/ItemTable.vue";
import RepairDialog from "@/components/IngestView/RepairDialog.vue";

const PAGE_SIZE = 10;
const POLL_TIMES = 45;
const POLL_DELAY = 320;
const FILE_CODE = /^([0-9]{36})\./;
const ORIGIN_LABELS = { PROVIDER: "数据提供接口", ADMIN: "管理端导入" };

// 有效 + 程度/单位待校核 + 截断隔离
const MIXED_SAMPLE = [
  { line_no: 1, business_code: "632626200206202105220204001010302001", description: "500平方米" },
  { line_no: 2, business_code: "632626200206202105220204001010203002", description: "严重" },
  { line_no: 3, business_code: "632626200206202105220204001010203001", description: "500平方米" },
  { line_no: 4, business_code: "63262620020620210522020400101030200", description: "300平方米" },
];

const route = useRoute();
const isAdmin = computed(() => hasRole("ADMIN"));
const tabNames = computed(() => (isAdmin.value ? ["excel", "media", "api", "database"] : ["excel", "media", "api"]));
const activeTab = ref("excel");

let alive = true;
onBeforeUnmount(() => { alive = false; });

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));

// 受理后轮询批次终态；首个响应可能只是受理回执（无 items）。
async function waitForBatch(no, first, options) {
  let res = first;
  for (let i = 0; alive && i < POLL_TIMES && (res.status !== "已完成" || !Array.isArray(res.items)); i++) {
    await sleep(POLL_DELAY);
    res = await api("/ingest/requests/" + encodeURIComponent(no), options);
  }
  return res;
}

function summarize(no, res) {
  if (res.status !== "已完成") return { type: "info", text: `批次 ${no} 仍在处理，稍后在接入批次中查看` };
  const total = res.total_count || 0;
  const review = res.review_count || 0;
  const failed = res.failed_count || 0;
  const valid = Math.max(0, (res.success_count || 0) - review);
  const type = total && failed === total ? "error" : failed || review ? "warning" : "success";
  return { type, text: `批次 ${no}：共 ${total} 条，有效 ${valid}，待校核 ${review}，隔离 ${failed}` };
}

// ---------------------------------------------------------------------------
// 表格导入
// ---------------------------------------------------------------------------
const excel = reactive({ files: [], requestNo: newBatchId("WEB"), busy: false, result: null });

function pickExcel(_file, files) {
  excel.files = files.slice(-1);
}

async function submitExcel() {
  const file = excel.files[0]?.raw;
  const no = excel.requestNo.trim();
  if (!file) return ElMessage.warning("请选择表格文件");
  if (!no) return ElMessage.warning("请填写批次编号");
  excel.busy = true;
  excel.result = null;
  let accepted = false;
  try {
    const body = new FormData();
    body.set("request_no", no);
    body.set("file", file);
    const first = await apiForm("/ingest/requests/excel", body);
    accepted = true;
    const res = await waitForBatch(no, first);
    excel.result = { ...summarize(no, res), items: res.items || [] };
    excel.files = [];
    excel.requestNo = newBatchId("WEB");
  } catch (err) {
    excel.result = { type: "error", text: err.message, items: [] };
  } finally {
    excel.busy = false;
    if (accepted) notifyDataChanged();
  }
}

// ---------------------------------------------------------------------------
// 多媒体上传
// ---------------------------------------------------------------------------
const media = reactive({
  files: [],
  code: "",
  longitude: null,
  latitude: null,
  source: "",
  states: {},
  busy: false,
  result: null,
});

const mediaRows = computed(() => media.files.map(f => {
  const fromName = f.name.match(FILE_CODE)?.[1] || "";
  const code = media.files.length === 1 && media.code.trim() ? media.code.trim() : fromName;
  return {
    uid: f.uid,
    name: f.name,
    size: f.size,
    raw: f.raw,
    code,
    carrier: code.length === 36 ? catalog.carriers[code[29]] || code[29] : "",
    state: media.states[f.uid] || { kind: code ? "pending" : "invalid" },
  };
}));

watch(() => media.files.length, n => {
  if (n === 1) {
    const m = media.files[0].name.match(FILE_CODE);
    if (m) media.code = m[1];
  } else if (n > 1) {
    media.code = "";
  }
});

function removeMedia(uid) {
  media.files = media.files.filter(f => f.uid !== uid);
  delete media.states[uid];
}

function clearMedia() {
  media.files = [];
  media.states = {};
  media.result = null;
}

function fillMaduo() {
  Object.assign(media, { longitude: 98.21, latitude: 34.62, source: "青海玛多课程教学样例坐标" });
}

async function submitMedia() {
  if (!media.files.length) return ElMessage.warning("请选择媒体文件");
  const source = media.source.trim();
  const hasLon = media.longitude !== null && media.longitude !== undefined;
  const hasLat = media.latitude !== null && media.latitude !== undefined;
  const coords = {};
  if (hasLon || hasLat || source) {
    if (!hasLon || !hasLat || !source) return ElMessage.warning("经度、纬度与坐标来源须同时填写");
    Object.assign(coords, { longitude: media.longitude, latitude: media.latitude, coordinate_source: source });
  }
  const single = media.code.trim();
  if (media.files.length === 1 && single && !/^[0-9]{36}$/.test(single)) {
    return ElMessage.warning("业务编码须为 36 位数字");
  }
  const queue = mediaRows.value.filter(r => r.state.kind !== "done");
  if (!queue.length) return ElMessage.info("所选文件均已上传");

  media.busy = true;
  media.result = null;
  let ok = 0;
  let review = 0;
  let failed = 0;
  for (const row of queue) {
    if (!alive) break;
    if (!row.code) {
      failed++;
      media.states[row.uid] = { kind: "failed", message: "文件名不是 36 位编码" };
      continue;
    }
    media.states[row.uid] = { kind: "uploading" };
    try {
      const body = new FormData();
      body.set("file", row.raw);
      body.set("metadata", JSON.stringify({ business_code: row.code, ...coords }));
      const res = await apiForm("/media", body);
      if (res.result === "待校核") review++;
      else ok++;
      media.states[row.uid] = { kind: "done", ...res };
    } catch (err) {
      failed++;
      media.states[row.uid] = { kind: "failed", message: err.message };
    }
  }
  const type = failed ? (ok || review ? "warning" : "error") : review ? "warning" : "success";
  media.result = { type, text: `共 ${queue.length} 个文件：有效 ${ok}，待校核 ${review}，失败 ${failed}` };
  media.busy = false;
  if (ok || review) notifyDataChanged();
}

// ---------------------------------------------------------------------------
// 开放 JSON 接口
// ---------------------------------------------------------------------------
const openApi = reactive({ key: providerKeyMemory, requestNo: "", itemsText: "", busy: false, result: null });

watch(() => openApi.key, v => { providerKeyMemory = v; });

function loadMixedSample() {
  openApi.requestNo = newBatchId("API");
  openApi.itemsText = JSON.stringify(MIXED_SAMPLE, null, 2);
  openApi.result = null;
}

loadMixedSample();

async function submitApi() {
  const key = openApi.key.trim();
  const no = openApi.requestNo.trim();
  if (!key) return ElMessage.warning("请输入提供方密钥");
  if (!no) return ElMessage.warning("请填写请求编号");
  let items;
  try {
    items = JSON.parse(openApi.itemsText);
  } catch {
    return ElMessage.error("items 不是合法的 JSON");
  }
  if (!Array.isArray(items)) return ElMessage.error("items 须为 JSON 数组");

  openApi.busy = true;
  openApi.result = null;
  let accepted = false;
  try {
    const options = { headers: { "X-MSHD-Key": key }, skipAuth: true };
    const first = await apiJson("/ingest/requests", "POST", { request_no: no, items }, options);
    accepted = true;
    const res = await waitForBatch(no, first, options);
    openApi.result = { ...summarize(no, res), items: res.items || [] };
  } catch (err) {
    openApi.result = { type: "error", text: err.message, items: [] };
  } finally {
    openApi.busy = false;
    if (accepted) notifyDataChanged();
  }
}

// ---------------------------------------------------------------------------
// 数据库游标导入（仅管理员）
// ---------------------------------------------------------------------------
const db = reactive({ requestNo: newBatchId("DB"), afterId: 0, limit: 100, busy: false, result: null });

async function submitDatabase() {
  const no = db.requestNo.trim();
  if (!no) return ElMessage.warning("请填写请求编号");
  db.busy = true;
  db.result = null;
  let accepted = false;
  try {
    const res = await apiJson("/ingest/database", "POST", {
      request_no: no,
      after_id: db.afterId ?? 0,
      limit: db.limit ?? 100,
    });
    if (!res.count) {
      db.result = { type: "info", text: `没有新数据，游标仍为 ${res.next_after_id}`, items: [] };
      return;
    }
    accepted = true;
    db.afterId = res.next_after_id;
    db.requestNo = newBatchId("DB");
    const batch = await waitForBatch(no, res);
    const summary = summarize(no, batch);
    db.result = {
      type: summary.type,
      text: `读取 ${res.count} 条，下一游标 ${res.next_after_id}。${summary.text}`,
      items: batch.items || [],
    };
  } catch (err) {
    db.result = { type: "error", text: err.message, items: [] };
  } finally {
    db.busy = false;
    if (accepted) notifyDataChanged();
  }
}

// ---------------------------------------------------------------------------
// 异常队列与接入批次
// ---------------------------------------------------------------------------
const exceptions = ref([]);
const batches = ref([]);
const loadingBoard = ref(false);
const excPage = ref(1);
const batchPage = ref(1);
const repairing = ref(null);

const exceptionRows = computed(() => exceptions.value.map(e => {
  const orig = e.original || {};
  const out = e.outcome || {};
  const code = typeof orig.business_code === "string"
    ? orig.business_code
    : orig.business_code?.original_display || out.business_code || "—";
  const raw = orig.description || [orig.indicator_value, orig.unit].filter(Boolean).join(" ") || "—";
  return {
    key: `${e.request_no}/${e.line_no}`,
    entry: e,
    request_no: e.request_no,
    line_no: e.line_no,
    origin: ORIGIN_LABELS[e.origin] || e.origin,
    code,
    raw,
    result: out.result || "失败",
    errors: out.errors || [],
    record_id: out.record_id,
  };
}));

const pagedExceptions = computed(() => exceptionRows.value.slice((excPage.value - 1) * PAGE_SIZE, excPage.value * PAGE_SIZE));
const pagedBatches = computed(() => batches.value.slice((batchPage.value - 1) * PAGE_SIZE, batchPage.value * PAGE_SIZE));

function clampPage(page, total) {
  return Math.min(page, Math.max(1, Math.ceil(total / PAGE_SIZE)));
}

async function loadBoard() {
  loadingBoard.value = true;
  try {
    const [exc, list] = await Promise.all([api("/ingest/exceptions"), api("/ingest/requests?limit=50")]);
    exceptions.value = exc || [];
    batches.value = list || [];
    ui.exceptionCount = exceptions.value.length;
    excPage.value = clampPage(excPage.value, exceptions.value.length);
    batchPage.value = clampPage(batchPage.value, batches.value.length);
    if (inspect.no) openBatch(inspect.no, { silent: true });
  } catch (err) {
    ElMessage.error("加载接入批次与异常队列失败：" + err.message);
  } finally {
    loadingBoard.value = false;
  }
}

const inspect = reactive({ no: "", data: null, loading: false });
const detailRef = ref(null);

async function openBatch(no, { silent = false } = {}) {
  const switching = inspect.no !== no;
  inspect.no = no;
  if (switching) inspect.data = null;
  inspect.loading = true;
  if (!silent) nextTick(() => detailRef.value?.scrollIntoView({ behavior: "smooth", block: "nearest" }));
  try {
    const res = await api("/ingest/requests/" + encodeURIComponent(no));
    if (inspect.no === no) inspect.data = res;
  } catch (err) {
    if (!silent) ElMessage.error("读取批次明细失败：" + err.message);
  } finally {
    if (inspect.no === no) inspect.loading = false;
  }
}

function closeBatch() {
  Object.assign(inspect, { no: "", data: null, loading: false });
}

function batchRowClass({ row }) {
  return row.request_no === inspect.no ? "current-row" : "";
}

// ---------------------------------------------------------------------------
// 编码助手跳转预填：?tab=api&code=<36位>&desc=<描述>
// ---------------------------------------------------------------------------
function applyQuery() {
  if (route.name !== "ingest") return;
  const { tab, code, desc } = route.query;
  if (typeof tab === "string" && tabNames.value.includes(tab)) activeTab.value = tab;
  if (typeof code === "string" && code) {
    activeTab.value = "api";
    openApi.requestNo = newBatchId("API");
    openApi.itemsText = JSON.stringify(
      [{ line_no: 1, business_code: code, description: typeof desc === "string" ? desc : "" }],
      null,
      2,
    );
    openApi.result = null;
  }
}

watch(() => [route.query.tab, route.query.code, route.query.desc], applyQuery, { immediate: true });
watch(() => ui.dataVersion, loadBoard);
onMounted(loadBoard);
</script>

<template>
  <PageHeader>
    <el-button tag="a" href="/sample.csv" download="文字灾情样例.csv">下载样例 CSV</el-button>
    <el-button :loading="loadingBoard" @click="loadBoard">刷新</el-button>
  </PageHeader>

  <section class="panel">
    <el-tabs v-model="activeTab">
      <el-tab-pane label="表格导入" name="excel">
        <el-form label-position="top" class="form-grid" @submit.prevent="submitExcel">
          <el-form-item label="表格文件">
            <div class="file-pick">
              <el-upload
                v-model:file-list="excel.files"
                :auto-upload="false"
                :show-file-list="false"
                :on-change="pickExcel"
                :disabled="excel.busy"
                accept=".csv,.xls,.xlsx"
              >
                <el-button :disabled="excel.busy">选择文件</el-button>
              </el-upload>
              <span v-if="excel.files.length" class="file-name">{{ excel.files[0].name }}</span>
            </div>
          </el-form-item>
          <el-form-item label="批次编号" class="wide">
            <el-input v-model="excel.requestNo" maxlength="64" class="mono-input" />
          </el-form-item>
          <div class="form-actions full">
            <el-button type="primary" native-type="submit" :loading="excel.busy">导入并校验</el-button>
          </div>
        </el-form>
        <template v-if="excel.result">
          <el-alert :title="excel.result.text" :type="excel.result.type" :closable="false" class="result" />
          <ItemTable v-if="excel.result.items.length" :items="excel.result.items" class="result-table" />
        </template>
      </el-tab-pane>

      <el-tab-pane label="多媒体上传" name="media">
        <el-form label-position="top" class="form-grid" @submit.prevent="submitMedia">
          <el-form-item label="媒体文件">
            <div class="file-pick">
              <el-upload
                v-model:file-list="media.files"
                multiple
                :auto-upload="false"
                :show-file-list="false"
                :disabled="media.busy"
                accept=".jpg,.jpeg,.png,.gif,.mp3,.wav,.mp4,.txt"
              >
                <el-button :disabled="media.busy">选择文件</el-button>
              </el-upload>
              <el-button v-if="media.files.length" link :disabled="media.busy" @click="clearMedia">清空</el-button>
            </div>
          </el-form-item>
          <el-form-item label="业务编码" class="wide">
            <el-input
              v-model="media.code"
              maxlength="36"
              class="mono-input"
              :disabled="media.files.length > 1 || media.busy"
              :placeholder="media.files.length > 1 ? '取自各文件名' : ''"
            />
          </el-form-item>
          <el-form-item label="经度">
            <el-input-number v-model="media.longitude" :min="-180" :max="180" :controls="false" :value-on-clear="null" />
          </el-form-item>
          <el-form-item label="纬度">
            <el-input-number v-model="media.latitude" :min="-90" :max="90" :controls="false" :value-on-clear="null" />
          </el-form-item>
          <el-form-item label="坐标来源">
            <el-input v-model="media.source" maxlength="120" />
          </el-form-item>
          <div class="form-actions full">
            <el-button type="primary" native-type="submit" :loading="media.busy">上传并校验</el-button>
            <el-button :disabled="media.busy" @click="fillMaduo">玛多样例坐标</el-button>
          </div>
        </el-form>

        <el-alert v-if="media.result" :title="media.result.text" :type="media.result.type" :closable="false" class="result" />
        <el-table v-if="mediaRows.length" :data="mediaRows" row-key="uid" max-height="420" class="result-table">
          <el-table-column label="文件名" min-width="220">
            <template #default="{ row }">
              {{ row.name }}
              <span class="cell-sub">{{ formatBytes(row.size) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="业务编码" min-width="330">
            <template #default="{ row }">
              <span class="mono code">{{ row.code || "—" }}</span>
            </template>
          </el-table-column>
          <el-table-column label="载体" width="80">
            <template #default="{ row }">{{ row.carrier || "—" }}</template>
          </el-table-column>
          <el-table-column label="状态" min-width="200">
            <template #default="{ row }">
              <el-tag v-if="row.state.kind === 'invalid'" type="danger" size="small" disable-transitions>命名不规范</el-tag>
              <StatusTag v-else-if="row.state.kind === 'pending'" status="待上传" />
              <StatusTag v-else-if="row.state.kind === 'uploading'" status="上传中" />
              <template v-else-if="row.state.kind === 'done'">
                <StatusTag :status="row.state.result" />
                <el-button link type="primary" class="ml-6" @click="openRecord(row.state.record_id)">
                  #{{ row.state.record_id }} · v{{ row.state.version_no }}
                </el-button>
              </template>
              <template v-else>
                <StatusTag status="失败" />
                <span class="cell-sub">{{ row.state.message }}</span>
              </template>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="80">
            <template #default="{ row }">
              <el-button link :disabled="media.busy" @click="removeMedia(row.uid)">移除</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="开放接口" name="api">
        <el-form label-position="top" class="form-grid" @submit.prevent="submitApi">
          <el-form-item label="提供方密钥">
            <el-input v-model="openApi.key" type="password" show-password autocomplete="off" />
          </el-form-item>
          <el-form-item label="请求编号" class="wide">
            <el-input v-model="openApi.requestNo" maxlength="64" class="mono-input">
              <template #append>
                <el-button @click="openApi.requestNo = newBatchId('API')">换号</el-button>
              </template>
            </el-input>
          </el-form-item>
          <el-form-item label="items" class="full">
            <el-input v-model="openApi.itemsText" type="textarea" :rows="10" spellcheck="false" class="mono-input" />
          </el-form-item>
          <div class="form-actions full">
            <el-button type="primary" native-type="submit" :loading="openApi.busy">提交</el-button>
            <el-button :disabled="openApi.busy" @click="loadMixedSample">载入混合样例</el-button>
          </div>
        </el-form>
        <template v-if="openApi.result">
          <el-alert :title="openApi.result.text" :type="openApi.result.type" :closable="false" class="result" />
          <ItemTable v-if="openApi.result.items.length" :items="openApi.result.items" class="result-table" />
        </template>
      </el-tab-pane>

      <el-tab-pane v-if="isAdmin" label="数据库游标" name="database">
        <el-form label-position="top" class="form-grid" @submit.prevent="submitDatabase">
          <el-form-item label="请求编号">
            <el-input v-model="db.requestNo" maxlength="64" class="mono-input" />
          </el-form-item>
          <el-form-item label="起始游标">
            <el-input-number v-model="db.afterId" :min="0" :step="1" step-strictly controls-position="right" />
          </el-form-item>
          <el-form-item label="读取条数">
            <el-input-number v-model="db.limit" :min="1" :max="1000" :step="1" step-strictly controls-position="right" />
          </el-form-item>
          <div class="form-actions full">
            <el-button type="primary" native-type="submit" :loading="db.busy">从只读源导入</el-button>
          </div>
        </el-form>
        <template v-if="db.result">
          <el-alert :title="db.result.text" :type="db.result.type" :closable="false" class="result" />
          <ItemTable v-if="db.result.items.length" :items="db.result.items" class="result-table" />
        </template>
      </el-tab-pane>
    </el-tabs>
  </section>

  <section class="panel">
    <h2>异常队列</h2>
    <el-table v-loading="loadingBoard" :data="pagedExceptions" row-key="key" empty-text="暂无待处理异常">
      <el-table-column label="批次 / 行号" min-width="230">
        <template #default="{ row }">
          <span class="mono">{{ row.request_no }}</span>
          <span class="cell-sub">第 {{ row.line_no }} 行 · {{ row.origin }}</span>
        </template>
      </el-table-column>
      <el-table-column label="原始编码" min-width="330">
        <template #default="{ row }">
          <span class="mono code">{{ row.code }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="raw" label="原始录入" min-width="120" />
      <el-table-column label="状态" width="96">
        <template #default="{ row }">
          <StatusTag :status="row.result" />
        </template>
      </el-table-column>
      <el-table-column label="原因" min-width="220">
        <template #default="{ row }">
          <div v-for="(e, i) in row.errors" :key="i">
            <span class="seg-name mono">{{ e.segment }}</span>{{ e.reason }}
          </div>
          <span v-if="!row.errors.length" class="muted">—</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="128" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="repairing = row.entry">补正</el-button>
          <el-button v-if="row.record_id" link @click="openRecord(row.record_id)">记录</el-button>
        </template>
      </el-table-column>
    </el-table>
    <div v-if="exceptionRows.length > PAGE_SIZE" class="table-foot">
      <span class="muted">共 {{ exceptionRows.length }} 条</span>
      <el-pagination v-model:current-page="excPage" :page-size="PAGE_SIZE" :total="exceptionRows.length" layout="prev, pager, next" />
    </div>
  </section>

  <section class="panel">
    <h2>接入批次</h2>
    <el-table v-loading="loadingBoard" :data="pagedBatches" row-key="request_no" :row-class-name="batchRowClass" empty-text="暂无接入批次">
      <el-table-column label="请求编号" min-width="240">
        <template #default="{ row }">
          <span class="mono">{{ row.request_no }}</span>
        </template>
      </el-table-column>
      <el-table-column label="通道" width="120">
        <template #default="{ row }">{{ ORIGIN_LABELS[row.owner] || row.owner }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <StatusTag :status="row.status" />
        </template>
      </el-table-column>
      <el-table-column prop="total_count" label="总数" width="80" align="right" class-name="num" />
      <el-table-column label="有效" width="80" align="right" class-name="num">
        <template #default="{ row }">{{ Math.max(0, (row.success_count || 0) - (row.review_count || 0)) }}</template>
      </el-table-column>
      <el-table-column label="待校核" width="80" align="right" class-name="num">
        <template #default="{ row }">{{ row.review_count || 0 }}</template>
      </el-table-column>
      <el-table-column label="隔离" width="80" align="right" class-name="num">
        <template #default="{ row }">{{ row.failed_count || 0 }}</template>
      </el-table-column>
      <el-table-column label="接收时间" width="170">
        <template #default="{ row }">{{ formatTime(row.received_at) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="90" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openBatch(row.request_no)">明细</el-button>
        </template>
      </el-table-column>
    </el-table>
    <div v-if="batches.length > PAGE_SIZE" class="table-foot">
      <span class="muted">共 {{ batches.length }} 个批次</span>
      <el-pagination v-model:current-page="batchPage" :page-size="PAGE_SIZE" :total="batches.length" layout="prev, pager, next" />
    </div>

    <div v-if="inspect.no" ref="detailRef">
      <el-divider />
      <div class="panel-head">
        <h2 class="mono">{{ inspect.no }}</h2>
        <el-button link @click="closeBatch">收起</el-button>
      </div>
      <div v-loading="inspect.loading">
        <ItemTable :items="inspect.data?.items || []" />
      </div>
    </div>
  </section>

  <RepairDialog v-model="repairing" @repaired="notifyDataChanged" />
</template>

<style scoped>
.code { white-space: nowrap; }

.form-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  column-gap: 16px;
}

.form-grid .wide { grid-column: span 2; }
.form-grid .full { grid-column: 1 / -1; }
.form-grid .el-input-number { width: 100%; }
.form-grid :deep(.el-input-number .el-input__inner) { text-align: left; }

.file-pick {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.file-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mono-input :deep(input),
.mono-input :deep(textarea) {
  font-family: var(--mono);
  font-size: 12px;
}

.result { margin-top: 18px; }
.result-table { margin-top: 12px; }

.seg-name {
  margin-right: 6px;
  color: var(--el-color-danger);
  font-size: 12px;
}

a.el-button { text-decoration: none; }

@media (max-width: 1100px) {
  .form-grid { grid-template-columns: minmax(0, 1fr); }
  .form-grid .wide { grid-column: auto; }
}
</style>
