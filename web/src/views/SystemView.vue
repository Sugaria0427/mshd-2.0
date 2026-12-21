<script setup>
import { computed, onMounted, reactive, ref } from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import { api, apiJson, catalog, formatTime, loadCatalog, majorName } from "@/api";
import { notifyDataChanged } from "@/ui";
import PageHeader from "@/components/PageHeader.vue";
import RegionField from "@/components/RegionField.vue";

const TYPE_LABELS = { source: "来源", region: "地区", carrier: "载体", type: "灾情类别", indicator: "指标" };
const TYPES = Object.entries(TYPE_LABELS).map(([value, label]) => ({ value, label }));
const CODE_PATTERNS = {
  source: /^[1-3]\d{2}$/,
  region: /^\d{12}$/,
  carrier: /^[0-4]$/,
  type: /^[1-5]\d{2}$/,
  indicator: /^[1-5]\d{3}$/,
};

const policy = ref({ live_days: 30, dictionary_version: 1, releases: [] });
const loading = ref(false);

async function load() {
  loading.value = true;
  try {
    policy.value = await api("/policy");
    days.value = policy.value.live_days;
  } catch (err) {
    ElMessage.error("加载系统配置失败：" + err.message);
  } finally {
    loading.value = false;
  }
}

async function syncCatalog() {
  try {
    await loadCatalog();
  } catch (err) {
    ElMessage.error("同步编码字典失败：" + err.message);
  }
}

// ---------- 时效窗口 ----------
const days = ref(30);
const savingWindow = ref(false);
const archiving = ref(false);
const windowResult = ref("");

async function saveWindow() {
  const target = Number(days.value);
  const before = policy.value.live_days;
  if (!Number.isInteger(target) || target < 1 || target > 3650 || target === before) return;
  try {
    await ElMessageBox.confirm(`实时窗口由 ${before} 天改为 ${target} 天？`, "修改时效窗口", {
      confirmButtonText: "修改",
      cancelButtonText: "取消",
    });
  } catch {
    return;
  }
  savingWindow.value = true;
  try {
    const res = await apiJson("/policy", "PUT", { live_days: target });
    windowResult.value = `${res.previous_days} → ${res.live_days} 天，影响 ${res.affected_count} 条，恢复归档 ${res.reactivated_count || 0} 条`;
    ElMessage.success("时效窗口已更新");
    notifyDataChanged();
    await Promise.all([load(), syncCatalog()]);
  } catch (err) {
    ElMessage.error(err.message);
  } finally {
    savingWindow.value = false;
  }
}

async function runArchive() {
  try {
    await ElMessageBox.confirm(`归档超出 ${policy.value.live_days} 天窗口的记录？`, "立即归档", {
      confirmButtonText: "归档",
      cancelButtonText: "取消",
    });
  } catch {
    return;
  }
  archiving.value = true;
  try {
    const res = await apiJson("/archive/run", "POST", {});
    windowResult.value = `本次归档 ${res.archived_count} 条`;
    ElMessage.success(`已归档 ${res.archived_count} 条`);
    notifyDataChanged();
    await load();
  } catch (err) {
    ElMessage.error(err.message);
  } finally {
    archiving.value = false;
  }
}

// ---------- 字典发布 ----------
const publishOpen = ref(false);
const entry = reactive({ type: "source", code: "", label: "" });
const draft = ref([]);
const publishing = ref(false);
const regionPick = ref(null);
let autoLabel = "";

const sourceOptions = computed(() => Object.entries(catalog.sources).map(([code, name]) => ({ code, name })));
const carrierOptions = computed(() => Object.entries(catalog.carriers).map(([code, name]) => ({ code, name })));
const subtypeGroups = computed(() =>
  Object.entries(catalog.subtypes).map(([major, items]) => ({ major, label: majorName(major), items })),
);
const indicatorGroups = computed(() =>
  Object.entries(catalog.indicators).map(([major, items]) => ({
    major,
    label: majorName(major),
    items: items.map(i => ({ code: major + i.code, name: i.name })),
  })),
);

function currentName(type, code) {
  if (!code) return "";
  switch (type) {
    case "source": return catalog.sources[code] || "";
    case "carrier": return catalog.carriers[code] || "";
    case "type": return (catalog.subtypes[code[0]] || []).find(s => s.code === code)?.name || "";
    case "indicator": return (catalog.indicators[code[0]] || []).find(i => i.code === code.slice(1))?.name || "";
    case "region": return regionPick.value?.code === code ? regionPick.value.full_name || regionPick.value.name : "";
    default: return "";
  }
}

function onTypeChange() {
  entry.code = "";
  entry.label = "";
  autoLabel = "";
  regionPick.value = null;
}

function onCodeChange() {
  const name = currentName(entry.type, entry.code);
  if (!entry.label || entry.label === autoLabel) entry.label = name;
  autoLabel = name;
}

