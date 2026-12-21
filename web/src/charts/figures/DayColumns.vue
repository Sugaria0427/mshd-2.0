<script setup>
import { computed } from "vue";
import { INK_FILL, OCHRE, useEntered } from "./motion";

// 每日入库方块：墨色为有效，赭黄叠在上方为待校核；不足的槽位留空轨道。
const props = defineProps({
  days: { type: Array, default: () => [] },
  slots: { type: Number, default: 10 },
});

const entered = useEntered();
const list = computed(() => props.days.slice(-props.slots));
const max = computed(() => Math.max(1, ...list.value.map(d => d.valid_count + d.review_count)));
const padding = computed(() => Math.max(0, props.slots - list.value.length));
const columns = computed(() => padding.value + list.value.length);
</script>

<template>
  <div class="days">
    <div class="legend">
      <span><i :style="{ background: INK_FILL }" />有效</span>
      <span><i :style="{ background: OCHRE }" />待校核</span>
    </div>
    <div class="blocks" :style="{ gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }">
      <i v-for="n in padding" :key="'pad' + n" class="block" />
      <el-tooltip v-for="(d, i) in list" :key="d.day" effect="light" placement="top">
        <template #content>
          <div class="tip-title">{{ d.day }}</div>
          <div class="tip-row"><span>有效</span><strong>{{ d.valid_count }}</strong></div>
          <div class="tip-row"><span>待校核</span><strong>{{ d.review_count }}</strong></div>
        </template>
        <i class="block">
          <i
            class="stack"
            :style="{ height: (entered ? ((d.valid_count + d.review_count) / max) * 100 : 0) + '%', transitionDelay: i * 60 + 'ms' }"
          >
            <i v-if="d.review_count" class="part" :style="{ flexGrow: d.review_count, background: OCHRE }" />
            <i v-if="d.valid_count" class="part" :style="{ flexGrow: d.valid_count, background: INK_FILL }" />
          </i>
        </i>
      </el-tooltip>
    </div>
    <span class="axis">
      <span>{{ list[0]?.day.slice(5) }}</span>
      <span>{{ list[list.length - 1]?.day.slice(5) }}</span>
    </span>
  </div>
</template>

<style scoped>
.legend {
  display: flex;
  justify-content: flex-end;
  gap: 14px;
  margin-bottom: 10px;
  font: 400 12.5px/1 var(--serif);
  color: var(--ink-2);
}
.legend i {
  display: inline-block;
  width: 8px;
  height: 8px;
  margin-right: 6px;
  border-radius: 2px;
}
.blocks { display: grid; gap: 6px; height: 92px; }
.block {
  position: relative;
  display: block;
  border-radius: 5px;
  background: rgba(26, 26, 24, 0.07);
  overflow: hidden;
}
.stack {
  position: absolute;
  inset: auto 0 0 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
  transition: height 0.9s cubic-bezier(0.33, 1, 0.68, 1);
}
.part { display: block; flex-basis: 0; border-radius: 5px; min-height: 3px; }
.axis {
  display: flex;
  justify-content: space-between;
  margin-top: 10px;
  font: 400 12px/1 var(--serif);
  color: var(--muted);
}
@media (prefers-reduced-motion: reduce) { .stack { transition: none; } }
</style>
