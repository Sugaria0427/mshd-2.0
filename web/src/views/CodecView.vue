<script setup>
import { computed, reactive, ref, watch } from "vue";
import { useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import PageHeader from "@/components/PageHeader.vue";
import RegionField from "@/components/RegionField.vue";
import StatusTag from "@/components/StatusTag.vue";
import { apiJson, catalog, formatTime } from "@/api";
import { hasRole } from "@/session";

const router = useRouter();
const canSend = computed(() => hasRole("ADMIN", "MANAGER"));

// ---------------------------------------------------------------- 组装
const form = reactive({
  region: "632626200206",
  quakeTime: "20210522020400",
  source: "101",
  carrier: "0",
  major: "3",
  subtype: "302",
  indicator: "001",
  description: "500平方米",
});

const byCode = (a, b) => a[0].localeCompare(b[0]);
const sourceOptions = computed(() => Object.entries(catalog.sources).sort(byCode));
const carrierOptions = computed(() => Object.entries(catalog.carriers).sort(byCode));
const majorOptions = computed(() => Object.entries(catalog.majors).sort(byCode));
const subtypeOptions = computed(() => catalog.subtypes[form.major] || []);
const indicatorOptions = computed(() => catalog.indicators[form.major] || []);

// 字典异步加载或大类切换后，保证子类/指标落在当前大类的可选项里。
watch(subtypeOptions, list => {
  if (list.length && !list.some(s => s.code === form.subtype)) form.subtype = list[0].code;
}, { immediate: true });
watch(indicatorOptions, list => {
  if (list.length && !list.some(i => i.code === form.indicator)) form.indicator = list[0].code;
}, { immediate: true });

const valuePlaceholder = computed(() => {
  const ind = indicatorOptions.value.find(i => i.code === form.indicator);
  if (!ind) return "";
  if (ind.kind === "LEVEL") return catalog.levels.join(" / ");
  return (ind.units || []).join(" / ");
});

const builtParts = computed(() => [
  { key: "region", digits: (form.region || "").trim() },
  { key: "time", digits: form.quakeTime || "20210522020400" },
  { key: "source", digits: form.source || "101" },
  { key: "carrier", digits: form.carrier || "0" },
  { key: "disaster", digits: (form.subtype || "302") + (form.indicator || "001") },
]);
const builtCode = computed(() => builtParts.value.map(p => p.digits).join(""));

async function copyBuilt() {
  try {
    await navigator.clipboard.writeText(builtCode.value);
    ElMessage.success("已复制");
  } catch {
    ElMessage.info(builtCode.value);
  }
}

function validateBuilt() {
  inspectForm.code = builtCode.value;
  inspectForm.description = form.description.trim();
  runInspect();
}

function sendToIngest() {
  router.push({
    name: "ingest",
    query: { tab: "api", code: builtCode.value, desc: form.description.trim() || "500平方米" },
  });
}

// ---------------------------------------------------------------- 解码校验
const inspectForm = reactive({ code: "", description: "" });
const inspecting = ref(false);
const inspectError = ref("");
const result = ref(null);

const PRESETS = [
  { label: "标准样例", code: "632626200206202105220204001010302001", description: "500平方米" },
  { label: "单位错配", code: "632626200206202105220204001010203001", description: "500平方米" },
  { label: "35 位截断", code: "63262620020620210522020400101030200", description: "300平方米" },
];

function usePreset(p) {
  inspectForm.code = p.code;
  inspectForm.description = p.description;
  runInspect();
}

async function runInspect() {
  const code = inspectForm.code.trim();
  if (!code) {
    ElMessage.warning("请输入编码");
    return;
  }
  const payload = { business_code: code };
  const desc = inspectForm.description.trim();
  if (desc) payload.description = desc;
  inspecting.value = true;
  inspectError.value = "";
  try {
    result.value = await apiJson("/codec/inspect", "POST", payload);
  } catch (err) {
    result.value = null;
    inspectError.value = err.message;
  } finally {
    inspecting.value = false;
  }
}

const decoded = computed(() => result.value?.decoded || null);

const segments = computed(() => {
  const s = result.value?.segments;
  const d = decoded.value;
  if (!s || !d) return [];
  return [
    { key: "region", digits: s.region, meaning: d.region_name },
    { key: "time", digits: s.quake_time, meaning: formatTime(d.quake_time) },
    { key: "source", digits: s.source, meaning: d.source_name },
    { key: "carrier", digits: s.carrier, meaning: d.carrier_name },
    { key: "disaster", digits: s.disaster, meaning: `${d.major_name} · ${d.subtype_name} · ${d.indicator_name}` },
  ];
});

const regionPath = computed(() => {
  const p = result.value?.region_parts || {};
  const parts = [p.province, p.city, p.county, p.town, p.village].filter(Boolean);
  return parts.length ? parts.join(" / ") : decoded.value?.region_name || "—";
});

const sentence = computed(() => {
  const d = decoded.value;
  if (!d) return "";
  return `${d.region_name}（${formatTime(d.quake_time)}）来自「${d.source_name}」的${d.carrier_name}灾情：`
    + `${d.major_name}-${d.subtype_name}（${d.indicator_name}）`;
});

const decodedValue = computed(() => {
  const d = decoded.value;
  return [d?.indicator_value, d?.unit].filter(Boolean).join(" ") || "—";
});

const SEGMENT_NAMES = {
  LENGTH: "长度", CHARSET: "字符", REGION: "地区", QUAKE_TIME: "发震时刻", SOURCE: "来源",
  CARRIER: "载体", DISASTER_TYPE: "灾情分类", INDICATOR: "指标", VALUE: "指标值", UNIT: "单位",
  FILE_TYPE: "文件类型",
};
</script>

<template>
  <PageHeader />

  <section class="panel">
    <h2>组装</h2>
    <el-form label-position="top" class="assemble">
      <el-form-item label="地区" class="span-2">
        <RegionField v-model="form.region" :levels="['village']" placeholder="村/社区" />
      </el-form-item>
      <el-form-item label="发震时刻">
        <el-date-picker
          v-model="form.quakeTime"
          type="datetime"
          value-format="YYYYMMDDHHmmss"
          format="YYYY-MM-DD HH:mm:ss"
          :clearable="false"
        />
      </el-form-item>
      <el-form-item label="来源">
        <el-select v-model="form.source" filterable>
          <el-option v-for="[k, v] in sourceOptions" :key="k" :value="k" :label="`${k} · ${v}`" />
        </el-select>
      </el-form-item>
      <el-form-item label="载体">
        <el-select v-model="form.carrier">
          <el-option v-for="[k, v] in carrierOptions" :key="k" :value="k" :label="`${k} · ${v}`" />
        </el-select>
      </el-form-item>
      <el-form-item label="大类">
        <el-select v-model="form.major">
          <el-option v-for="[k, v] in majorOptions" :key="k" :value="k" :label="`${k} · ${v}`" />
        </el-select>
      </el-form-item>
      <el-form-item label="子类">
        <el-select v-model="form.subtype">
          <el-option v-for="s in subtypeOptions" :key="s.code" :value="s.code" :label="`${s.code} · ${s.name}`" />
        </el-select>
      </el-form-item>
      <el-form-item label="指标">
        <el-select v-model="form.indicator">
          <el-option v-for="i in indicatorOptions" :key="i.code" :value="i.code" :label="`${i.code} · ${i.name}`" />
        </el-select>
      </el-form-item>
      <el-form-item label="指标值" class="span-2">
        <el-input v-model="form.description" :placeholder="valuePlaceholder" maxlength="80" />
      </el-form-item>
    </el-form>

    <div class="built">
      <code class="built-code">
        <span v-for="p in builtParts" :key="p.key" :class="'seg-' + p.key">{{ p.digits }}</span>
      </code>
      <span v-if="builtCode.length !== 36" class="built-len num">{{ builtCode.length }} / 36</span>
      <div class="form-actions">
        <el-button @click="copyBuilt">复制</el-button>
        <el-button type="primary" @click="validateBuilt">校验</el-button>
        <el-button v-if="canSend" :disabled="builtCode.length !== 36" @click="sendToIngest">发送到接口接入</el-button>
      </div>
    </div>
  </section>

  <section class="panel">
    <div class="panel-head">
      <h2>解码校验</h2>
      <div class="form-actions">
        <el-button v-for="p in PRESETS" :key="p.label" size="small" @click="usePreset(p)">{{ p.label }}</el-button>
      </div>
    </div>

    <form class="inspect-form" @submit.prevent="runInspect">
      <el-input v-model="inspectForm.code" class="inspect-code" maxlength="48" placeholder="36 位编码" clearable />
      <el-input v-model="inspectForm.description" class="inspect-desc" maxlength="80" placeholder="指标值" clearable />
      <el-button type="primary" native-type="submit" :loading="inspecting">校验</el-button>
    </form>

    <el-alert v-if="inspectError" :title="inspectError" type="error" :closable="false" class="result-block" />

    <template v-if="result">
      <div class="result-head result-block">
        <StatusTag :status="result.status" />
        <code>{{ result.business_code }}</code>
      </div>

      <div v-if="segments.length" class="code-anatomy result-block">
        <div v-for="s in segments" :key="s.key" :class="['seg', 'seg-' + s.key]">
          <code>{{ s.digits }}</code>
          <span>{{ s.meaning }}</span>
        </div>
      </div>

      <el-descriptions v-if="decoded" :column="2" border class="result-block">
        <el-descriptions-item label="行政区">{{ regionPath }}</el-descriptions-item>
        <el-descriptions-item label="指标值"><strong>{{ decodedValue }}</strong></el-descriptions-item>
        <el-descriptions-item label="语义" :span="2">{{ sentence }}</el-descriptions-item>
        <el-descriptions-item label="原始描述">{{ decoded.original_description || "—" }}</el-descriptions-item>
        <el-descriptions-item label="字典版本">v{{ result.dictionary_version }}</el-descriptions-item>
      </el-descriptions>

      <el-table v-if="result.errors?.length" :data="result.errors" class="result-block">
        <el-table-column label="码段" width="140">
          <template #default="{ row }">
            {{ SEGMENT_NAMES[row.segment] || row.segment }}
            <span class="cell-sub mono">{{ row.segment }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="reason" label="原因" min-width="220" />
        <el-table-column prop="hint" label="建议" min-width="220" />
      </el-table>
    </template>
  </section>
</template>

<style scoped>
.assemble {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  column-gap: 16px;
}

.assemble :deep(.el-select),
.assemble :deep(.el-date-editor.el-input) { width: 100%; }

.built {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px 16px;
  margin-top: 4px;
  padding: 14px 16px;
  background: var(--paper);
  border: 1px solid var(--line);
  border-radius: 6px;
}

.built-code {
  flex: 1;
  min-width: 0;
  font-size: 18px;
  letter-spacing: 0.06em;
  word-break: break-all;
}

.built-code span { font-weight: 600; }

.built-len { color: var(--el-color-danger); }

.inspect-form {
  display: flex;
  gap: 10px;
}

.inspect-code { flex: 1; }
.inspect-code :deep(input) { font-family: var(--mono); }
.inspect-desc { width: 200px; }

.result-block { margin-top: 16px; }

.result-head {
  display: flex;
  align-items: center;
  gap: 10px;
}

@media (max-width: 1100px) {
  .assemble { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .inspect-form { flex-wrap: wrap; }
}
</style>
