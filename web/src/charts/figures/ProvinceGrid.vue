<script setup>
import { computed } from "vue";
import { PROVINCE_NAMES } from "@/api";
import { COVER_RAMP, useEntered } from "./motion";

// 34 个省级行政区方格，按编码排序；有记录的按数量分 5 档着色。
const props = defineProps({ summary: { type: Array, default: () => [] } });
const emit = defineEmits(["select"]);

const entered = useEntered();
const byCode = computed(() => Object.fromEntries(props.summary.map(s => [s.code, s.total])));
const max = computed(() => Math.max(1, ...props.summary.map(s => s.total)));

function step(total) {
  if (!total) return -1;
  return Math.min(COVER_RAMP.length - 1, Math.floor((total / max.value) * COVER_RAMP.length - 1e-9));
}

const cells = computed(() => Object.entries(PROVINCE_NAMES).map(([code, name], i) => {
  const total = byCode.value[code] || 0;
  const s = step(total);
  return { code, name, total, color: s < 0 ? null : COVER_RAMP[s], delay: i * 18 };
}));
</script>

<template>
  <div class="provinces">
    <div class="cells">
      <el-tooltip v-for="c in cells" :key="c.code" effect="light" placement="top" :content="`${c.name} · ${c.total} 条`">
        <i
          :class="['cell', { covered: c.total }]"
          :style="{ background: entered && c.color ? c.color : null, transitionDelay: c.delay + 'ms' }"
          @click="c.total && emit('select', c.code)"
        />
      </el-tooltip>
    </div>
    <span class="axis">
      <span>{{ summary.length }} / 34</span>
      <span class="ramp">1<i v-for="c in COVER_RAMP" :key="c" :style="{ background: c }" />{{ max }}</span>
    </span>
  </div>
</template>

<style scoped>
.cells {
  display: grid;
  grid-template-columns: repeat(12, minmax(0, 1fr));
  gap: 5px;
}
.cell {
  display: block;
  aspect-ratio: 1;
  border-radius: 4px;
  background: rgba(26, 26, 24, 0.07);
  transition: background-color 0.5s ease;
}
.cell.covered { cursor: pointer; }
.cell.covered:hover { outline: 1px solid var(--ink); outline-offset: 1px; }
.axis {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-top: 12px;
  font: 400 12px/1 var(--serif);
  color: var(--muted);
}
.ramp { display: inline-flex; align-items: center; gap: 3px; }
.ramp i { width: 10px; height: 10px; border-radius: 2px; }
.ramp i:first-of-type { margin-left: 4px; }
.ramp i:last-of-type { margin-right: 4px; }
</style>
