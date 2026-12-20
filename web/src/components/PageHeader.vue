<script setup>
import { computed } from "vue";
import { useRoute } from "vue-router";

const props = defineProps({ title: { type: String, default: "" } });
const route = useRoute();
const text = computed(() => props.title || route.meta.title || "");
</script>

<template>
  <header class="page-header">
    <h1>{{ text }}</h1>
    <div class="page-actions"><slot /></div>
  </header>
</template>
