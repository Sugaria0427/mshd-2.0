<script setup>
import { computed, onMounted, ref } from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import PageHeader from "@/components/PageHeader.vue";
import StatusTag from "@/components/StatusTag.vue";
import { api, apiJson, formatBytes, formatTime, loadCatalog } from "@/api";
import { notifyDataChanged } from "@/ui";

const catalog = ref(null);
const restores = ref([]);
const loading = ref(false);
const creating = ref(false);
const busy = ref({ id: null, kind: "" });
const report = ref(null);

const backups = computed(() => catalog.value?.backups || []);
const lastSuccess = computed(() => catalog.value?.last_successful_backup || null);
const rpoSeconds = computed(() => catalog.value?.latest_rpo_seconds ?? null);
const rpoLate = computed(() => rpoSeconds.value != null && rpoSeconds.value > (catalog.value?.rpo_target_seconds ?? 900));

const BACKUP_TYPES = { MANUAL: "手动", SCHEDULED: "定时" };

function duration(seconds) {
  if (seconds == null) return "—";
  if (seconds < 60) return `${seconds} 秒`;
  if (seconds < 7200) return `${Math.round(seconds / 60)} 分钟`;
  return `${(seconds / 3600).toFixed(1)} 小时`;
}

async function load() {
  loading.value = true;
  try {
    const [cat, list] = await Promise.all([api("/backups"), api("/restores")]);
    catalog.value = cat;
    restores.value = list || [];
  } catch (err) {
    ElMessage.error("加载备份信息失败：" + err.message);
  } finally {
    loading.value = false;
  }
}

async function createBackup() {
  let note = "";
  try {
    ({ value: note } = await ElMessageBox.prompt("备注", "创建全量备份", {
      confirmButtonText: "创建",
      cancelButtonText: "取消",
      inputPlaceholder: "可选",
      inputValidator: v => !v || v.trim().length <= 160 || "不超过 160 字",
    }));
  } catch {
    return;
  }
  creating.value = true;
  try {
    const res = await apiJson("/backups", "POST", { note: (note || "").trim() });
    ElMessage.success(`备份 #${res.backup_id} 已创建：记录 ${res.record_count} · 版本 ${res.version_count} · 媒体 ${res.media_count}`);
  } catch (err) {
    ElMessage.error(err.message);
  } finally {
    creating.value = false;
    await load();
  }
}

async function verify(row) {
  const id = row.backup_id;
  busy.value = { id, kind: "verify" };
  try {
    const res = await apiJson(`/backups/${id}/verify`, "POST", {});
    report.value = {
      title: `备份 #${id} 核验`,
      ok: res.verified,
      tag: res.verified ? "通过" : "发现差异",
      columns: 2,
      fields: [
        ["预期摘要", res.expected_checksum || "—", true],
        ["实测摘要", res.actual_checksum || "—", true],
        ["差异数", res.diff_count ?? (res.diffs || []).length],
        ["媒体文件", res.media_count ?? "—"],
        ["核验时间", formatTime(res.checked_at)],
      ],
      diffs: res.diffs || [],
    };
    if (res.verified) ElMessage.success(`备份 #${id} 核验通过`);
    else ElMessage.warning(`备份 #${id} 存在 ${res.diff_count} 项差异`);
  } catch (err) {
    ElMessage.error("核验失败：" + err.message);
  } finally {
    busy.value = { id: null, kind: "" };
  }
}

function restoreReport(job, ok) {
  return {
    title: `备份 #${job.backup_id} 恢复`,
    ok,
    tag: ok ? "已恢复" : "已中止",
    columns: 3,
    fields: [
      ["恢复任务", `#${job.restore_id}`],
      ["恢复点", formatTime(job.recovery_point)],
      ["RPO", `${job.rpo_seconds ?? 0} 秒`],
      ["RTO", `${job.rto_ms ?? 0} ms`],
      ["核验结果", job.verify_result || "—"],
      ["任务状态", job.status || "—"],
    ],
    diffs: job.diff_report || [],
  };
}