function onRegionSelect(item) {
  regionPick.value = item;
  onCodeChange();
}

// 校验当前输入行；空行返回 null，不完整返回错误文字。
function readEntry() {
  const code = String(entry.code || "").trim();
  const label = entry.label.trim();
  if (!code && !label) return null;
  if (!CODE_PATTERNS[entry.type].test(code)) return `${TYPE_LABELS[entry.type]}编码无效`;
  if (!label) return "请填写名称";
  if (label.length > 100) return "名称不超过 100 字";
  if (draft.value.some(d => d.type === entry.type && d.code === code)) return "该编码已在列表中";
  return { type: entry.type, code, label, before: currentName(entry.type, code) };
}

function resetEntry() {
  entry.code = "";
  entry.label = "";
  autoLabel = "";
  regionPick.value = null;
}

function addEntry() {
  const item = readEntry();
  if (item === null) return;
  if (typeof item === "string") {
    ElMessage.warning(item);
    return;
  }
  if (draft.value.length >= 300) {
    ElMessage.warning("单次发布不超过 300 项");
    return;
  }
  draft.value.push(item);
  resetEntry();
}

function removeEntry(index) {
  draft.value.splice(index, 1);
}

const entryComplete = computed(() => !!(String(entry.code || "").trim() && entry.label.trim()));
const publishCount = computed(() => draft.value.length + (entryComplete.value ? 1 : 0));

async function publish() {
  const pending = readEntry();
  if (typeof pending === "string") {
    ElMessage.warning(pending);
    return;
  }
  const items = pending ? [...draft.value, pending] : [...draft.value];
  if (!items.length) return;
  publishing.value = true;
  try {
    const res = await apiJson("/dictionaries/releases", "POST", {
      entries: items.map(({ type, code, label }) => ({ type, code, label })),
    });
    ElMessage.success(`已发布字典 v${res.version}`);
    publishOpen.value = false;
    draft.value = [];
    resetEntry();
    notifyDataChanged();
    await Promise.all([load(), syncCatalog()]);
  } catch (err) {
    ElMessage.error(err.message);
  } finally {
    publishing.value = false;
  }
}

// ---------- 版本与回退 ----------
const switching = ref(0);

const versions = computed(() => {
  const list = (policy.value.releases || []).map(r => ({ ...r, builtin: false }));
  if (!list.some(r => Number(r.version) === 1)) {
    list.push({ version: 1, builtin: true, active: Number(policy.value.dictionary_version) === 1, entries: [] });
  }
  return list;
});

function switchLabel(version) {
  return version < Number(policy.value.dictionary_version) ? "回退" : "切换";
}

async function rollback(version) {
  const current = Number(policy.value.dictionary_version);
  try {
    await ElMessageBox.confirm(`当前字典由 v${current} ${switchLabel(version)}至 v${version}？`, `${switchLabel(version)}字典`, {
      confirmButtonText: switchLabel(version),
      cancelButtonText: "取消",
    });
  } catch {
    return;
  }
  switching.value = version;
  try {
    const res = await apiJson("/dictionaries/rollback", "POST", { target_version: version });
    ElMessage.success(`字典 v${res.previous_version} → v${res.active_version}`);
    notifyDataChanged();
    await Promise.all([load(), syncCatalog()]);
  } catch (err) {
    ElMessage.error(err.message);
  } finally {
    switching.value = 0;
  }
}

onMounted(load);
</script>

