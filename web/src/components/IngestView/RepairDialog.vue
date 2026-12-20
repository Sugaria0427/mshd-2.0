<script setup>
import { computed, reactive, ref, watch } from "vue";
import { ElMessage } from "element-plus";
import { apiJson } from "@/api";

// v-model 绑定异常队列中的一条（含 original 与 outcome）；置空即关闭。
const entry = defineModel({ type: Object, default: null });
const emit = defineEmits(["repaired"]);

// 关闭动画期间保留内容，避免弹窗内容先于弹窗消失。
const target = ref(null);
const form = reactive({ business_code: "", indicator_value: "", unit: "", reason: "" });
const error = ref("");
const saving = ref(false);

const open = computed({
  get: () => !!entry.value,
  set: v => { if (!v) entry.value = null; },
});

const errors = computed(() => target.value?.outcome?.errors || []);
const originalText = computed(() => JSON.stringify(target.value?.original || {}, null, 2));
const title = computed(() => target.value ? `补正 · ${target.value.request_no} 第 ${target.value.line_no} 行` : "补正");

// 原始录入只有 description（如"500平方米"）时，拆成指标值与单位作为初值。
function initialValue(orig) {
  let value = orig.indicator_value ?? "";
  let unit = orig.unit ?? "";
  if (!value && typeof orig.description === "string") {
    const m = orig.description.trim().match(/^([+-]?[0-9]+(?:\.[0-9]+)?)\s*(\S.*)?$/);
    if (m) {
      value = m[1];
      unit = unit || m[2] || "";
    } else {
      value = orig.description.trim();
    }
  }
  return { value: String(value), unit: String(unit) };
}

watch(entry, e => {
  if (!e) return;
  target.value = e;
  const orig = e.original || {};
  const { value, unit } = initialValue(orig);
  Object.assign(form, {
    business_code: typeof orig.business_code === "string" ? orig.business_code : "",
    indicator_value: value,
    unit,
    reason: "",
  });
  error.value = "";
});

async function submit() {
  const payload = {
    business_code: form.business_code.trim(),
    indicator_value: form.indicator_value.trim(),
    unit: form.unit.trim(),
    reason: form.reason.trim(),
  };
  if (!payload.business_code || !payload.indicator_value || !payload.reason) {
    error.value = "请填写业务编码、指标值和补正原因";
    return;
  }
  saving.value = true;
  error.value = "";
  try {
    const { request_no, line_no } = target.value;
    const res = await apiJson(
      `/ingest/requests/${encodeURIComponent(request_no)}/items/${line_no}/repair`,
      "POST",
      payload,
    );
    ElMessage.success(`补正通过，已入库记录 #${res.record_id}`);
    entry.value = null;
    emit("repaired", res);
  } catch (err) {
    error.value = err.message;
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <el-dialog v-model="open" :title="title" width="860px">
    <div v-if="target" class="repair">
      <div class="repair-source">
        <el-alert type="error" :closable="false">
          <template #title>
            <div v-for="(e, i) in errors" :key="i">{{ e.segment }}：{{ e.reason }}</div>
            <div v-if="!errors.length">校验异常</div>
          </template>
        </el-alert>
        <pre class="code-block">{{ originalText }}</pre>
      </div>
      <el-form :model="form" label-position="top" @submit.prevent="submit">
        <el-form-item label="业务编码">
          <el-input v-model="form.business_code" maxlength="36" show-word-limit class="mono-input" />
        </el-form-item>
        <el-form-item label="指标值">
          <el-input v-model="form.indicator_value" />
        </el-form-item>
        <el-form-item label="单位">
          <el-input v-model="form.unit" />
        </el-form-item>
        <el-form-item label="补正原因">
          <el-input v-model="form.reason" maxlength="200" />
        </el-form-item>
        <el-alert v-if="error" :title="error" type="error" :closable="false" />
      </el-form>
    </div>
    <template #footer>
      <el-button @click="open = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="submit">重新校验并提交</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.repair {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 24px;
}

.repair-source {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
}

.repair-source .code-block { max-height: 320px; }

.mono-input :deep(input) { font-family: var(--mono); }

@media (max-width: 900px) {
  .repair { grid-template-columns: minmax(0, 1fr); }
}
</style>
