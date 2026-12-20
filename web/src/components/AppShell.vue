<script setup>
import { computed, onMounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import { api, lastResponse, loadCatalog } from "@/api";
import { appRoutes } from "@/router";
import { ROLE_LABELS, clearSession, hasRole, session } from "@/session";
import { ui } from "@/ui";
import RecordDrawer from "./RecordDrawer.vue";

const route = useRoute();
const router = useRouter();
const traceOpen = ref(false);

// 系统管理类页面收进下拉菜单，其余平铺在顶栏。
const ADMIN_GROUP = 5;
const visible = computed(() => appRoutes.filter(r => hasRole(r.meta.roles)));
const primary = computed(() => visible.value.filter(r => r.meta.group !== ADMIN_GROUP));
const admin = computed(() => visible.value.filter(r => r.meta.group === ADMIN_GROUP));
const adminActive = computed(() => admin.value.some(r => r.name === route.name));

const traceBody = computed(() => {
  const t = lastResponse.value;
  if (!t) return "";
  return typeof t.body === "string" ? t.body : JSON.stringify(t.body, null, 2);
});

async function refreshExceptionCount() {
  if (!hasRole("ADMIN", "MANAGER")) return;
  try {
    ui.exceptionCount = (await api("/ingest/exceptions")).length;
  } catch { /* 计数失败不打断页面 */ }
}

function onUserCommand(cmd) {
  if (cmd === "trace") traceOpen.value = true;
  if (cmd === "logout") {
    clearSession();
    router.replace({ name: "login" });
  }
}

onMounted(async () => {
  try {
    await loadCatalog();
  } catch (err) {
    ElMessage.error("同步编码字典失败：" + err.message);
  }
  refreshExceptionCount();
});

watch(() => ui.dataVersion, refreshExceptionCount);
</script>

<template>
  <header class="topbar">
    <div class="topbar-inner">
      <router-link to="/" class="brand">MSHD</router-link>
      <nav class="nav">
        <router-link v-for="r in primary" :key="r.name" :to="{ name: r.name }" class="nav-item">
          {{ r.meta.title }}<span v-if="r.name === 'ingest' && ui.exceptionCount" class="nav-count">{{ ui.exceptionCount }}</span>
        </router-link>
        <el-dropdown v-if="admin.length" trigger="click" @command="name => router.push({ name })">
          <span :class="['nav-more', { active: adminActive }]">系统</span>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item v-for="r in admin" :key="r.name" :command="r.name">{{ r.meta.title }}</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </nav>
      <el-dropdown trigger="click" @command="onUserCommand">
        <span class="who">{{ session.username }}<span>{{ ROLE_LABELS[session.role] || session.role }}</span></span>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item command="trace">接口日志</el-dropdown-item>
            <el-dropdown-item command="logout" divided>退出登录</el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
    </div>
  </header>

  <main class="page">
    <router-view />
  </main>

  <RecordDrawer />

  <el-drawer v-model="traceOpen" title="接口日志" size="540px">
    <template v-if="lastResponse">
      <p class="trace-meta">{{ lastResponse.at }} · {{ lastResponse.method }} {{ lastResponse.path }} · {{ lastResponse.status }}</p>
      <pre class="code-block">{{ traceBody }}</pre>
    </template>
    <el-empty v-else description="尚未发起请求" />
  </el-drawer>
</template>
