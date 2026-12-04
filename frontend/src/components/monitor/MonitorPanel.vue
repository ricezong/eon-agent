<script setup lang="ts">
import RecapSection from './sections/RecapSection.vue'
import EnvironmentSection from './sections/EnvironmentSection.vue'
import OutputsSection from './sections/OutputsSection.vue'
import BrowsedPagesSection from './sections/BrowsedPagesSection.vue'
import SourcesSection from './sections/SourcesSection.vue'

// 分类顺序：回顾、环境信息、产出、网页查询、来源。
const sections = [RecapSection, EnvironmentSection, OutputsSection, BrowsedPagesSection, SourcesSection]
</script>

<template>
  <div class="monitor">
    <component :is="section" v-for="(section, i) in sections" :key="i" />
  </div>
</template>

<style scoped>
.monitor { display: flex; flex-direction: column; }
</style>
