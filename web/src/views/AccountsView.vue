<script setup>
import { computed, nextTick, onMounted, reactive, ref } from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import { api, apiJson } from "@/api";
import { ROLE_LABELS } from "@/session";
import PageHeader from "@/components/PageHeader.vue";
import RegionField from "@/components/RegionField.vue";

// 管理员账号为后端保留值，只能查看；可分配的角色只有这三种。
const ASSIGNABLE = ["MANAGER", "ANALYST", "REQUESTER"];

const accounts = ref([]);
const loading = ref(false);
const toggling = ref("");
const regionNames = reactive({});

async function resolveRegions(list) {
  const prefixes = [...new Set(list.map(a => a.region_prefix).filter(Boolean))].filter(p => !(p in regionNames));
  await Promise.all(prefixes.map(async p => {
    try {
      const items = await api("/regions/search?limit=5&q=" + encodeURIComponent(p));
      const hit = (items || []).find(i => i.code === p);
      regionNames[p] = hit ? hit.full_name || hit.name : "";
    } catch {
      regionNames[p] = "";
    }
  }));
}

async function load() {
  loading.value = true;
  try {
    accounts.value = (await api("/accounts")) || [];
    resolveRegions(accounts.value);
  } catch (err) {
    ElMessage.error("加载账户失败：" + err.message);
  } finally {
    loading.value = false;
  }
}

function isReserved(a) {
  return !ASSIGNABLE.includes(a.role);
}

function bodyOf(a, overrides = {}) {
  return {
    role: a.role,
    region_prefix: (a.region_prefix || "").trim(),
    event_code: (a.event_code || "").trim(),
    enabled: Boolean(a.enabled),
    ...overrides,
  };
}

async function toggle(a) {
  const next = !a.enabled;
  if (!next) {
    try {
      await ElMessageBox.confirm(`停用 ${a.username}？该账户的现有会话将立即失效。`, "停用账户", {
        confirmButtonText: "停用",
        cancelButtonText: "取消",
      });
    } catch {
      return;
    }
  }
  toggling.value = a.username;
  try {
    await apiJson("/accounts/" + encodeURIComponent(a.username), "PUT", bodyOf(a, { enabled: next }));
    ElMessage.success(`${a.username} 已${next ? "启用" : "停用"}`);
    await load();
  } catch (err) {
    ElMessage.error(err.message);
  } finally {
    toggling.value = "";
  }
}

// ---------- 新建 / 编辑 ----------
const dialog = reactive({ open: false, editing: false, saving: false });
const formRef = ref();
const form = reactive(blankForm());

function blankForm() {
  return { username: "", password: "", role: "MANAGER", region_prefix: "", event_code: "", enabled: true };
}

function validateUsername(_rule, value, callback) {
  if (dialog.editing) return callback();
  const name = String(value || "").trim().toLowerCase();
  if (accounts.value.some(a => a.username.toLowerCase() === name)) callback(new Error("账户已存在"));
  else callback();
}

const rules = computed(() => ({
  username: [
    { required: true, message: "请输入账户名", trigger: "blur" },
    { pattern: /^[A-Za-z0-9_-]{3,40}$/, message: "3–40 位字母、数字、- 或 _", trigger: "blur" },
    { validator: validateUsername, trigger: "blur" },
  ],
  password: [
    ...(dialog.editing ? [] : [{ required: true, message: "请输入密码", trigger: "blur" }]),
    { min: 12, max: 128, message: "12–128 位", trigger: "blur" },
  ],
  role: [{ required: true, message: "请选择角色", trigger: "change" }],
  region_prefix: [{ pattern: /^(\d{2}|\d{4}|\d{6}|\d{9}|\d{12})?$/, message: "2/4/6/9/12 位行政区编码", trigger: "change" }],
  event_code: [{ pattern: /^(\d{26})?$/, message: "26 位事件编码", trigger: "blur" }],
}));

function openCreate() {
  Object.assign(form, blankForm());
  dialog.editing = false;
  dialog.open = true;
  nextTick(() => formRef.value?.clearValidate());
}

