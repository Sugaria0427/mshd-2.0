<script setup>
import { computed } from "vue";
import { useEntered } from "./motion";

// 非可加指标：每行一根公共刻度的轨道，浅色段为最小–最大范围，圆点为均值；不做求和。
const props = defineProps({
  items: { type: Array, default: () => [] },
  unit: { type: String, default: "" },
});
const emit = defineEmits(["select"]);

const entered = useEntered();

function niceMax(v) {
  if (v <= 0) return 1;
  const pow = Math.pow(10, Math.floor(Math.log10(v)));
  const n = v / pow;
  return (n <= 1 ? 1 : n <= 2 ? 2 : n <= 5 ? 5 : 10) * pow;
}

const top = computed(() => niceMax(Math.max(...props.items.map(i => i.max), 0)));
const pos = v => (v / top.value) * 100;
const ticks = Array.from({ length: 11 }, (_, i) => i * 10);
const axis = computed(() => [0, 0.25, 0.5, 0.75, 1].map(k => String(Math.round(top.value * k * 100) / 100)));
const sorted = computed(() => [...props.items].sort((a, b) => b.max - a.max));
</script>

<template>
  <div class="ranges">
    <ul>
      <li v-for="it in sorted" :key="it.key" @click="emit('select', it)">
        <div class="row">
          <span class="name" :title="it.label">{{ it.label }}</span>
          <span class="val">均 <strong>{{ it.avg }}</strong><small>最大 {{ it.max }} · 最小 {{ it.min }} · {{ it.count }} 条</small></span>
        </div>
        <span class="track">
          <i v-for="t in ticks" :key="t" :class="['tick', { major: t % 50 === 0 }]" :style="{ left: t + '%' }" />
          <i class="span" :style="{ left: pos(it.min) + '%', width: (entered ? Math.max(0.6, pos(it.max) - pos(it.min)) : 0) + '%' }" />
          <i class="avg" :style="{ left: (entered ? pos(it.avg) : 0) + '%' }" />
        </span>
      </li>
    </ul>
    <span class="axis"><span v-for="(a, i) in axis" :key="i">{{ i === 4 && unit ? `${a} ${unit}` : a }}</span></span>
  </div>
</template>

<style scoped>
ul { list-style: none; margin: 0; padding: 0; }
li { padding: 10px 0 14px; cursor: pointer; }
li + li { border-top: 1px solid var(--line-soft); }
li:hover .name { color: var(--accent); }
.row { display: flex; justify-content: space-between; align-items: baseline; gap: 16px; margin-bottom: 10px; }
.name { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font: 400 15px/1.3 var(--serif); transition: color 0.15s; }
.val { white-space: nowrap; font: 400 13px/1 var(--serif); color: var(--muted); }
.val strong { margin: 0 8px 0 2px; font: 400 19px/1 var(--serif); color: var(--ink); font-variant-numeric: tabular-nums; }
.track { position: relative; display: block; height: 10px; border-radius: 3px; background: rgba(26, 26, 24, 0.07); }
.tick { position: absolute; bottom: 0; width: 1px; height: 5px; background: rgba(26, 26, 24, 0.16); }
.tick.major { height: 10px; }
.span {
  position: absolute;
  inset: 0 auto 0 0;
  border-radius: 3px;
  background: rgba(26, 26, 24, 0.28);
  transition: width 0.9s cubic-bezier(0.33, 1, 0.68, 1);
}
.avg {
  position: absolute;
  top: 50%;
  width: 12px;
  height: 12px;
  margin: -6px 0 0 -6px;
  border-radius: 50%;
  background: var(--ink);
  box-shadow: 0 0 0 3px var(--surface);
  transition: left 0.9s cubic-bezier(0.33, 1, 0.68, 1);
}
.axis {
  display: flex;
  justify-content: space-between;
  margin-top: 12px;
  font: 400 12px/1 var(--serif);
  color: var(--muted);
  font-variant-numeric: tabular-nums;
}
@media (prefers-reduced-motion: reduce) { .span, .avg { transition: none; } }
</style>
