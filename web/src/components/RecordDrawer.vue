<script setup>
import { computed, onBeforeUnmount, reactive, ref, watch } from "vue";
import { ElMessage } from "element-plus";
import { api, apiJson, fetchMediaBlob, formatTime, valueText } from "@/api";
import { hasRole } from "@/session";
import { notifyDataChanged, ui } from "@/ui";
import StatusTag from "./StatusTag.vue";

const current = ref(null);
const versions = ref([]);
const viewing = ref(null);
const loading = ref(false);
const media = reactive({ url: "", type: "", text: "", error: "", loading: false });
const correction = reactive({ indicator_value: "", unit: "", reason: "" });
const saving = ref(false);

const canEdit = computed(() => hasRole("ADMIN", "MANAGER"));
const isHistorical = computed(() => viewing.value && current.value && viewing.value.version_no !== current.value.version_no);

const segments = computed(() => {
  const v = viewing.value;
  if (!v) return [];
  const code = v.business_code || "";
  return [
    { key: "region", digits: code.slice(0, 12), meaning: v.region_name },
    { key: "time", digits: code.slice(12, 26), meaning: formatTime(v.quake_time) },
    { key: "source", digits: code.slice(26, 29), meaning: v.source_name },
    { key: "carrier", digits: code.slice(29, 30), meaning: v.carrier_name },
    { key: "disaster", digits: code.slice(30, 36), meaning: `${v.subtype_name} · ${v.indicator_name}` },
  ];
});

const coordinates = computed(() => {
  const v = viewing.value;
  if (v?.latitude == null || v?.longitude == null) return "—";
  return `${v.longitude}°E, ${v.latitude}°N（${v.coordinate_source || "已标注"}）`;
});

function releaseMedia() {
  if (media.url) URL.revokeObjectURL(media.url);
  Object.assign(media, { url: "", type: "", text: "", error: "", loading: false });
}

async function loadMedia(v) {
  releaseMedia();
  if (!v?.media_name) return;
  media.loading = true;
  try {
    const blob = await fetchMediaBlob(current.value.record_id, v.version_no);
    if (blob.type.startsWith("text/")) media.text = await blob.text();
    else media.url = URL.createObjectURL(blob);
    media.type = blob.type;
  } catch (err) {
    media.error = err.message;
  } finally {
    media.loading = false;
  }
}

function view(v) {
  viewing.value = v;
  loadMedia(v);
}

async function load(id) {
  loading.value = true;
  try {
    const [detail, list] = await Promise.all([api(`/records/${id}`), api(`/records/${id}/versions`)]);
    current.value = detail;
    versions.value = list || [];
    Object.assign(correction, { indicator_value: detail.indicator_value || "", unit: detail.unit || "", reason: "" });
    view(detail);
  } catch (err) {
    ElMessage.error("打开记录失败：" + err.message);
    ui.drawerOpen = false;
  } finally {
    loading.value = false;
  }
}

async function submitCorrection() {
  if (!correction.indicator_value.trim() || !correction.reason.trim()) {
    ElMessage.warning("请填写新指标值和纠错原因");
    return;
  }
  saving.value = true;
  try {
    await apiJson(`/records/${current.value.record_id}/corrections`, "POST", {
      base_version: current.value.version_no,
      indicator_value: correction.indicator_value.trim(),
      unit: correction.unit.trim(),
      reason: correction.reason.trim(),
    });
    ElMessage.success("已生成新版本");
    notifyDataChanged();
    await load(current.value.record_id);
  } catch (err) {
    ElMessage.error(err.message);
  } finally {
    saving.value = false;
  }
}

async function restore() {
  saving.value = true;
  try {
    await apiJson(`/records/${current.value.record_id}/restore`, "POST", {});
    ElMessage.success("已恢复归档，原时效时间保持不变");
    notifyDataChanged();
    await load(current.value.record_id);
  } catch (err) {
    ElMessage.error(err.message);
  } finally {
    saving.value = false;
  }
}

watch(() => [ui.drawerOpen, ui.drawerId], ([open, id]) => {
  if (open && id) load(id);
});

function onClosed() {
  releaseMedia();
  current.value = null;
  viewing.value = null;
  versions.value = [];
}

