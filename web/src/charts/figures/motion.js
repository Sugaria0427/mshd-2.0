import { onMounted, ref, watch } from "vue";

const reduced = () => typeof matchMedia === "function" && matchMedia("(prefers-reduced-motion: reduce)").matches;

// 数值变化时从旧值滚动到新值；整数保持整数，小数保留原有位数。
export function useCountUp(source, duration = 900) {
  const shown = ref(0);
  let frame = 0;
  watch(source, (to, from) => {
    const target = Number(to);
    if (!Number.isFinite(target)) { shown.value = to; return; }
    const start = Number(from) || 0;
    const digits = (String(to).split(".")[1] || "").length;
    cancelAnimationFrame(frame);
    if (reduced()) { shown.value = target; return; }
    const t0 = performance.now();
    const step = now => {
      const k = Math.min(1, (now - t0) / duration);
      const eased = 1 - Math.pow(1 - k, 3);
      shown.value = Number((start + (target - start) * eased).toFixed(digits));
      if (k < 1) frame = requestAnimationFrame(step);
    };
    frame = requestAnimationFrame(step);
  }, { immediate: true });
  return shown;
}

// 挂载后下一帧置为 true，用来触发填充、升起等入场过渡。
export function useEntered() {
  const entered = ref(false);
  onMounted(() => requestAnimationFrame(() => requestAnimationFrame(() => { entered.value = true; })));
  return entered;
}

export const INK_FILL = "rgba(26, 26, 24, 0.82)";
export const TRACK = "rgba(26, 26, 24, 0.07)";
export const OCHRE = "#cd9c34";
export const TERRACOTTA = "#cd6f49";
export const COVER_RAMP = ["#86aebd", "#5f97ad", "#3f7d97", "#2a6580", "#1a4d66"];
