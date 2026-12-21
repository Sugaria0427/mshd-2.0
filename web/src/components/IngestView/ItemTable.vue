<script setup>
import StatusTag from "@/components/StatusTag.vue";
import { openRecord } from "@/ui";

// 批次逐行校验结果：表格导入、开放接口、数据库游标与批次明细共用。
defineProps({
  items: { type: Array, default: () => [] },
  maxHeight: { type: [Number, String], default: 420 },
});
</script>

<template>
  <el-table :data="items" :max-height="maxHeight" empty-text="无明细">
    <el-table-column prop="line_no" label="行号" width="72" />
    <el-table-column label="业务编码" min-width="330">
      <template #default="{ row }">
        <span class="mono code">{{ row.business_code || "—" }}</span>
      </template>
    </el-table-column>
    <el-table-column label="结果" width="96">
      <template #default="{ row }">
        <StatusTag :status="row.result" />
      </template>
    </el-table-column>
    <el-table-column label="记录" width="120">
      <template #default="{ row }">
        <el-button v-if="row.record_id" link type="primary" @click="openRecord(row.record_id)">
          #{{ row.record_id }} · v{{ row.version_no }}
        </el-button>
        <span v-else class="muted">—</span>
      </template>
    </el-table-column>
    <el-table-column label="校验" min-width="260">
      <template #default="{ row }">
        <template v-if="row.errors?.length">
          <div v-for="(e, i) in row.errors" :key="i">
            <span class="seg-name mono">{{ e.segment }}</span>{{ e.reason }}
          </div>
        </template>
        <span v-else class="muted">通过</span>
      </template>
    </el-table-column>
  </el-table>
</template>

<style scoped>
.code { white-space: nowrap; }

.seg-name {
  margin-right: 6px;
  color: var(--el-color-danger);
  font-size: 12px;
}
</style>