function openEdit(a) {
  Object.assign(form, {
    username: a.username,
    password: "",
    role: a.role,
    region_prefix: a.region_prefix || "",
    event_code: a.event_code || "",
    enabled: Boolean(a.enabled),
  });
  dialog.editing = true;
  dialog.open = true;
  nextTick(() => formRef.value?.clearValidate());
}

async function submit() {
  try {
    await formRef.value.validate();
  } catch {
    return;
  }
  const username = form.username.trim();
  const body = bodyOf(form);
  if (form.password) body.password = form.password;
  dialog.saving = true;
  try {
    await apiJson("/accounts/" + encodeURIComponent(username), "PUT", body);
    ElMessage.success(`${username} 已保存`);
    dialog.open = false;
    form.password = "";
    await load();
  } catch (err) {
    ElMessage.error(err.message);
  } finally {
    dialog.saving = false;
  }
}

onMounted(load);
</script>

<template>
  <PageHeader>
    <el-button @click="load">刷新</el-button>
    <el-button type="primary" @click="openCreate">新建账户</el-button>
  </PageHeader>

  <section class="panel">
    <el-table v-loading="loading" :data="accounts" row-key="username" empty-text="暂无账户">
      <el-table-column label="账户" min-width="160">
        <template #default="{ row }"><strong>{{ row.username }}</strong></template>
      </el-table-column>
      <el-table-column label="角色" width="140">
        <template #default="{ row }">{{ ROLE_LABELS[row.role] || row.role }}</template>
      </el-table-column>
      <el-table-column label="地区范围" min-width="220">
        <template #default="{ row }">
          <template v-if="row.region_prefix">
            {{ regionNames[row.region_prefix] || row.region_prefix }}
            <span v-if="regionNames[row.region_prefix]" class="cell-sub mono">{{ row.region_prefix }}</span>
          </template>
          <span v-else class="muted">不限</span>
        </template>
      </el-table-column>
      <el-table-column label="事件范围" min-width="240">
        <template #default="{ row }">
          <span v-if="row.event_code" class="mono">{{ row.event_code }}</span>
          <span v-else class="muted">不限</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.enabled ? 'success' : 'info'" size="small" disable-transitions>{{ row.enabled ? "启用" : "停用" }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="" width="130" align="right">
        <template #default="{ row }">
          <template v-if="!isReserved(row)">
            <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
            <el-button
              link
              :type="row.enabled ? 'danger' : 'primary'"
              :loading="toggling === row.username"
              :disabled="!!toggling"
              @click="toggle(row)"
            >{{ row.enabled ? "停用" : "启用" }}</el-button>
          </template>
        </template>
      </el-table-column>
    </el-table>
  </section>

  <el-dialog v-model="dialog.open" :title="dialog.editing ? form.username : '新建账户'" width="520px">
    <el-form ref="formRef" :model="form" :rules="rules" label-width="80px" @submit.prevent="submit">
      <el-form-item label="账户名" prop="username">
        <el-input v-model="form.username" maxlength="40" :disabled="dialog.editing" autocomplete="off" />
      </el-form-item>
      <el-form-item label="密码" prop="password">
        <el-input
          v-model="form.password"
          type="password"
          show-password
          maxlength="128"
          autocomplete="new-password"
          :placeholder="dialog.editing ? '不修改' : ''"
        />
      </el-form-item>
      <el-form-item label="角色" prop="role">
        <el-select v-model="form.role">
          <el-option v-for="r in ASSIGNABLE" :key="r" :value="r" :label="ROLE_LABELS[r]" />
        </el-select>
      </el-form-item>
      <el-form-item label="地区范围" prop="region_prefix">
        <RegionField v-model="form.region_prefix" placeholder="不限" />
      </el-form-item>
      <el-form-item label="事件范围" prop="event_code">
        <el-input v-model="form.event_code" maxlength="26" placeholder="不限" class="mono" />
      </el-form-item>
      <el-form-item label="启用">
        <el-switch v-model="form.enabled" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dialog.open = false">取消</el-button>
      <el-button type="primary" :loading="dialog.saving" @click="submit">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.el-form :deep(.el-select) { width: 100%; }
</style>
