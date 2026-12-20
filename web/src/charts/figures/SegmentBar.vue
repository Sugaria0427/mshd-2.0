<script setup>
import { computed } from "vue";
import { useEntered } from "./motion";

// 整体构成：一根分段比例条 + 下方带数量和占比的图例。
const props = defineProps({
  segments: { type: Array, default: () => [] },
});
const emit = defineEmits(["select"]);

const entered = useEntered();
const total = computed(() => props.segments.reduce((s, x) => s + x.value, 0));
const pct = v => (total.value ? Math.round((v / total.value) * 1000) / 10 : 0);
</script>

<template>
  <div class="segments">
    <div class="bar">
      <el-tooltip v-for="(s, i) in segments" :key="s.key" effect="light" placement="top" :content="`${s.label} · ${s.value} 条 · ${pct(s.value)}%`">
        <i
          class="sb-part"
          :style="{ flexGrow: entered ? s.value : 0.0001, background: s.color, transitionDelay: i * 70 + 'ms' }"
          @click="emit('select', s)"
        />
      </el-tooltip>
    </div>
    <ul class="legend">
      <li v-for="s in segments" :key="s.key" @click="emit('select', s)">
        <i :style="{ background: s.color }" />
        <span class="name">{{ s.label }}</span>
        <strong>{{ s.value }}</strong>
        <span class="pct">{{ pct(s.value) }}%</span>
      </li>
    </ul>
  </div>
</template>

<style scoped>
.bar {
  display: flex;
  gap: 3px;
  height: 16px;
  margin: 6px 0 22px;
}
.sb-part {
  display: block;
  flex-basis: 0;
  min-width: 4px;
  border-radius: 4px;
  cursor: pointer;
  transition: flex-grow 1s cubic-bezier(0.33, 1, 0.68, 1);
}
.sb-part:hover { filter: brightness(0.92); }
.legend { list-style: none; margin: 0; padding: 0; }
.legend li {
  display: grid;
  grid-template-columns: 10px minmax(0, 1fr) auto 56px;
  align-items: center;
  gap: 12px;
  padding: 10px 2px;
  border-top: 1px solid var(--line-soft);
  cursor: pointer;
}
.legend li:hover { background: var(--wash); }
.legend i { width: 10px; height: 10px; border-radius: 3px; }
.name { font: 400 15px/1.3 var(--serif); color: var(--ink); }
.legend strong { font: 400 20px/1 var(--serif); font-variant-numeric: tabular-nums; }
.pct { text-align: right; font: 400 13px/1 var(--serif); color: var(--muted); font-variant-numeric: tabular-nums; }
@media (prefers-reduced-motion: reduce) { .sb-part { transition: none; } }
</style>
