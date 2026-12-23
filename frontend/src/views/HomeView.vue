<script setup lang="ts">
import { computed, onMounted, onUnmounted, provide, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import TaskCreate from '@/components/TaskCreate.vue'
import TaskDetail from '@/components/TaskDetail.vue'
import TaskGantt from '@/components/TaskGantt.vue'
import ManagerLoad from '@/components/ManagerLoad.vue'
import { fetchTasks, transitionTask } from '@/api/client'
import { useProjectStore } from '@/stores/projects'
import { useSessionStore } from '@/stores/session'
import { loadDirectory, rememberPeople } from '@/data/people'
import { applyTask, editingOwnerId } from '@/data/statusDraft'
import { taskTransitionKey } from '@/data/taskTransition'
import { compareDelivery, debugEnvHref, deliveryStatusOrder, stageFilters, statusTone, type StageFilter, type Task, type TaskStage, type TaskStatus } from '@/data/tasks'

const taskViewNames = ['列表', '待确认', '甘特', '我的', '成员视图'] as const
type TaskView = (typeof taskViewNames)[number]

const route = useRoute()
const router = useRouter()
const projects = useProjectStore()
const session = useSessionStore()
const filter = ref<StageFilter>('全部')
const view = ref<TaskView>('列表')
const query = ref('')
const searchEl = ref<HTMLInputElement | null>(null)
const cursor = ref(0)
const selectedCode = computed(() => {
  const param = route.params.code
  if (typeof param === 'string' && param) return param
  const query = route.query.task
  return typeof query === 'string' && query ? query : null
})
const tasks = ref<Task[]>([])
const ready = ref(false)
const loadError = ref('')
const creating = ref(false)
const maintainer = computed(() => projects.access === 'maintainer')
const taskViews = computed(() => (maintainer.value ? taskViewNames : taskViewNames.filter((name) => name !== '成员视图')))

watch(maintainer, (allowed) => {
  if (!allowed && view.value === '成员视图') view.value = '列表'
})

const board = computed(() => tasks.value.map(applyTask))

provide(taskTransitionKey, async (code: string, status: TaskStatus, stage: TaskStage, releaseOn?: string | null, owners?: string[]) => {
  const result = await transitionTask(code, status, stage, releaseOn, owners)
  const task = tasks.value.find((item) => item.code === code)
  if (task) {
    task.status = result.status
    task.stage = result.stage
    if (result.releaseOn) task.releaseOn = result.releaseOn
    if (owners && owners.length > 0 && result.synced) task.owners = owners
  }
  return result
})

watch(
  () => route.query.task,
  (task) => {
    if (typeof task !== 'string' || !task || route.params.code) return
    void router.replace({ name: 'tasks', params: { code: task }, query: route.query })
  },
  { immediate: true },
)

const codeNotice = ref('')

watch(
  () => [route.params.code, route.query.codeError] as const,
  ([, error], [previousCode] = ['', '']) => {
    if (route.params.code !== previousCode) codeNotice.value = ''
    if (typeof error === 'string' && error) {
      codeNotice.value = error
      const { codeError, ...rest } = route.query
      void router.replace({ query: rest })
    }
  },
  { immediate: true },
)

watch(
  () => projects.currentId,
  async (id) => {
    editingOwnerId.value = null
    if (id == null) return
    ready.value = false
    loadError.value = ''
    try {
      tasks.value = await fetchTasks()
      rememberPeople(tasks.value)
      void loadDirectory()
      if (selectedCode.value && !tasks.value.some((task) => task.code === selectedCode.value)) {
        await router.replace('/tasks')
      }
    } catch (error) {
      tasks.value = []
      loadError.value = error instanceof Error && error.message === '需要重新登录。' ? error.message : '任务列表没有读到。'
    } finally {
      ready.value = true
    }
  },
  { immediate: true },
)

const openTasks = computed(() =>
  board.value.filter((task) => task.status !== '已关闭' && task.status !== '已上线'),
)
const selected = computed(() => board.value.find((task) => task.code === selectedCode.value) ?? null)

const visibleTasks = computed(() => {
  if (filter.value === '已关闭') return board.value.filter((task) => task.status === '已关闭')
  if (filter.value === '已上线') return board.value.filter((task) => task.status === '已上线')
  if (filter.value === '全部') return openTasks.value
  return openTasks.value.filter((task) => task.stage === filter.value)
})

function matchesQuery(task: Task): boolean {
  const q = query.value.trim().toLowerCase()
  if (!q) return true
  const owners = [task.owner, ...(task.owners ?? []), task.issue?.author].filter(Boolean).join(' ')
  return `${task.code} ${task.description} ${task.status} ${owners}`.toLowerCase().includes(q)
}

const shownTasks = computed(() => {
  let source = view.value === '我的' ? visibleTasks.value.filter(isMine) : visibleTasks.value
  if (view.value === '待确认') {
    source = openTasks.value.filter((task) => task.hitl)
    if (filter.value === '提案' || filter.value === '实现' || filter.value === '上线') {
      source = source.filter((task) => task.stage === filter.value)
    }
  }
  const list = source.filter(matchesQuery).slice().sort(compareDelivery)
  if (selectedCode.value && !list.some((task) => task.code === selectedCode.value)) {
    const current = board.value.find((task) => task.code === selectedCode.value)
    if (current && (view.value !== '待确认' || current.hitl)) {
      list.push(current)
      list.sort(compareDelivery)
    }
  }
  return list
})

const groupedTasks = computed(() => {
  if (view.value === '待确认') {
    return shownTasks.value.length > 0 ? [{ name: '待确认', tasks: shownTasks.value }] : []
  }
  return deliveryStatusOrder
    .map((status) => ({ name: status, tasks: shownTasks.value.filter((task) => task.status === status) }))
    .filter((group) => group.tasks.length > 0)
})

const emptyText = computed(() => {
  if (query.value.trim()) return '没有匹配的任务。'
  if (view.value === '待确认') return '现在没有要确认的任务。'
  return view.value === '我的' ? '没有分给你的任务。' : '这个阶段还没有任务。'
})

function isMine(task: Task): boolean {
  const user = session.user
  if (!user) return false
  const keys = [user.name, user.username].map((item) => item.trim()).filter(Boolean)
  const people = [task.issue?.author, task.owner, ...(task.owners ?? [])].filter((item): item is string => !!item)
  return people.some((person) => keys.includes(person.trim()))
}

function open(task: Task) {
  if (route.params.code === task.code) return
  void router.push({ name: 'tasks', params: { code: task.code }, query: route.query })
}

let advancingHitl = false

watch(
  [selectedCode, () => board.value.length],
  () => {
    if (advancingHitl) return
    const code = selectedCode.value
    if (!code) return
    const task = board.value.find((item) => item.code === code)
    if (!task) return
    if (!visibleTasks.value.some((item) => item.code === code)) filter.value = '全部'
    if (view.value === '我的' && !isMine(task)) view.value = '列表'
    if ((view.value === '待确认' || route.query.queue === 'hitl') && !task.hitl) view.value = '列表'
  },
)

watch(
  () => route.query.queue,
  (queue) => {
    if (queue !== 'hitl' || advancingHitl) return
    const task = board.value.find((item) => item.code === selectedCode.value)
    view.value = task && !task.hitl ? '列表' : '待确认'
  },
  { immediate: true },
)

watch(view, (name) => {
  if (name === '待确认') {
    if (filter.value !== '全部') filter.value = '全部'
    const current = board.value.find((task) => task.code === selectedCode.value)
    if (current && !current.hitl) {
      void router.replace({ path: '/tasks', query: { queue: 'hitl' } })
      return
    }
  }
  const wantsQueue = name === '待确认'
  const hasQueue = route.query.queue === 'hitl'
  if (wantsQueue === hasQueue) return
  const next = { ...route.query }
  if (wantsQueue) next.queue = 'hitl'
  else delete next.queue
  void router.replace({ query: next })
})

function close() {
  void router.push(view.value === '待确认' ? { path: '/tasks', query: { queue: 'hitl' } } : '/tasks')
}

function removed(code: string) {
  const visible = shownTasks.value
  const source = visible.some((task) => task.code === code) ? visible : board.value
  const index = source.findIndex((task) => task.code === code)
  const next = index >= 0 ? source[index + 1] ?? source[index - 1] : undefined
  tasks.value = tasks.value.filter((task) => task.code !== code)
  if (next) {
    void router.replace({ name: 'tasks', params: { code: next.code }, query: route.query })
    return
  }
  close()
}

function shipped(status: string, stage: string) {
  const task = tasks.value.find((item) => item.code === selectedCode.value)
  if (!task) return
  task.status = status as TaskStatus
  task.stage = stage as TaskStage
}

async function created(code: string) {
  creating.value = false
  tasks.value = await fetchTasks()
  rememberPeople(tasks.value)
  void loadDirectory()
  void router.push({ name: 'tasks', params: { code }, query: route.query })
}

async function reloadBoard() {
  tasks.value = await fetchTasks()
  rememberPeople(tasks.value)
  void loadDirectory()
}

async function afterHitl() {
  const current = selectedCode.value
  const inQueue = view.value === '待确认'
  advancingHitl = true
  try {
    await reloadBoard()
    if (!inQueue) return
    view.value = '待确认'
    filter.value = '全部'
    const next = shownTasks.value.find((task) => task.code !== current && task.hitl)
    if (next) {
      cursor.value = Math.max(0, shownTasks.value.findIndex((task) => task.code === next.code))
      open(next)
      return
    }
    close()
  } finally {
    advancingHitl = false
  }
}

let boardTimer = 0
const refreshing = ref(false)

async function manualRefresh() {
  if (refreshing.value) return
  refreshing.value = true
  try {
    await reloadBoard()
  }
  catch {
    // 保持现有数据，不因刷新失败清空
  }
  finally {
    refreshing.value = false
  }
}

function typingTarget(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false
  const tag = target.tagName
  return tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || target.isContentEditable
}

function moveCursor(step: number) {
  if (shownTasks.value.length === 0) return
  cursor.value = (cursor.value + step + shownTasks.value.length) % shownTasks.value.length
  const task = shownTasks.value[cursor.value]
  if (task && selectedCode.value) open(task)
}

function onBoardKey(event: KeyboardEvent) {
  if (creating.value || event.metaKey || event.ctrlKey || event.altKey) return
  if (event.key === '/' && !typingTarget(event.target)) {
    event.preventDefault()
    searchEl.value?.focus()
    return
  }
  if (typingTarget(event.target)) return
  if (event.key === 'j' || event.key === 'J' || event.key === 'ArrowDown') {
    event.preventDefault()
    moveCursor(1)
    return
  }
  if (event.key === 'k' || event.key === 'K' || event.key === 'ArrowUp') {
    event.preventDefault()
    moveCursor(-1)
    return
  }
  if (event.key === 'Enter' && shownTasks.value[cursor.value]) {
    event.preventDefault()
    open(shownTasks.value[cursor.value])
  }
}

function onCreateRequest() {
  creating.value = true
}

watch(
  () => route.query.create,
  (value) => {
    if (value !== '1') return
    creating.value = true
    const { create, ...rest } = route.query
    void router.replace({ query: rest })
  },
  { immediate: true },
)

watch(shownTasks, (list) => {
  if (cursor.value >= list.length) cursor.value = Math.max(0, list.length - 1)
})

onMounted(() => {
  window.addEventListener('keydown', onBoardKey)
  window.addEventListener('helix:create-task', onCreateRequest)
  boardTimer = window.setInterval(() => {
    if (document.hidden || creating.value) return
    void reloadBoard()
  }, 8000)
})

onUnmounted(() => {
  window.clearInterval(boardTimer)
  window.removeEventListener('keydown', onBoardKey)
  window.removeEventListener('helix:create-task', onCreateRequest)
})

function countOf(name: StageFilter): number {
  let source = board.value.filter(matchesQuery).filter((task) => view.value !== '我的' || isMine(task))
  if (view.value === '待确认') {
    source = openTasks.value.filter(matchesQuery).filter((task) => task.hitl)
    if (name === '已关闭' || name === '已上线') return 0
  }
  if (name === '已关闭') return source.filter((task) => task.status === '已关闭').length
  if (name === '已上线') return source.filter((task) => task.status === '已上线').length
  const open = source.filter((task) => task.status !== '已关闭' && task.status !== '已上线')
  if (name === '全部') return open.length
  return open.filter((task) => task.stage === name).length
}

function hitlCount(): number {
  return board.value.filter(matchesQuery).filter((task) => task.hitl && task.status !== '已关闭' && task.status !== '已上线').length
}

function canSchedule(task: Task): boolean {
  return maintainer.value && task.status !== '已关闭' && task.status !== '已驳回'
}

function rememberRelease(code: string, date: string) {
  const source = tasks.value.find((item) => item.code === code)
  if (source) source.releaseOn = date
}

function rememberOwners(code: string, owners: string[]) {
  const source = tasks.value.find((item) => item.code === code)
  if (!source) return
  source.owners = owners
  source.owner = owners[0] ?? ''
}

</script>

<template>
  <main class="tasks">
    <header class="tasks-head">
      <div class="title-row">
        <div class="title">
          <h1>任务</h1>
          <button type="button" class="create" @click="creating = true">创建任务</button>
          <button type="button" class="refresh" :disabled="refreshing" @click="manualRefresh">{{ refreshing ? '刷新中…' : '刷新' }}</button>
        </div>
        <label class="task-search">
          <span class="sr-only">搜索任务</span>
          <input ref="searchEl" v-model="query" type="search" placeholder="搜索编号、标题或负责人" />
        </label>
      </div>
      <div class="toolbar">
        <div class="views" role="tablist" aria-label="任务视图">
          <button
            v-for="name in taskViews"
            :key="name"
            type="button"
            role="tab"
            :aria-selected="view === name"
            :class="{ on: view === name }"
            @click="view = name"
          >
            {{ name }}
            <span v-if="name === '待确认'">{{ hitlCount() }}</span>
          </button>
        </div>
        <div class="filters" role="tablist" aria-label="按阶段筛选">
          <button
            v-for="name in stageFilters"
            :key="name"
            type="button"
            role="tab"
            :aria-selected="filter === name"
            :class="{ on: filter === name }"
            @click="filter = name"
          >
            {{ name }}
            <span>{{ countOf(name) }}</span>
          </button>
        </div>
      </div>
    </header>

    <p v-if="!ready && !loadError" class="empty">正在读取任务。</p>
    <p v-else-if="loadError" class="empty">{{ loadError }}</p>
    <div v-if="ready && !loadError && (shownTasks.length > 0 || view === '成员视图')" class="board" :class="{ split: selected, manage: view === '成员视图' }">
      <div class="pane">
        <ManagerLoad v-if="view === '成员视图'" :tasks="visibleTasks" :show-idle="filter === '全部'" :selected="selectedCode" @open="open" />
        <TaskGantt v-else-if="view === '甘特'" :tasks="shownTasks" :selected="selectedCode" :vertical="!!selected" @open="open" />
        <ul v-else class="issue-list" role="listbox" aria-label="任务列表">
          <template v-for="group in groupedTasks" :key="group.name">
            <li class="group-head" role="presentation">
              <span>{{ group.name }}</span>
              <span>{{ group.tasks.length }}</span>
            </li>
            <li
              v-for="task in group.tasks"
              :key="task.code"
              role="option"
              tabindex="0"
              :aria-selected="selected?.code === task.code"
              :class="{ on: selected?.code === task.code, focus: shownTasks[cursor]?.code === task.code }"
              @click="cursor = shownTasks.findIndex((item) => item.code === task.code); open(task)"
              @keydown.enter="open(task)"
            >
              <span class="state" :class="statusTone(task.status)">{{ task.status }}</span>
              <span class="code">#{{ task.code }}</span>
              <span class="desc" :title="task.description">{{ task.description }}</span>
              <span class="row-meta">
                <span v-if="task.hitl" class="hitl">待确认</span>
                <span class="owner">{{ (task.owners && task.owners.length ? task.owners : [task.owner]).filter(Boolean).join('、') || '未指定' }}</span>
                <span v-if="(task.issues?.length ?? 0) > 0" class="issue-count">{{ task.issues?.length }}</span>
                <a
                  v-if="debugEnvHref(task.debugEnv)"
                  class="debug-link"
                  :href="debugEnvHref(task.debugEnv)"
                  target="_blank"
                  rel="noreferrer"
                  @click.stop
                >调试</a>
              </span>
            </li>
          </template>
        </ul>
      </div>
      <TaskDetail
        v-if="selected"
        :key="selected.code"
        :task="selected"
        :can-edit-release="canSchedule(selected)"
        :can-delete="maintainer"
        :code-notice="codeNotice"
        @close="close"
        @deleted="removed"
        @shipped="shipped"
        @refresh="reloadBoard"
        @hitl-done="afterHitl"
        @release="rememberRelease(selected.code, $event)"
        @owners="rememberOwners(selected.code, $event)"
      />
    </div>

    <p v-if="ready && !loadError && view !== '成员视图' && shownTasks.length === 0" class="empty">{{ emptyText }}</p>
    <TaskCreate v-if="creating" @close="creating = false" @created="created" />
  </main>
</template>

<style scoped>
.tasks {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
}

.tasks-head {
  display: grid;
  flex-shrink: 0;
  gap: 10px;
  min-width: 0;
  margin-bottom: 12px;
}

.title-row,
.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.toolbar {
  justify-content: space-between;
  min-width: 0;
}

.filters,
.views {
  max-width: 100%;
  overflow-x: auto;
  scrollbar-width: none;
}

.task-search {
  flex: 1 1 240px;
  min-width: 180px;
  max-width: 360px;
  margin-left: auto;
}

.task-search input {
  width: 100%;
  padding: 8px 12px;
  border: 1px solid var(--line);
  border-radius: 8px;
  background: var(--surface);
  color: var(--ink);
}

.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  overflow: hidden;
  clip: rect(0 0 0 0);
}

