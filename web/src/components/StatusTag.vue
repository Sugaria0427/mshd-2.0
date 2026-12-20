<script setup>
import { computed } from "vue";

const props = defineProps({ status: { type: String, default: "" } });

const SUCCESS = ["有效", "成功", "已完成", "SUCCESS", "PASSED", "COMPLETED", "ACKNOWLEDGED"];
const WARNING = ["待校核", "部分成功"];
const DANGER = ["失败", "全部失败", "FAILED", "ABORTED", "DENIED"];
const PRIMARY = ["已受理", "SENT", "RUNNING", "READY"];

const type = computed(() => {
  if (SUCCESS.includes(props.status)) return "success";
  if (WARNING.includes(props.status)) return "warning";
  if (DANGER.includes(props.status)) return "danger";
  if (PRIMARY.includes(props.status)) return "primary";
  return "info";
});
</script>

<template>
  <el-tag :type="type" size="small" disable-transitions>{{ status }}</el-tag>
</template>
