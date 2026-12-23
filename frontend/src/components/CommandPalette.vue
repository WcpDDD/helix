<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { fetchTasks } from '@/api/client'
import { useProjectStore } from '@/stores/projects'
import type { Task } from '@/data/tasks'

const props = defineProps<{
  open: boolean
  maintainer: boolean
}>()

const emit = defineEmits<{
  close: []
  create: []
  help: []
}>()

const router = useRouter()
const projects = useProjectStore()
const query = ref('')
const active = ref(0)
const tasks = ref<Task[]>([])
const loading = ref(false)
const inputEl = ref<HTMLInputElement | null>(null)

type Item = {
  id: string
  group: string
  label: string
  hint?: string
  run: () => void
}

const pages = computed(() => {
  const items: Item[] = [
    { id: 'go-home', group: '前往', label: '首页', hint: 'G H', run: () => go('/') },
    { id: 'go-tasks', group: '前往', label: '任务', hint: 'G T', run: () => go('/tasks') },
    { id: 'go-hitl', group: '前往', label: '待确认', hint: 'G I', run: () => go('/tasks?queue=hitl') },
    { id: 'go-releases', group: '前往', label: '发布计划', hint: 'G R', run: () => go('/releases') },
    { id: 'go-skills', group: '前往', label: 'Skill', run: () => go('/skills') },
    { id: 'go-members', group: '前往', label: '成员', hint: 'G M', run: () => go('/members') },
    { id: 'go-agents', group: '前往', label: 'Agent', run: () => go('/agents') },
    { id: 'go-workers', group: '前往', label: 'Worker', run: () => go('/workers') },
    { id: 'go-schedule', group: '前往', label: '调度', run: () => go('/schedule') },
    { id: 'go-duties', group: '前往', label: '定时', run: () => go('/duties') },
    { id: 'go-account', group: '前往', label: '账号', run: () => go('/account') },
    { id: 'go-project', group: '前往', label: '管理项目', run: () => go('/project') },
  ]
  if (props.maintainer) {
    items.push(
      { id: 'go-observe', group: '前往', label: '观测', run: () => go('/observe') },
      { id: 'go-docs', group: '前往', label: '接口', run: () => go('/docs') },
    )
  }
  return items
})

const actions = computed<Item[]>(() => [
  { id: 'act-create', group: '操作', label: '创建任务', hint: 'C', run: () => { emit('close'); emit('create') } },
  { id: 'act-help', group: '操作', label: '查看快捷键', hint: '?', run: () => { emit('close'); emit('help') } },
  ...projects.projects.map((project) => ({
    id: `project-${project.id}`,
    group: '项目',
    label: project.name,
    hint: project.id === projects.currentId ? '当前' : undefined,
    run: () => {
      emit('close')
      if (project.id !== projects.currentId) void projects.use(project.id)
    },
  })),
])

const taskItems = computed<Item[]>(() =>
  tasks.value.map((task) => ({
    id: `task-${task.code}`,
    group: '任务',
    label: `#${task.code}  ${task.description}`,
    hint: task.status,
    run: () => go(`/tasks/${task.code}`),
  })),
)

const items = computed(() => {
  const q = query.value.trim().toLowerCase()
  const all = [...actions.value, ...pages.value, ...taskItems.value]
  if (!q) return [...actions.value, ...pages.value, ...taskItems.value.slice(0, 8)]
  return all.filter((item) => `${item.label} ${item.hint ?? ''} ${item.group}`.toLowerCase().includes(q)).slice(0, 20)
})

watch(
  () => props.open,
  async (open) => {
    if (!open) return
    query.value = ''
    active.value = 0
    loading.value = true
    try {
      tasks.value = await fetchTasks()
    } catch {
      tasks.value = []
    } finally {
      loading.value = false
    }
    await nextTick()
    inputEl.value?.focus()
  },
)

watch(items, () => {
  active.value = 0
})

function go(path: string) {
  emit('close')
  void router.push(path)
}

function move(step: number) {
  if (items.value.length === 0) return
  active.value = (active.value + step + items.value.length) % items.value.length
}

function choose() {
  items.value[active.value]?.run()
}

function onKey(event: KeyboardEvent) {
  if (!props.open) return
  if (event.key === 'Escape') {
    event.preventDefault()
    emit('close')
    return
  }
  if (event.key === 'ArrowDown') {
    event.preventDefault()
    move(1)
    return
  }
  if (event.key === 'ArrowUp') {
    event.preventDefault()
    move(-1)
    return
  }
  if (event.key === 'Enter') {
    event.preventDefault()
    choose()
  }
}

onMounted(() => window.addEventListener('keydown', onKey))
onUnmounted(() => window.removeEventListener('keydown', onKey))
</script>

<template>
  <div v-if="open" class="palette-mask" @pointerdown.self="emit('close')">
    <div class="palette" role="dialog" aria-modal="true" aria-label="命令菜单">
      <input
        ref="inputEl"
        v-model="query"
        type="search"
        placeholder="搜索任务、页面或操作"
        aria-label="搜索任务、页面或操作"
      />
      <p v-if="loading" class="palette-note">正在读取任务。</p>
      <p v-else-if="items.length === 0" class="palette-note">没有匹配的结果。</p>
      <ul v-else role="listbox">
        <li v-for="(item, index) in items" :key="item.id">
          <button
            type="button"
            role="option"
            :aria-selected="index === active"
            :class="{ on: index === active }"
            @mouseenter="active = index"
            @click="item.run"
          >
            <span class="group">{{ item.group }}</span>
            <span class="label">{{ item.label }}</span>
            <span v-if="item.hint" class="hint">{{ item.hint }}</span>
          </button>
        </li>
      </ul>
    </div>
  </div>
</template>

<style scoped>
.palette-mask {
  position: fixed;
  inset: 0;
  z-index: 40;
  display: grid;
  place-items: start center;
  padding: 12vh 16px 16px;
  background: rgb(26 31 28 / 28%);
}

.palette {
  width: min(640px, 100%);
  overflow: hidden;
  border: 1px solid var(--line);
  border-radius: 14px;
  background: var(--surface);
  box-shadow: 0 18px 50px rgb(26 31 28 / 16%);
}

input {
  width: 100%;
  padding: 14px 16px;
  border: 0;
  border-bottom: 1px solid var(--line);
  background: transparent;
  color: var(--ink);
  outline: none;
}

.palette-note {
  margin: 0;
  padding: 16px;
  color: var(--muted);
}

ul {
  max-height: min(420px, 56vh);
  margin: 0;
  padding: 6px;
  overflow: auto;
  list-style: none;
}

button {
  display: grid;
  grid-template-columns: 52px minmax(0, 1fr) auto;
  gap: 10px;
  align-items: center;
  width: 100%;
  padding: 8px 10px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--ink);
  text-align: left;
  cursor: pointer;
}

button.on {
  background: var(--accent-soft);
}

.group,
.hint {
  color: var(--muted);
  font-size: 12px;
}

.label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