.title {
  display: flex;
  align-items: center;
  gap: 16px;
}

h1 {
  margin: 0;
  font-size: 20px;
  line-height: 1.2;
  font-weight: 650;
  letter-spacing: -0.03em;
}

.create {
  border: 0;
  border-radius: 999px;
  padding: 8px 14px;
  background: var(--accent);
  color: white;
  cursor: pointer;
}

.refresh {
  border: 1px solid var(--line);
  border-radius: 999px;
  padding: 8px 14px;
  background: var(--surface);
  color: var(--ink);
  cursor: pointer;
  font-size: 13px;
}

.refresh:disabled {
  opacity: 0.45;
  cursor: default;
}

.filters {
  display: flex;
  gap: 6px;
  padding: 4px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--surface);
}

.filters button {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  border: 0;
  border-radius: 999px;
  padding: 6px 12px;
  background: transparent;
  color: var(--muted);
  cursor: pointer;
}

.filters button.on {
  background: var(--accent-soft);
  color: var(--accent);
}

.filters span {
  font-variant-numeric: tabular-nums;
  font-size: 12px;
}

.views {
  display: flex;
  gap: 6px;
  padding: 4px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--surface);
}

.views button {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  border: 0;
  border-radius: 999px;
  padding: 6px 12px;
  background: transparent;
  color: var(--muted);
  cursor: pointer;
}

