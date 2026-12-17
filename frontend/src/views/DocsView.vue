<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { downloadSkill, fetchDocs, type ApiDocs } from '@/api/client'
import { useProjectStore } from '@/stores/projects'

const projects = useProjectStore()
const maintainer = computed(() => projects.access === 'maintainer')
const docs = ref<ApiDocs | null>(null)
const phase = ref<'loading' | 'ready' | 'error'>('loading')
const error = ref('')
const copied = ref('')
const downloading = ref(false)
const downloadError = ref('')

const origin = window.location.origin
const specAddress = computed(() => `${origin}/api/openapi`)
const spec = computed(() => (docs.value ? JSON.stringify(docs.value.openapi, null, 2) : ''))
const paths = computed(() => {
  const document = docs.value?.openapi
  if (!document || typeof document !== 'object' || !('paths' in document)) return []
  const listed = (document as { paths?: Record<string, unknown> }).paths
  return listed ? Object.keys(listed) : []
})

onMounted(() => {
  if (!maintainer.value) {
    phase.value = 'ready'
    return
  }
  void load()
})

async function load() {
  phase.value = 'loading'
  try {
    docs.value = await fetchDocs()
    phase.value = 'ready'
    error.value = ''
  } catch (caught) {
    phase.value = 'error'
    error.value = caught instanceof Error ? caught.message : '接口文档没有读到。'
  }
}

async function download() {
  downloading.value = true
  downloadError.value = ''
  try {
    await downloadSkill()
  } catch (caught) {
    downloadError.value = caught instanceof Error ? caught.message : 'Skill 没有下载到。'
  } finally {
    downloading.value = false
  }
}

async function copy(label: string, text: string) {
  try {
    await navigator.clipboard.writeText(text)
    copied.value = label
  } catch {
    copied.value = ''
  }
}
</script>

<template>
  <main class="docs-page">
    <header class="head">
      <div class="title-row">
        <h1>OpenAPI</h1>
        <button v-if="maintainer && docs" type="button" :disabled="downloading" @click="download">
          {{ downloading ? '正在打包' : '下载 skill' }}
        </button>
      </div>
      <p>这是独立的 HTTP 接口。可以获取 issue 列表、给 issue 调度新目标、查询并回复人机确认、新建提案。</p>
      <p>下载的 zip 是 helix-openapi skill，里面写着每个接口的使用时机和调用方式，并带上当前的 OpenAPI 文档。</p>
      <p v-if="downloadError" class="warn">{{ downloadError }}</p>
    </header>
    <p v-if="!maintainer" class="note">只有维护者可以看接口文档。</p>
    <p v-else-if="phase === 'loading'" class="note">正在读取。</p>
    <p v-else-if="phase === 'error'" class="note">{{ error }}</p>
    <div v-else-if="docs" class="body">
      <section class="connect" aria-label="连接">
        <h2>连接</h2>
        <dl>
          <div>
            <dt>文档</dt>
            <dd>
              <code>{{ specAddress }}</code>
              <button type="button" @click="copy('spec', specAddress)">{{ copied === 'spec' ? '已复制' : '复制' }}</button>
            </dd>
          </div>
          <div>
            <dt>接口</dt>
            <dd>
              <ul>
                <li v-for="path in paths" :key="path"><code>{{ origin }}{{ path }}</code></li>
              </ul>
            </dd>
          </div>
          <div>
            <dt>请求头</dt>
            <dd><code>Authorization: Bearer {{ docs.mcp.token || '<HELIX_MCP_TOKEN>' }}</code></dd>
          </div>
        </dl>
        <p v-if="!docs.mcp.configured" class="warn">还没有配置 HELIX_MCP_TOKEN，现在连不上。</p>
        <p class="note">Agent 仍可以走 /mcp。那是另一条协议，不在这份 OpenAPI 里。</p>
      </section>
      <section class="spec" aria-label="OpenAPI">
        <header>
          <h2>openapi.json</h2>
          <button type="button" @click="copy('body', spec)">{{ copied === 'body' ? '已复制' : '复制' }}</button>
        </header>
        <pre>{{ spec }}</pre>
      </section>
    </div>
  </main>
</template>

<style scoped>
.docs-page {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
}

.head h1,
.connect h2,
.spec h2 {
  margin: 0;
}

.title-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.head h1 {
  font-size: 28px;
}

.title-row button {
  margin: 0;
}

.connect h2,
.spec h2 {
  font-size: 18px;
}

.head p,
.note,
.warn {
  margin: 6px 0 0;
  color: var(--muted);
  font-size: 13px;
}

.warn {
  color: var(--warn);
}

.body {
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-height: 0;
  margin-top: 16px;
  overflow: auto;
}

.connect,
.spec {
  padding: 16px;
  border: 1px solid var(--line);
  border-radius: 16px;
  background: var(--surface);
}

dl {
  display: grid;
  gap: 10px;
  margin: 14px 0 0;
}

dl div {
  display: grid;
  grid-template-columns: 72px minmax(0, 1fr);
  gap: 8px;
  align-items: start;
}

dt {
  color: var(--muted);
  font-size: 13px;
}

dd {
  margin: 0;
  min-width: 0;
}

code,
pre {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
}

dd code {
  overflow-wrap: anywhere;
}

ul {
  margin: 0;
  padding: 0;
  list-style: none;
}

li + li {
  margin-top: 6px;
}

button {
  margin-left: 8px;
  padding: 2px 8px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--paper);
  color: var(--ink);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}

.spec header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.spec header button {
  margin: 0;
}

pre {
  margin: 12px 0 0;
  padding: 12px;
  overflow: auto;
  border-radius: 12px;
  background: var(--paper);
  white-space: pre;
}
</style>
