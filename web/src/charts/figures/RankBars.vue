<script setup>
import { computed } from "vue";
import { INK_FILL, useEntered } from "./motion";

// 排行条：名称和数值在上一行，细轨道在下；按数值降序。
const props = defineProps({
  items: { type: Array, default: () => [] },
  unit: { type: String, default: "" },
  color: { type: String, default: INK_FILL },
  format: { type: Function, default: v => v },
});
const emit = defineEmits(["select"]);

const entered = useEntered();
const sorted = computed(() => [...props.items].sort((a, b) => b.value - a.value));
const max = computed(() => Math.max(1e-9, ...sorted.value.map(i => i.value)));
</script>

<template>
  <ul class="ranks">
    <li v-for="(it, i) in sorted" :key="it.key" @click="emit('select', it)">
      <div class="row">
        <span class="name" :title="it.title || it.label">{{ it.label }}</span>
        <span class="val"><strong>{{ format(it.value) }}</strong><small v-if="unit">{{ unit }}</small></span>
      </div>
      <span class="track">
        <i class="fill" :style="{ width: (entered ? (it.value / max) * 100 : 0) + '%', background: it.color || color, transitionDelay: i * 50 + 'ms' }" />
      </span>
      <span v-if="it.note" class="note">{{ it.note }}</span>
    </li>
  </ul>
</template>

<style scoped>
.ranks { list-style: none; margin: 0; padding: 0; }
.ranks li { padding: 9px 0 11px; cursor: pointer; }
.ranks li + li { border-top: 1px solid var(--line-soft); }
.ranks li:hover .name { color: var(--accent); }
.row { display: flex; justify-content: space-between; align-items: baseline; gap: 16px; margin-bottom: 8px; }
.name {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font: 400 15px/1.3 var(--serif);
  color: var(--ink);
  transition: color 0.15s;
}
.val { white-space: nowrap; }
.val strong { font: 400 19px/1 var(--serif); font-variant-numeric: tabular-nums; }
.val small { margin-left: 4px; font: 400 13px/1 var(--serif); color: var(--muted); }
.track { position: relative; display: block; height: 6px; border-radius: 3px; background: rgba(26, 26, 24, 0.07); }
.fill {
  position: absolute;
  inset: 0 auto 0 0;
  border-radius: 3px;
  transition: width 0.9s cubic-bezier(0.33, 1, 0.68, 1);
}
.note { display: block; margin-top: 6px; font-size: 12px; color: var(--muted); }
@media (prefers-reduced-motion: reduce) { .fill { transition: none; } }
</style>