.views button span {
  font-variant-numeric: tabular-nums;
  font-size: 12px;
}

.views button.on {
  background: var(--accent-soft);
  color: var(--accent);
}

.board {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  flex: 1;
  min-height: 0;
  gap: 16px;
}

.board.split {
  grid-template-columns: minmax(420px, 520px) minmax(0, 1fr);
}

.issue-list {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  margin: 0;
  padding: 4px 0;
  overflow: auto;
  list-style: none;
  border: 1px solid var(--line);
  border-radius: 12px;
  background: var(--surface);
}

.issue-list li {
  display: grid;
  grid-template-columns: 84px 44px minmax(0, 1fr) auto;
  flex: none;
  gap: 8px;
  align-items: center;
  height: 36px;
  min-height: 36px;
  padding: 0 12px;
  overflow: hidden;
  cursor: pointer;
}

.issue-list li:hover:not(.group-head),
.issue-list li.focus {
  background: #f6f3ec;
}

.issue-list li.on {
  background: var(--accent-soft);
}

.issue-list li.group-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  position: sticky;
  top: 0;
  z-index: 1;
  height: 28px;
  min-height: 28px;
  padding: 0 12px;
  background: #f7f4ee;
  color: var(--muted);
  font-size: 12px;
  font-weight: 650;
  cursor: default;
}