<template>
  <PageHeader>
    <el-button @click="load">刷新</el-button>
  </PageHeader>

  <section v-loading="loading" class="panel">
    <h2>时效窗口</h2>
    <el-form inline class="window-form" @submit.prevent="saveWindow">
      <el-form-item label="实时窗口">
        <el-input-number v-model="days" :min="1" :max="3650" :step="1" step-strictly controls-position="right" />
        <span class="unit">天</span>
      </el-form-item>
      <el-form-item>
        <el-button
          type="primary"
          native-type="submit"
          :loading="savingWindow"
          :disabled="!days || days === policy.live_days"
        >保存</el-button>
        <el-button :loading="archiving" @click="runArchive">立即归档</el-button>
      </el-form-item>
    </el-form>
    <el-alert v-if="windowResult" :title="windowResult" type="success" @close="windowResult = ''" />
  </section>

  <section v-loading="loading" class="panel">
    <div class="panel-head">
      <h2>字典版本</h2>
      <el-button type="primary" @click="publishOpen = true">发布新版本</el-button>
    </div>
    <el-table :data="versions" row-key="version" empty-text="暂无版本">
      <el-table-column label="版本" width="130">
        <template #default="{ row }">
          <strong class="num">v{{ row.version }}</strong>
          <el-tag v-if="row.active" type="success" size="small" class="ml-6" disable-transitions>当前</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="基于" width="90">
        <template #default="{ row }">{{ row.builtin ? "—" : `v${row.base_version ?? 1}` }}</template>
      </el-table-column>
      <el-table-column label="发布时间" width="180">
        <template #default="{ row }">{{ row.builtin ? "—" : formatTime(row.published_at) }}</template>
      </el-table-column>
      <el-table-column label="条目" min-width="320">
        <template #default="{ row }">
          <span v-if="row.builtin" class="muted">基础字典</span>
          <div v-for="(it, i) in row.entries || []" :key="i" class="release-entry">
            <span class="muted">{{ TYPE_LABELS[it.type] || it.type }}</span>
            <code>{{ it.code }}</code>
            <span>{{ it.label }}</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="" width="90" align="right">
        <template #default="{ row }">
          <el-button
            v-if="!row.active"
            link
            type="primary"
            :loading="switching === row.version"
            :disabled="!!switching"
            @click="rollback(row.version)"
          >{{ switchLabel(row.version) }}</el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>

  <el-dialog v-model="publishOpen" title="发布字典" width="680px">
    <el-form label-position="top" class="entry-form" @submit.prevent="addEntry">
      <el-form-item label="类别">
        <el-select v-model="entry.type" @change="onTypeChange">
          <el-option v-for="t in TYPES" :key="t.value" :value="t.value" :label="t.label" />
        </el-select>
      </el-form-item>
      <el-form-item label="编码">
        <el-select
          v-if="entry.type === 'source'"
          v-model="entry.code"
          filterable
          allow-create
          default-first-option
          clearable
          placeholder="1xx–3xx"
          @change="onCodeChange"
        >
          <el-option v-for="s in sourceOptions" :key="s.code" :value="s.code" :label="`${s.code} ${s.name}`" />
        </el-select>
        <el-select v-else-if="entry.type === 'carrier'" v-model="entry.code" clearable @change="onCodeChange">
          <el-option v-for="c in carrierOptions" :key="c.code" :value="c.code" :label="`${c.code} ${c.name}`" />
        </el-select>
        <el-select v-else-if="entry.type === 'type'" v-model="entry.code" filterable clearable @change="onCodeChange">
          <el-option-group v-for="g in subtypeGroups" :key="g.major" :label="g.label">
            <el-option v-for="s in g.items" :key="s.code" :value="s.code" :label="`${s.code} ${s.name}`" />
          </el-option-group>
        </el-select>
        <el-select v-else-if="entry.type === 'indicator'" v-model="entry.code" filterable clearable @change="onCodeChange">
          <el-option-group v-for="g in indicatorGroups" :key="g.major" :label="g.label">
            <el-option v-for="i in g.items" :key="i.code" :value="i.code" :label="`${i.code} ${i.name}`" />
          </el-option-group>
        </el-select>
        <RegionField
          v-else
          v-model="entry.code"
          :levels="['village']"
          :allow-create="false"
          placeholder="村级行政区"
          @select="onRegionSelect"
        />
      </el-form-item>
      <el-form-item label="名称">
        <el-input v-model="entry.label" maxlength="100" />
      </el-form-item>
      <el-form-item class="add-item">
        <el-button @click="addEntry">添加</el-button>
      </el-form-item>
    </el-form>

    <el-table v-if="draft.length" :data="draft" max-height="300">
      <el-table-column label="类别" width="90">
        <template #default="{ row }">{{ TYPE_LABELS[row.type] }}</template>
      </el-table-column>
      <el-table-column label="编码" width="140">
        <template #default="{ row }"><span class="mono">{{ row.code }}</span></template>
      </el-table-column>
      <el-table-column label="名称" min-width="180">
        <template #default="{ row }">
          {{ row.label }}
          <span v-if="row.before && row.before !== row.label" class="cell-sub">{{ row.before }}</span>
        </template>
      </el-table-column>
      <el-table-column label="" width="70" align="right">
        <template #default="{ $index }">
          <el-button link type="danger" @click="removeEntry($index)">移除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <template #footer>
      <el-button @click="publishOpen = false">取消</el-button>
      <el-button type="primary" :loading="publishing" :disabled="!publishCount" @click="publish">
        {{ publishCount > 1 ? `发布 ${publishCount} 项` : "发布" }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.window-form .unit { margin-left: 8px; color: var(--muted); }
.window-form + .el-alert { margin-top: 4px; }

.entry-form {
  display: grid;
  grid-template-columns: 140px minmax(0, 1fr) minmax(0, 1fr) auto;
  column-gap: 12px;
}

.entry-form :deep(.el-select) { width: 100%; }
.entry-form .add-item { align-self: end; }

.release-entry {
  display: flex;
  gap: 8px;
  align-items: baseline;
}

.release-entry .muted { min-width: 56px; }
</style>