onBeforeUnmount(releaseMedia);
</script>

<template>
  <el-drawer v-model="ui.drawerOpen" size="760px" :title="current ? `#${current.record_id} · ${current.region_name}` : '记录详情'" @closed="onClosed">
    <div v-loading="loading" class="drawer-body">
      <template v-if="viewing">
        <el-alert v-if="isHistorical" type="info" :closable="false" class="drawer-alert">
          <template #title>
            正在查看 v{{ viewing.version_no }}，当前为 v{{ current.version_no }}
            <el-button link type="primary" @click="view(current)">返回当前</el-button>
          </template>
        </el-alert>

        <div class="code-anatomy">
          <div v-for="s in segments" :key="s.key" :class="['seg', 'seg-' + s.key]">
            <code>{{ s.digits }}</code>
            <span>{{ s.meaning }}</span>
          </div>
        </div>

        <el-descriptions :column="2" class="drawer-section">
          <el-descriptions-item label="指标值"><strong>{{ valueText(viewing) }}</strong></el-descriptions-item>
          <el-descriptions-item label="状态">
            <StatusTag :status="viewing.quality_status" />
            <el-tag v-if="current.archived" size="small" type="info" class="ml-6">已归档</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="时效时间">{{ formatTime(viewing.effective_at) }}（{{ viewing.effective_time_basis || "接收" }}）</el-descriptions-item>
          <el-descriptions-item label="字典版本">v{{ viewing.dictionary_version || 1 }}</el-descriptions-item>
          <el-descriptions-item label="原始描述">{{ viewing.original_description || "—" }}</el-descriptions-item>
          <el-descriptions-item label="坐标">{{ coordinates }}</el-descriptions-item>
          <el-descriptions-item label="事件编号" :span="2"><code>{{ viewing.event_id || viewing.business_code.slice(0, 26) }}</code></el-descriptions-item>
        </el-descriptions>

        <section v-if="viewing.media_name" class="drawer-section">
          <h3>{{ viewing.media_name }}</h3>
          <div v-loading="media.loading" class="media-stage">
            <el-alert v-if="media.error" :title="media.error" type="error" :closable="false" />
            <img v-else-if="media.type.startsWith('image/')" :src="media.url" alt="">
            <audio v-else-if="media.type.startsWith('audio/')" :src="media.url" controls />
            <video v-else-if="media.type.startsWith('video/')" :src="media.url" controls />
            <pre v-else-if="media.text" class="code-block">{{ media.text }}</pre>
          </div>
        </section>

        <section class="drawer-section">
          <h3>版本</h3>
          <el-timeline>
            <el-timeline-item
              v-for="v in versions"
              :key="v.version_no"
              :timestamp="formatTime(v.effective_at)"
              :type="v.version_no === viewing.version_no ? 'primary' : ''"
              :hollow="v.version_no !== viewing.version_no"
            >
              <div class="version-row" @click="view(v)">
                <strong>v{{ v.version_no }}</strong>
                <span>{{ valueText(v) }}</span>
                <StatusTag :status="v.quality_status" />
              </div>
              <div v-if="v.correction" class="version-note">{{ v.correction.operator }}：{{ v.correction.reason }}</div>
            </el-timeline-item>
          </el-timeline>
        </section>

        <section v-if="canEdit && !isHistorical" class="drawer-section">
          <h3>纠错</h3>
          <el-form :model="correction" label-position="top" class="correction-form" @submit.prevent="submitCorrection">
            <el-form-item label="新指标值">
              <el-input v-model="correction.indicator_value" />
            </el-form-item>
            <el-form-item label="单位">
              <el-input v-model="correction.unit" />
            </el-form-item>
            <el-form-item label="原因" class="span-2">
              <el-input v-model="correction.reason" maxlength="200" />
            </el-form-item>
            <div class="span-2 form-actions">
              <el-button type="primary" native-type="submit" :loading="saving">提交新版本</el-button>
              <el-button v-if="current.archived" :loading="saving" @click="restore">恢复归档</el-button>
            </div>
          </el-form>
        </section>
      </template>
    </div>
  </el-drawer>
</template>