.row-meta {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 6px;
  min-width: 0;
}

.board.split .issue-list .owner,
.board.split .issue-list .issue-count,
.board.split .issue-list .debug-link {
  display: none;
}

.board.split.manage {
  grid-template-columns: minmax(320px, 460px) minmax(0, 1fr);
}

.pane {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

.pane .issue-list {
  flex: 1;
}

.board.split .pane {
  overflow: auto;
}

.marks {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.marks {
  flex-wrap: nowrap;
  justify-content: flex-end;
}

td .marks {
  justify-content: flex-start;
}

.issue-count,
.debug-link {
  display: inline-block;
  margin-left: 6px;
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--accent-soft);
  color: var(--accent);
  font-size: 12px;
  font-weight: 650;
  text-decoration: none;
  white-space: nowrap;
}

.table-wrap {
  flex: 1;
  min-height: 0;
  overflow: auto;
  border: 1px solid var(--line);
  border-radius: 16px;
  background: var(--surface);
}

table {
  width: 100%;
  min-width: 1566px;
  border-collapse: separate;
  border-spacing: 0;
  table-layout: fixed;
}

.col-code {
  width: 132px;
}

.col-desc {
  width: auto;
}

.col-creator {
  width: 156px;
}

.col-owners {
  width: 190px;
}

.col-state {
  width: 156px;
}

.col-next {
  width: 230px;
}

.col-date {
  width: 120px;
}

.col-release {
  width: 156px;
}

td.next {
  overflow: visible;
}

th,
td {
  padding: 14px 16px;
  text-align: left;
  vertical-align: middle;
  border-bottom: 1px solid var(--line);
}

th {
  position: sticky;
  top: 0;
  z-index: 1;
  color: var(--muted);
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.04em;
  background: #f7f4ee;
}

tbody tr:last-child td {
  border-bottom: 0;
}

tbody tr {
  cursor: pointer;
}

tbody tr:hover td,
tbody tr.selected td {
  background: #f3faf7;
}

tbody tr.selected td:first-child {
  box-shadow: inset 3px 0 0 var(--accent);
}

.code {
  font-variant-numeric: tabular-nums;
  color: var(--muted);
  white-space: nowrap;
}

.desc {
  min-width: 0;
  overflow: hidden;
  font-size: 13px;
  font-weight: 550;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.owner {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  white-space: nowrap;
}

.avatar {
  display: grid;
  place-items: center;
  width: 24px;
  height: 24px;
  border-radius: 50%;
  background: var(--accent-soft);
  color: var(--accent);
  font-size: 12px;
}

.state,
.hitl {
  display: inline-flex;
  align-items: center;
  max-width: 100%;
  padding: 1px 6px;
  border-radius: 999px;
  font-size: 11px;
  line-height: 18px;
  white-space: nowrap;
  background: var(--accent-soft);
  color: var(--accent);
}

.issue-list .state {
  justify-self: start;
  overflow: hidden;
}

.hitl {
  background: #fde8e4;
  color: #9a3412;
}

.state.proposal {
  background: #e7eef8;
  color: #2451a3;
}

.state.wait {
  background: var(--warn-soft);
  color: var(--warn);
}

.state.done {
  background: #e7f6ee;
  color: #0b7a45;
}

.state.muted {
  background: #eeeae3;
  color: var(--muted);
}

th.date,
td.date {
  padding-right: 8px;
  padding-left: 8px;
  text-align: center;
  vertical-align: middle;
}

.date {
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  color: var(--ink);
}

.creator,
.owners {
  vertical-align: middle;
}

.overdue {
  color: var(--danger);
  font-weight: 650;
}

.release-edit {
  width: 100%;
  box-sizing: border-box;
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: 4px 6px;
  background: white;
  color: var(--ink);
  font: inherit;
  font-size: 13px;
}

.task-cards {
  display: none;
}

.board.split .task-cards {
  display: grid;
  gap: 12px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.board.split .task-cards li {
  padding: 16px;
  border: 1px solid var(--line);
  border-radius: 16px;
  background: var(--surface);
  cursor: pointer;
}

.board.split .task-cards li.on {
  border-color: var(--accent);
}

.board.split .task-cards p {
  margin: 10px 0;
  overflow-wrap: anywhere;
  font-weight: 550;
}

.board.split .card-top {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 8px;
}

.board.split .marks {
  flex-wrap: wrap;
  justify-content: flex-end;
}

.board.split dl {
  display: grid;
  grid-template-columns: 1fr;
  gap: 8px;
  margin: 14px 0 0;
}

.board.split .release-edit {
  max-width: 100%;
}

.board.split dt {
  color: var(--muted);
  font-size: 12px;
}

.board.split dd {
  margin: 2px 0 0;
  font-variant-numeric: tabular-nums;
  font-size: 13px;
}

.empty {
  margin: 18px 0 0;
  color: var(--muted);
}

@media (max-width: 800px) {
  .board.split {
    grid-template-columns: minmax(0, 1fr);
  }

  .board.split .pane {
    display: none;
  }

  .title-row,
  .toolbar {
    align-items: stretch;
  }

  .task-search {
    flex: 1 1 100%;
    max-width: none;
    margin-left: 0;
  }

  .tasks,
  .tasks-head,
  .toolbar,
  .filters,
  .views {
    max-width: 100%;
    min-width: 0;
  }

  .filters,
  .views {
    width: 100%;
    overflow-x: auto;
    overflow-y: hidden;
    scrollbar-width: none;
  }

  .issue-list li:not(.group-head),
  .board.split .issue-list li:not(.group-head) {
    grid-template-columns: 84px 44px minmax(0, 1fr) auto;
    flex: none;
    height: 36px;
    min-height: 36px;
    padding: 0 10px;
  }

  .issue-list .owner,
  .issue-list .issue-count,
  .issue-list .debug-link {
    display: none;
  }

  .views {
    overflow: auto;
    scrollbar-width: none;
  }

  .views button {
    flex: none;
    white-space: nowrap;
  }

  .tasks-head {
    flex-direction: column;
    align-items: stretch;
  }

  .filters {
    overflow: auto;
    scrollbar-width: none;
  }

  .filters button {
    flex: none;
    white-space: nowrap;
  }

  .filters::-webkit-scrollbar {
    display: none;
  }

  .table-wrap {
    display: none;
  }

  .task-cards {
    display: grid;
    flex: 1;
    align-content: start;
    min-height: 0;
    gap: 12px;
    margin: 0;
    padding: 0;
    overflow: auto;
    list-style: none;
  }

  .task-cards li {
    min-width: 0;
    padding: 16px;
    border: 1px solid var(--line);
    border-radius: 16px;
    background: var(--surface);
    cursor: pointer;
  }

  .task-cards li.selected {
    border-color: var(--accent);
  }

  .card-top {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 12px;
  }

  .task-cards p {
    margin: 10px 0;
    overflow-wrap: anywhere;
    font-weight: 550;
  }

  .card-actions {
    margin-top: 16px;
  }

  dl {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 8px;
    margin: 14px 0 0;
  }

  dt {
    color: var(--muted);
    font-size: 12px;
  }

  dd {
    margin: 2px 0 0;
    font-variant-numeric: tabular-nums;
    font-size: 13px;
  }
}
</style>