async function restore(row) {
  const id = row.backup_id;
  try {
    await ElMessageBox.confirm(
      `将用备份 #${id}（${formatTime(row.finished_at)}）替换当前全部业务数据。恢复前先核验摘要与载体清单，不一致则中止。`,
      "受控恢复",
      { confirmButtonText: "恢复", cancelButtonText: "取消", confirmButtonClass: "el-button--danger" },
    );
  } catch {
    return;
  }
  busy.value = { id, kind: "restore" };
  try {
    const job = await apiJson(`/backups/${id}/restore`, "POST", {});
    report.value = restoreReport({ backup_id: id, ...job }, true);
    ElMessage.success(`已从备份 #${id} 恢复`);
    await load();
    try {
      await loadCatalog();
    } catch (err) {
      ElMessage.error("同步编码字典失败：" + err.message);
    }
    notifyDataChanged();
  } catch (err) {
    if (err.code === "BACKUP_CORRUPTED" && err.data) {
      report.value = restoreReport({ backup_id: id, ...err.data }, false);
      ElMessage.error("备份核验未通过，已中止恢复");
      await load();
    } else {
      ElMessage.error("恢复失败：" + err.message);
    }
  } finally {
    busy.value = { id: null, kind: "" };
  }
}

function showRestoreDiffs(row) {
  report.value = restoreReport(row, row.status === "COMPLETED");
}

onMounted(load);
</script>

