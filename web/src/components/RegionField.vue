<script setup>
import { computed, ref, watch } from "vue";
import { api } from "@/api";

// 行政区选择：按地名或编码前缀远程检索，也可直接输入 2/4/6/9/12 位前缀。
const props = defineProps({
  modelValue: { type: String, default: "" },
  placeholder: { type: String, default: "地区" },
  levels: { type: Array, default: () => [] },
  allowCreate: { type: Boolean, default: true },
});
const emit = defineEmits(["update:modelValue", "select"]);

const options = ref([]);
const loading = ref(false);
const typed = ref("");
let seq = 0;

// 只有输入纯数字时才允许把输入本身当作编码前缀。
const canCreate = computed(() => props.allowCreate && /^[0-9]{2,12}$/.test(typed.value));

async function search(q) {
  typed.value = (q || "").trim();
  const current = ++seq;
  loading.value = true;
  try {
    const items = await api("/regions/search?limit=30&q=" + encodeURIComponent(q || ""));
    if (current !== seq) return;
    options.value = props.levels.length ? items.filter(i => props.levels.includes(i.level)) : items;
  } catch {
    if (current === seq) options.value = [];
  } finally {
    if (current === seq) loading.value = false;
  }
}

function onChange(code) {
  emit("update:modelValue", code || "");
  emit("select", options.value.find(o => o.code === code) || null);
}

// 外部传入已有编码时，查一次对应地名，下拉框才能显示名称而不是裸编码。
watch(() => props.modelValue, code => {
  if (code && /^[0-9]{2,12}$/.test(code) && !options.value.some(o => o.code === code)) search(code);
}, { immediate: true });

function onVisible(open) {
  if (open && !options.value.length) search("");
}
</script>

<template>
  <el-select
    :model-value="modelValue || undefined"
    :placeholder="placeholder"
    filterable
    remote
    clearable
    :allow-create="canCreate"
    default-first-option
    :remote-method="search"
    :loading="loading"
    @change="onChange"
    @visible-change="onVisible"
  >
    <el-option v-for="o in options" :key="o.code" :value="o.code" :label="o.full_name || o.name">
      <span>{{ o.full_name || o.name }}</span>
      <span class="option-code">{{ o.code }}</span>
    </el-option>
  </el-select>
</template>
