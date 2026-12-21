<script setup>
import { toRef } from "vue";
import { useCountUp } from "./motion";

// 编号标签 + 大号衬线数字在左，小图在右。
const props = defineProps({
  tag: { type: String, required: true },
  value: { type: [Number, String], default: 0 },
  unit: { type: String, default: "" },
  tone: { type: String, default: "" },
  link: { type: Boolean, default: false },
});
defineEmits(["open"]);
const shown = useCountUp(toRef(props, "value"));
</script>

<template>
  <div :class="['figure', tone && `tone-${tone}`, { link }]" @click="link && $emit('open')">
    <div class="figure-text">
      <span class="figure-tag">{{ tag }}</span>
      <span class="figure-value"><span class="figure-n">{{ shown }}</span><span v-if="unit" class="figure-unit">{{ unit }}</span></span>
    </div>
    <div class="figure-viz"><slot /></div>
  </div>
</template>

<style scoped>
.figure {
  display: grid;
  grid-template-columns: minmax(0, 0.9fr) minmax(0, 1.1fr);
  gap: 28px;
  min-height: 176px;
  padding: 26px 30px 28px;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: 18px;
  transition: border-color 0.15s;
}
.figure.link { cursor: pointer; }
.figure.link:hover { border-color: rgba(26, 26, 24, 0.3); }

.figure-text { display: flex; flex-direction: column; gap: 18px; }
.figure-tag { font: 400 13.5px/1.4 var(--serif); color: var(--muted); }
.figure-value { display: flex; align-items: baseline; gap: 7px; white-space: nowrap; }
.figure-n {
  font: 400 52px/0.9 var(--serif);
  letter-spacing: -0.035em;
  font-variant-numeric: tabular-nums lining-nums;
  color: var(--ink);
}
.figure-unit { font: 400 19px/1 var(--serif); color: var(--muted); }
.tone-caution .figure-n { color: var(--caution); }
.tone-alert .figure-n { color: var(--alert); }

.figure-viz { align-self: end; min-width: 0; }

@media (max-width: 1100px) {
  .figure { grid-template-columns: 1fr; }
}
</style>
