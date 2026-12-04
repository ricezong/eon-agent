<script setup lang="ts">
import { computed, ref } from 'vue'
import Icon from '@/icons/Icon.vue'
import type { FetchItemView, SearchHitView } from '@/api/types'
import type { ToolItem } from '@/stores/chat'
import { plainContent, toolHeadline } from '@/utils/toolPresentation'

const props = defineProps<{ item: ToolItem }>()
// 组件内折叠态；ChatStream 用稳定 key 保证不会串到其他工具。
const open = ref(false)

const headline = computed(() => toolHeadline(props.item))
const body = computed(() => plainContent(props.item.content))
const searchHits = computed<SearchHitView[]>(() =>
  props.item.view?.type === 'search_results' ? props.item.view.items : [])
const fetchItems = computed<FetchItemView[]>(() =>
  props.item.view?.type === 'fetch_results' ? props.item.view.items : [])
const hasView = computed(() => searchHits.value.length > 0 || fetchItems.value.length > 0)

function domain(url: string): string {
  try { return new URL(url).hostname } catch { return url }
}
</script>

<template>
  <div class="tool stream-row" :class="headline.tone">
    <button
      class="row-head" type="button" :aria-expanded="open"
      :title="headline.title" @click="open = !open"
    >
      <Icon class="row-icon" :name="headline.icon" :size="15" />
      <span class="row-action">{{ headline.action }}</span>
      <span class="row-subject" :title="headline.subject">{{ headline.subject }}</span>
      <Icon class="row-chevron" :name="open ? 'chevron-down' : 'chevron-right'" :size="13" />
    </button>

    <div v-if="open" class="tool-detail">
      <div class="tool-meta muted mono">{{ headline.title }}</div>

      <div v-if="item.args" class="tool-section">
        <div class="tool-section-title muted">调用参数</div>
        <pre class="tool-pre mono">{{ item.args }}</pre>
      </div>

      <ol v-if="searchHits.length" class="hit-list">
        <li v-for="(hit, i) in searchHits" :key="`${hit.url}-${i}`">
          <span class="hit-num mono">{{ i + 1 }}</span>
          <div class="hit-main">
            <a :href="hit.url" target="_blank" rel="noopener noreferrer">{{ hit.title || hit.url }}</a>
            <span class="hit-meta muted">{{ hit.date ? hit.date + ' · ' : '' }}{{ domain(hit.url) }}</span>
          </div>
        </li>
      </ol>

      <ul v-if="fetchItems.length" class="fetch-list">
        <li v-for="(entry, i) in fetchItems" :key="`${entry.url}-${i}`" :class="{ failed: !entry.ok }">
          <Icon :name="entry.ok ? 'check' : 'warning'" :size="13" />
          <span class="fetch-host">{{ entry.host || entry.url }}</span>
          <span class="fetch-meta muted">{{ entry.ok ? `${entry.chars} 字` : (entry.reason || '抓取失败') }}</span>
        </li>
      </ul>

      <div v-if="hasView" class="tool-section">
        <div class="tool-section-title muted">原始结果{{ item.truncated ? '（已截断）' : '' }}</div>
        <pre class="tool-pre mono">{{ body || '无输出内容' }}</pre>
      </div>
      <div v-else-if="body" class="tool-section">
        <div class="tool-section-title muted">结果{{ item.truncated ? '（已截断）' : '' }}</div>
        <pre class="tool-pre mono">{{ body }}</pre>
      </div>
      <div v-else-if="item.status !== 'running' && item.status !== 'preparing'" class="tool-empty muted">
        无输出内容
      </div>

      <p v-if="item.truncated || item.view?.truncated" class="tool-note muted">
        内容超过展示上限，完整结果已留存，模型可按需读取。
      </p>
    </div>
  </div>
</template>

<style scoped>
.tool-detail {
  margin: 4px 0 2px 10px; padding: 4px 0 2px 12px;
  border-left: 2px solid var(--border);
}
.tool-meta { font-size: 11px; margin-bottom: 6px; }
.tool-section + .tool-section { margin-top: 8px; }
.tool-section-title { font-size: 11px; margin-bottom: 4px; }
.tool-pre {
  margin: 0; font-size: 12px; white-space: pre-wrap; word-break: break-word;
  max-height: 280px; overflow: auto;
  background: var(--code-bg); border: 1px solid var(--border);
  border-radius: var(--radius-sm); padding: 8px 10px;
}
.tool-empty { font-size: 12px; padding: 4px 0; }
.tool-note { font-size: 11px; margin: 8px 0 0; }
.hit-list, .fetch-list { list-style: none; margin: 6px 0; padding: 0; display: flex; flex-direction: column; gap: 6px; }
.hit-list li { display: flex; gap: 8px; align-items: flex-start; font-size: 12px; }
.hit-num { color: var(--muted); flex: 0 0 18px; }
.hit-main { display: flex; flex-direction: column; min-width: 0; }
.hit-main a { word-break: break-all; }
.hit-meta { font-size: 11px; }
.fetch-list li { display: flex; align-items: center; gap: 8px; font-size: 12px; color: var(--accent); }
.fetch-list li.failed { color: var(--danger); }
.fetch-host { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.fetch-meta { font-size: 11px; color: var(--muted); }
</style>