<template>
  <PageHeader>
    <el-button @click="load">刷新</el-button>
    <el-button type="primary" :loading="creating" @click="createBackup">创建备份</el-button>
  </PageHeader>

  <div v-loading="loading && !catalog" class="metrics">
    <div class="metric compact">
      <strong class="num">{{ lastSuccess ? formatTime(lastSuccess.finished_at) : "—" }}</strong>
      <span>最近成功备份</span>
    </div>
    <div :class="['metric', { warn: rpoLate }]">
      <strong>{{ duration(rpoSeconds) }}</strong>
      <span>当前 RPO</span>
    </div>
    <div class="metric">
      <strong>{{ backups.length }}</strong>
      <span>备份任务</span>
    </div>
    <div class="metric compact">
      <strong class="mono">{{ catalog?.backup_dir || "—" }}</strong>
      <span>存储目录</span>
    </div>
  </div>

  <section v-if="report" class="panel">
    <div class="panel-head">
      <h2>{{ report.title }}</h2>
      <div class="form-actions">
        <el-tag :type="report.ok ? 'success' : 'danger'" disable-transitions>{{ report.tag }}</el-tag>
        <el-button size="small" @click="report = null">关闭</el-button>
      </div>
    </div>
    <el-descriptions :column="report.columns" border class="report-fields">
      <el-descriptions-item v-for="[label, value, mono] in report.fields" :key="label" :label="label">
        <span :class="{ 'mono digest': mono }">{{ value }}</span>
      </el-descriptions-item>
    </el-descriptions>
    <el-table :data="report.diffs" empty-text="无差异" class="diff-table">
      <el-table-column label="类别" width="170">
        <template #default="{ row }"><code class="diff-category">{{ row.category }}</code></template>
      </el-table-column>
      <el-table-column label="对象" min-width="160">
        <template #default="{ row }"><code>{{ row.item }}</code></template>
      </el-table-column>
      <el-table-column label="预期值" min-width="160">
        <template #default="{ row }"><span class="mono cell-break">{{ row.expected ?? "—" }}</span></template>
      </el-table-column>
      <el-table-column label="实际值" min-width="160">
        <template #default="{ row }"><span class="mono cell-break">{{ row.actual ?? "—" }}</span></template>
      </el-table-column>
      <el-table-column prop="message" label="说明" min-width="200" />
    </el-table>
  </section>

  <section class="panel">
    <h2>备份</h2>
    <el-table v-loading="loading" :data="backups" empty-text="暂无备份">
      <el-table-column label="编号" width="100">
        <template #default="{ row }">
          <span class="num">#{{ row.backup_id }}</span>
          <span class="cell-sub">{{ BACKUP_TYPES[row.backup_type] || row.backup_type }}</span>
        </template>
      </el-table-column>
      <el-table-column label="完成时间" width="180">
        <template #default="{ row }">
          <span class="num">{{ formatTime(row.finished_at || row.started_at) }}</span>
          <span class="cell-sub">{{ row.actor }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="record_count" label="记录" width="80" align="right" />
      <el-table-column prop="version_count" label="版本" width="80" align="right" />
      <el-table-column prop="media_count" label="媒体" width="80" align="right" />
      <el-table-column label="大小" width="110" align="right">
        <template #default="{ row }"><span class="num">{{ formatBytes(row.size_bytes) }}</span></template>
      </el-table-column>
      <el-table-column label="SHA-256" min-width="180">
        <template #default="{ row }">
          <el-tooltip v-if="row.checksum" :content="row.checksum" placement="top">
            <code>{{ row.checksum.slice(0, 16) }}…</code>
          </el-tooltip>
          <span v-else>—</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" min-width="140">
        <template #default="{ row }">
          <StatusTag :status="row.status" />
          <span v-if="row.error_msg" class="cell-sub">{{ row.error_msg }}</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="140" fixed="right">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            :disabled="row.status !== 'SUCCESS' || busy.id !== null"
            :loading="busy.id === row.backup_id && busy.kind === 'verify'"
            @click="verify(row)"
          >核验</el-button>
          <el-button
            link
            type="danger"
            :disabled="row.status !== 'SUCCESS' || busy.id !== null"
            :loading="busy.id === row.backup_id && busy.kind === 'restore'"
            @click="restore(row)"
          >恢复</el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>

  <section class="panel">
    <h2>恢复记录</h2>
    <el-table v-loading="loading" :data="restores" empty-text="暂无恢复记录">
      <el-table-column label="编号" width="90">
        <template #default="{ row }"><span class="num">#{{ row.restore_id }}</span></template>
      </el-table-column>
      <el-table-column label="源备份" width="90">
        <template #default="{ row }"><span class="num">#{{ row.backup_id }}</span></template>
      </el-table-column>
      <el-table-column label="恢复点" width="180">
        <template #default="{ row }">
          <span class="num">{{ formatTime(row.recovery_point) }}</span>
          <span class="cell-sub">{{ row.actor }}</span>
        </template>
      </el-table-column>
      <el-table-column label="RPO" width="100" align="right">
        <template #default="{ row }"><span class="num">{{ row.rpo_seconds ?? 0 }} 秒</span></template>
      </el-table-column>
      <el-table-column label="RTO" width="100" align="right">
        <template #default="{ row }"><span class="num">{{ row.rto_ms ?? 0 }} ms</span></template>
      </el-table-column>
      <el-table-column label="核验" width="110">
        <template #default="{ row }"><StatusTag :status="row.verify_result" /></template>
      </el-table-column>
      <el-table-column label="状态" width="120">
        <template #default="{ row }"><StatusTag :status="row.status" /></template>
      </el-table-column>
      <el-table-column label="差异" min-width="100">
        <template #default="{ row }">
          <el-button v-if="(row.diff_report || []).length" link type="primary" @click="showRestoreDiffs(row)">
            {{ row.diff_report.length }} 项
          </el-button>
          <span v-else class="muted">0 项</span>
        </template>
      </el-table-column>
    </el-table>
  </section>
</template>

<style scoped>
.metrics + .panel { margin-top: 16px; }

.metric.compact strong {
  font-size: 17px;
  line-height: calc(28px * 1.1);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.digest { font-size: 12px; word-break: break-all; }

.report-fields :deep(.el-descriptions__label) { white-space: nowrap; }

.diff-table { margin-top: 16px; }
.diff-category { color: var(--el-color-danger); }

.cell-break { font-size: 12px; word-break: break-all; }
</style>
