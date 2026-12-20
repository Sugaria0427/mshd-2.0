<script setup>
import { computed } from "vue";
import { INK_FILL, useEntered } from "./motion";

// 一根带刻度的轨道：value / total 的占比，右上角胶囊标注。
const props = defineProps({
  value: { type: Number, default: 0 },
  total: { type: Number, default: 0 },
  color: { type: String, default: INK_FILL },
  chip: { type: String, default: "" },
  unit: { type: String, default: "" },
});

const entered = useEntered();
const share = computed(() => (props.total > 0 ? Math.min(1, props.value / props.total) : 0));
const ticks = Array.from({ length: 11 }, (_, i) => i * 10);
const axis = computed(() => ["0", props.unit ? `${props.total} ${props.unit}` : String(props.total)]);
</script>

<template>
  <div class="meter">
    <div class="plot">
      <span v-if="chip" class="chip">{{ chip }}</span>
    </div>
    <el-tooltip effect="light" placement="top" :content="`${value} / ${total}（${Math.round(share * 100)}%）`">
      <span class="track">
        <i v-for="t in ticks" :key="t" :class="['tick', { major: t % 50 === 0 }]" :style="{ left: t + '%' }" />
        <i class="fill" :style="{ width: (entered ? share * 100 : 0) + '%', background: color }" />
      </span>
    </el-tooltip>
    <span class="axis"><span v-for="(a, i) in axis" :key="i">{{ a }}</span></span>
  </div>
</template>

<style scoped>
.plot { position: relative; height: 56px; }
.chip {
  position: absolute;
  top: 0;
  right: 0;
  padding: 5px 10px;
  background: var(--paper);
  box-shadow: inset 0 0 0 1px var(--line);
  border-radius: 999px;
  font: 400 13px/1 var(--serif);
  color: var(--ink-2);
  font-variant-numeric: tabular-nums;
}
.pin {
  position: absolute;
  bottom: 0;
  width: 1px;
  height: 26px;
  opacity: 0.55;
  transition: left 1s cubic-bezier(0.33, 1, 0.68, 1);
}
.track {
  position: relative;
  display: block;
  height: 10px;
  border-radius: 3px;
  background: rgba(26, 26, 24, 0.07);
  cursor: default;
}
.tick {
  position: absolute;
  bottom: 0;
  width: 1px;
  height: 5px;
  background: rgba(26, 26, 24, 0.18);
}
.tick.major { height: 10px; }
.fill {
  position: absolute;
  inset: 0 auto 0 0;
  border-radius: 3px;
  transition: width 1s cubic-bezier(0.33, 1, 0.68, 1);
}
.axis {
  display: flex;
  justify-content: space-between;
  margin-top: 10px;
  font: 400 12px/1 var(--serif);
  color: var(--muted);
  font-variant-numeric: tabular-nums;
}
@media (prefers-reduced-motion: reduce) {
  .fill, .pin { transition: none; }
}
</style>
