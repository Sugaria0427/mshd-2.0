<script setup>
import { useEntered } from "./motion";

// 受灾程度：每行一根按等级分段的比例条，共用顶部图例；等级用赤陶顺序色阶。
const props = defineProps({
  rows: { type: Array, default: () => [] },
  levels: { type: Array, required: true },
  colors: { type: Object, required: true },
});
const emit = defineEmits(["select"]);
const entered = useEntered();
const total = r => props.levels.reduce((s, l) => s + (r.counts[l] || 0), 0);
</script>

<template>
  <div class="levels">
    <div class="legend">
      <span v-for="l in levels" :key="l"><i :style="{ background: colors[l] }" />{{ l }}</span>
    </div>
    <ul>
      <li v-for="r in rows" :key="r.key" @click="emit('select', r)">
        <div class="row">
          <span class="name" :title="r.label">{{ r.label }}</span>
          <span class="val"><strong>{{ total(r) }}</strong><small>条</small></span>
        </div>
        <div class="bar">
          <template v-for="(l, i) in levels" :key="l">
            <el-tooltip v-if="r.counts[l]" effect="light" placement="top" :content="`${l} · ${r.counts[l]} 条`">
              <i class="lv-part" :style="{ flexGrow: entered ? r.counts[l] : 0.0001, background: colors[l], transitionDelay: i * 60 + 'ms' }" />
            </el-tooltip>
          </template>
        </div>
      </li>
    </ul>
  </div>
</template>

<style scoped>
.legend { display: flex; flex-wrap: wrap; gap: 16px; margin-bottom: 6px; font: 400 13px/1 var(--serif); color: var(--ink-2); }
.legend i { display: inline-block; width: 9px; height: 9px; margin-right: 6px; border-radius: 2px; }
ul { list-style: none; margin: 0; padding: 0; }
li { padding: 12px 0 14px; cursor: pointer; }
li + li { border-top: 1px solid var(--line-soft); }
li:hover .name { color: var(--accent); }
.row { display: flex; justify-content: space-between; align-items: baseline; gap: 16px; margin-bottom: 9px; }
.name { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font: 400 15px/1.3 var(--serif); transition: color 0.15s; }
.val strong { font: 400 19px/1 var(--serif); font-variant-numeric: tabular-nums; }
.val small { margin-left: 4px; font: 400 13px/1 var(--serif); color: var(--muted); }
.bar { display: flex; gap: 3px; height: 12px; }
.lv-part { display: block; flex-basis: 0; min-width: 4px; border-radius: 3px; transition: flex-grow 0.9s cubic-bezier(0.33, 1, 0.68, 1); }
@media (prefers-reduced-motion: reduce) { .lv-part { transition: none; } }
</style>
