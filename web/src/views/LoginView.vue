<script setup>
import { reactive, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { apiJson } from "@/api";
import { homeRoute } from "@/router";
import { setSession } from "@/session";

const router = useRouter();
const route = useRoute();
const form = reactive({ username: "", password: "" });
const loading = ref(false);
const error = ref(route.query.expired ? "会话已失效，请重新登录" : "");

async function submit() {
  if (!form.username || !form.password) return;
  loading.value = true;
  error.value = "";
  try {
    const res = await apiJson("/auth/login", "POST", { username: form.username.trim(), password: form.password });
    setSession({ token: res.token, role: res.role, username: res.username || form.username.trim() });
    router.replace({ name: homeRoute() });
  } catch (err) {
    error.value = err.message;
    form.password = "";
  } finally {
    loading.value = false;
  }
}
</script>

<template>
  <div class="login">
    <div class="login-frame">
      <p class="login-eyebrow">MSHD 2.0</p>
      <h1>多源异构<br>灾情数据管理系统</h1>
      <form class="login-form" @submit.prevent="submit">
        <el-input v-model="form.username" placeholder="账号" size="large" autocomplete="username" />
        <el-input v-model="form.password" type="password" placeholder="密码" size="large" show-password autocomplete="current-password" />
        <el-alert v-if="error" :title="error" type="error" :closable="false" />
        <el-button type="primary" size="large" native-type="submit" :loading="loading">登录</el-button>
      </form>
    </div>
  </div>
</template>
