<script setup>
import { onMounted, reactive, ref } from "vue";
import { ElMessage } from "element-plus";
import PageHeader from "@/components/PageHeader.vue";
import StatusTag from "@/components/StatusTag.vue";
import { api, downloadFile, formatTime, query } from "@/api";

const ACTIONS = {
  LOGIN_OK: "登录成功",
  LOGIN_FAILED: "登录失败",
  ACCESS_DENIED: "越权拒绝",
  INGEST_SUBMIT: "批次接入",
  INGEST_REPAIR: "异常补正",
  RECORD_CORRECT: "授权纠错",
  RECORD_EXPORT: "解码导出",
  MEDIA_UPLOAD: "媒体上传",
  MEDIA_ACCESS: "媒体读取",
  ARCHIVE: "归档",
  ARCHIVE_RESTORE: "归档恢复",
  OUTPUT_SNAPSHOT: "输出快照",
  OUTPUT_ACK: "输出确认",
  OUTPUT_FAIL: "输出失败",
  OUTPUT_RETRY: "输出重试",
  ACCOUNT: "账户权限变更",
  LIVE_WINDOW: "时效窗口变更",
  DICT_RELEASE: "字典发布",
  DICT_ROLLBACK: "字典回退",
  BACKUP_CREATE: "创建备份",
  BACKUP_FAILED: "备份失败",
  BACKUP_VERIFY: "备份核验",
  RESTORE_RUN: "受控恢复",
  RESTORE_FAILED: "恢复中止",
  AUDIT_EXPORT: "审计导出",
};
const RESULTS = { SUCCESS: "成功", FAILED: "失败", DENIED: "拒绝" };
const DANGER_ACTIONS = ["ACCESS_DENIED", "LOGIN_FAILED"];

const DEFAULT_TIME = [new Date(2000, 0, 1, 0, 0, 0), new Date(2000, 0, 1, 23, 59, 59)];

const actionLabel = code => ACTIONS[code] || code;

const EMPTY = { actor: "", action: "", result: "", request_no: "", subject: "", range: null };
const filters = reactive({ ...EMPTY });
const applied = ref({ ...EMPTY });

const items = ref([]);
const counts = ref([]);
const total = ref(0);
const page = ref(1);
const size = ref(20);
const loading = ref(false);
const exporting = ref(false);

function params(source) {
  const [from, to] = source.range || [];
  return {
    actor: source.actor,
    action: source.action,
    result: source.result,
    request_no: source.request_no,
    subject: source.subject,
    from,
    to,
  };
}

async function load(target = page.value) {
  loading.value = true;
  try {
    const data = await api("/audit/events" + query({ ...params(applied.value), page: target, size: size.value }));
    items.value = data.items || [];
    counts.value = (data.action_counts || []).slice(0, 10);
    total.value = data.total || 0;
    page.value = data.page || target;
  } catch (err) {
    ElMessage.error("加载审计日志失败：" + err.message);
  } finally {
    loading.value = false;
  }
}

function search() {
  applied.value = { ...filters };
  load(1);
}

function reset() {
  Object.assign(filters, EMPTY);
  search();
}

function toggleAction(code) {
  filters.action = filters.action === code ? "" : code;
  search();
}

function onSizeChange() {
  load(1);
}

async function exportCsv() {
  exporting.value = true;
  try {
    await downloadFile("/audit/events/export" + query(params(applied.value)), "MSHD2.0-审计日志.csv");
    ElMessage.success("已开始下载");
  } catch (err) {
    ElMessage.error(err.message);
  } finally {
    exporting.value = false;
  }
}

function detailText(detail) {
  if (detail == null) return "—";
  if (typeof detail === "object" && !Object.keys(detail).length) return "—";
  return typeof detail === "string" ? detail : JSON.stringify(detail);
}

onMounted(() => load(1));
</script>

<template>
  <PageHeader>
    <el-button :loading="exporting" @click="exportCsv">导出 CSV</el-button>
    <el-button @click="load()">刷新</el-button>
  </PageHeader>

  <section class="panel">
    <form class="filters audit-filters" @submit.prevent="search">
      <el-input v-model="filters.actor" maxlength="40" placeholder="操作者" clearable />
      <el-select v-model="filters.action" placeholder="动作" filterable clearable>
        <el-option v-for="(label, code) in ACTIONS" :key="code" :value="code" :label="label">
          <span>{{ label }}</span>
          <span class="option-code">{{ code }}</span>
        </el-option>
      </el-select>
      <el-select v-model="filters.result" placeholder="结果" clearable>
        <el-option v-for="(label, code) in RESULTS" :key="code" :value="code" :label="label" />
      </el-select>
      <el-input v-model="filters.request_no" maxlength="64" placeholder="请求编号" clearable />
      <el-input v-model="filters.subject" maxlength="80" placeholder="对象" clearable />
      <el-date-picker
        v-model="filters.range"
        class="span-2"
        type="datetimerange"
        value-format="YYYY-MM-DDTHH:mm:ss"
        format="YYYY-MM-DD HH:mm"
        :default-time="DEFAULT_TIME"
        start-placeholder="起始时间"
        end-placeholder="截止时间"
      />
      <div class="filter-actions">
        <el-button type="primary" native-type="submit">检索</el-button>
        <el-button @click="reset">重置</el-button>
      </div>
    </form>

    <div v-if="counts.length" class="counts">
      <el-check-tag
        v-for="c in counts"
        :key="c.action"
        :checked="applied.action === c.action"
        @change="toggleAction(c.action)"
      >
        {{ actionLabel(c.action) }}<span class="count num">{{ c.count }}</span>
      </el-check-tag>
    </div>

    <el-table v-loading="loading" :data="items" empty-text="没有符合条件的记录" class="audit-table">
      <el-table-column label="编号" width="80">
        <template #default="{ row }"><span class="num">#{{ row.log_id }}</span></template>
      </el-table-column>
      <el-table-column label="时间" width="170">
        <template #default="{ row }"><span class="num">{{ formatTime(row.occurred_at) }}</span></template>
      </el-table-column>
      <el-table-column prop="actor" label="操作者" width="140" />
      <el-table-column label="动作" width="130">
        <template #default="{ row }">
          <span :class="{ danger: DANGER_ACTIONS.includes(row.action) }">{{ actionLabel(row.action) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="结果" width="100">
        <template #default="{ row }"><StatusTag :status="row.result || 'SUCCESS'" /></template>
      </el-table-column>
      <el-table-column label="对象" min-width="180">
        <template #default="{ row }">
          {{ row.subject || "—" }}
          <span v-if="row.request_no && row.request_no !== row.subject" class="cell-sub mono">{{ row.request_no }}</span>
        </template>
      </el-table-column>
      <el-table-column label="详情" min-width="320" :show-overflow-tooltip="{ popperClass: 'audit-detail-tip' }">
        <template #default="{ row }"><span class="detail mono">{{ detailText(row.detail) }}</span></template>
      </el-table-column>
    </el-table>

    <div class="table-foot">
      <span />
      <el-pagination
        v-model:current-page="page"
        v-model:page-size="size"
        :total="total"
        :page-sizes="[20, 50, 100]"
        layout="total, sizes, prev, pager, next"
        @current-change="load"
        @size-change="onSizeChange"
      />
    </div>
  </section>
</template>

<style scoped>
.audit-filters { margin-top: 0; }

.counts {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 16px;
}

.count {
  margin-left: 6px;
  opacity: 0.75;
}

.audit-table { margin-top: 16px; }

.danger { color: var(--el-color-danger); }

.detail { font-size: 12px; }

:global(.audit-detail-tip) {
  max-width: 560px;
  font-family: var(--mono);
  font-size: 12px;
  word-break: break-all;
}
</style>
