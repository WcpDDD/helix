<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { deleteTask, fetchTasks, scheduleRelease, transitionTask } from '@/api/client'
import { type Task, type TaskStatus } from '@/data/tasks'
import { movesFor, stageFor, type Move } from '@/data/transitions'
import { useProjectStore } from '@/stores/projects'

const projects = useProjectStore()
const maintainer = computed(() => projects.access === 'maintainer')
const tasks = ref<Task[]>([])
const phase = ref<'loading' | 'ready' | 'error'>('loading')
const error = ref('')
const now = new Date()
const cursor = ref(new Date(now.getFullYear(), now.getMonth(), 1))
const selected = ref<string | null>(null)
const draft = ref('')
const saving = ref(false)
const movingCode = ref('')
const notice = ref('')
const confirmDelete = ref(false)
const deleting = ref(false)
const openedDay = ref<string | null>(null)
const shownLimit = 3

const weekdays = ['一', '二', '三', '四', '五', '六', '日']
const toneOf: Record<TaskStatus, string> = {
  提案中: 'propose',
  已驳回: 'reject',
  实现中: 'build',
  审阅中: 'review',
  可上线: 'ready',
  待上线池: 'pool',
  已上线: 'live',
  已关闭: 'closed',
}
const statusColors = (Object.keys(toneOf) as TaskStatus[]).map((status) => ({ status, tone: toneOf[status] }))

function tone(status: TaskStatus): string {
  return toneOf[status]
}

watch(
  () => projects.currentId,
  () => {
    void load()
  },
  { immediate: true },
)

async function load() {
  phase.value = 'loading'
  error.value = ''
  try {
    tasks.value = await fetchTasks()
    phase.value = 'ready'
  } catch {
    tasks.value = []
    phase.value = 'error'
    error.value = '发布计划没有读到。'
  }
}

const planned = computed(() => tasks.value.filter((task) => !!task.releaseOn))
const unscheduled = computed(() => tasks.value.filter((task) => task.status === '待上线池' && !task.releaseOn))
const picked = computed(() => tasks.value.find((task) => task.code === selected.value) ?? null)
const dayTasks = computed(() =>
  openedDay.value ? planned.value.filter((task) => task.releaseOn === openedDay.value) : null,
)
const dayTitle = computed(() => {
  if (!openedDay.value) return ''
  const [year, month, day] = openedDay.value.split('-')
  return `${year}年${Number(month)}月${Number(day)}日`
})
const pickedMoves = computed(() => (picked.value ? statusMoves(picked.value) : []))
const title = computed(() => `${cursor.value.getFullYear()}年${cursor.value.getMonth() + 1}月`)

function iso(date: Date): string {
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${date.getFullYear()}-${month}-${day}`
}

function todayKey(): string {
  return iso(new Date())
}

const cells = computed(() => {
  const first = new Date(cursor.value.getFullYear(), cursor.value.getMonth(), 1)
  const lead = (first.getDay() + 6) % 7
  const start = new Date(first)
  start.setDate(1 - lead)
  return Array.from({ length: 42 }, (_, index) => {
    const date = new Date(start)
    date.setDate(start.getDate() + index)
    const key = iso(date)
    return {
      key,
      day: date.getDate(),
      outside: date.getMonth() !== cursor.value.getMonth(),
      today: key === todayKey(),
      tasks: planned.value.filter((task) => task.releaseOn === key),
    }
  })
})

function openDay(key: string) {
  openedDay.value = key
  selected.value = null
  notice.value = ''
  confirmDelete.value = false
}

function choose(task: Task) {
  selected.value = task.code
  draft.value = task.releaseOn ?? ''
  notice.value = ''
  confirmDelete.value = false
  if (!task.releaseOn) return
  const date = new Date(`${task.releaseOn}T00:00:00`)
  if (!Number.isNaN(date.getTime())) cursor.value = new Date(date.getFullYear(), date.getMonth(), 1)
}

function shift(months: number) {
  cursor.value = new Date(cursor.value.getFullYear(), cursor.value.getMonth() + months, 1)
}

function thisMonth() {
  const date = new Date()
  cursor.value = new Date(date.getFullYear(), date.getMonth(), 1)
}

function overdue(task: Task): boolean {
  return task.status !== '已上线' && task.status !== '已关闭' && task.status !== '已驳回' && !!task.releaseOn && task.releaseOn < todayKey()
}

function statusMoves(task: Task): Move[] {
  return movesFor(task.status, false).filter((move) => !move.disabledReason && !move.needsReason && !move.needsOwners && !move.needsRelease)
}

async function applyMove(task: Task, status: TaskStatus) {
  if (movingCode.value || saving.value) return
  const move = statusMoves(task).find((item) => item.to === status)
  if (!move) return
  movingCode.value = task.code
  notice.value = ''
  selected.value = task.code
  try {
    const result = await transitionTask(task.code, move.to, stageFor(move.to, task.stage))
    task.status = result.status
    task.stage = result.stage
    if (result.releaseOn) task.releaseOn = result.releaseOn
    if (!result.synced) notice.value = '主 issue 没有接受这次流转，任务已按 issue 上的状态对齐。'
  } catch {
    notice.value = '状态没有改成，请再试一次。'
  } finally {
    movingCode.value = ''
  }
}

async function remove() {
  const task = picked.value
  if (!task || !maintainer.value || deleting.value || saving.value) return
  if (!confirmDelete.value) {
    confirmDelete.value = true
    notice.value = ''
    return
  }
  deleting.value = true
  notice.value = ''
  try {
    await deleteTask(task.code)
    tasks.value = tasks.value.filter((item) => item.code !== task.code)
    selected.value = null
    confirmDelete.value = false
  } catch (caught) {
    notice.value = caught instanceof Error ? caught.message : '任务没有删掉。'
    confirmDelete.value = false
  } finally {
    deleting.value = false
  }
}

async function save() {
  const task = picked.value
  if (!task || task.status !== '待上线池' || !draft.value || saving.value) return
  saving.value = true
  notice.value = ''
  try {
    task.releaseOn = await scheduleRelease(task.code, draft.value)
    const date = new Date(`${task.releaseOn}T00:00:00`)
    cursor.value = new Date(date.getFullYear(), date.getMonth(), 1)
  } catch (caught) {
    notice.value = caught instanceof Error ? caught.message : '发布日期没有保存。'
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <main class="release-page">
    <header class="head">
      <h1>发布计划</h1>
      <div class="month">
        <button type="button" @click="shift(-1)">上个月</button>
        <strong>{{ title }}</strong>
        <button type="button" @click="thisMonth">本月</button>
        <button type="button" @click="shift(1)">下个月</button>
      </div>
      <ul class="legend" aria-label="状态颜色">
        <li v-for="item in statusColors" :key="item.status">
          <i :class="item.tone" />
          {{ item.status }}
        </li>
      </ul>
    </header>
    <p v-if="phase === 'loading'" class="note">正在读取。</p>
    <p v-else-if="phase === 'error'" class="note">{{ error }}</p>
    <div v-else class="board">
      <section class="calendar" aria-label="发布日历">
        <div class="weekdays">
          <span v-for="name in weekdays" :key="name">{{ name }}</span>
        </div>
        <div class="grid">
          <div v-for="cell in cells" :key="cell.key" class="day" :class="{ outside: cell.outside, today: cell.today, chosen: openedDay === cell.key }">
            <button type="button" class="num" @click="openDay(cell.key)">{{ cell.day }}</button>
            <div class="previews">
              <button
                v-for="task in cell.tasks.slice(0, shownLimit)"
                :key="task.code"
                type="button"
                class="chip"
                :class="[tone(task.status), { on: selected === task.code, late: overdue(task) }]"
                :title="`#${task.code} ${task.description}`"
                @click="choose(task)"
              >
                <span>#{{ task.code }}</span>
                {{ task.description }}
              </button>
            </div>
            <button v-if="cell.tasks.length > shownLimit" type="button" class="more" :title="`还有 ${cell.tasks.length - shownLimit} 个`" @click="openDay(cell.key)">…</button>
          </div>
        </div>
      </section>
      <aside class="side">
        <section v-if="dayTasks" class="card day-list">
          <h2>{{ dayTitle }}</h2>
          <p v-if="dayTasks.length === 0" class="note">这一天没有安排。</p>
          <button
            v-for="task in dayTasks"
            :key="task.code"
            type="button"
            class="day-task"
            :class="[tone(task.status), { on: selected === task.code, late: overdue(task) }]"
            @click="choose(task)"
          >
            <span>#{{ task.code }}</span>
            <span>{{ task.description }}</span>
            <em>{{ task.status }}</em>
          </button>
        </section>
        <section v-if="picked" class="card">
          <p class="code">#{{ picked.code }}</p>
          <h2>{{ picked.description }}</h2>
          <p class="state" :class="tone(picked.status)">{{ picked.status }}</p>
          <label v-if="picked.status === '待上线池' && maintainer">
            发布日期
            <input v-model="draft" type="date" />
          </label>
          <p v-else-if="picked.releaseOn" class="note">{{ picked.releaseOn }} {{ picked.status === '已上线' ? '已上线' : '预计上线' }}</p>
          <div v-if="pickedMoves.length" class="moves">
            <button
              v-for="move in pickedMoves"
              :key="move.to"
              type="button"
              class="choice"
              :class="move.tone"
              :disabled="movingCode === picked.code || saving"
              @click="applyMove(picked, move.to)"
            >
              {{ movingCode === picked.code ? '正在更新' : move.label }}
            </button>
          </div>
          <p v-if="notice" class="notice">{{ notice }}</p>
          <p v-if="confirmDelete" class="notice">会从 GitLab 删掉这张任务{{ picked.issues.length ? '和它的子 issue' : '' }}，删掉后找不回来。</p>
          <div class="actions">
            <button v-if="picked.status === '待上线池' && maintainer" type="button" class="go" :disabled="!draft || saving || movingCode === picked.code || deleting" @click="save">
              {{ saving ? '保存中' : '保存日期' }}
            </button>
            <button v-if="maintainer" type="button" class="remove" :disabled="deleting || saving || movingCode === picked.code" @click="remove">
              {{ deleting ? '删除中' : confirmDelete ? '确认删除' : '删除任务' }}
            </button>
            <RouterLink class="open" :to="{ name: 'tasks', params: { code: picked.code } }">打开任务</RouterLink>
          </div>
        </section>
        <section class="card">
          <h2>未排期</h2>
          <p v-if="unscheduled.length === 0" class="note">待上线池里的任务都有发布日期。</p>
          <div v-for="task in unscheduled" :key="task.code" class="pending" :class="{ on: selected === task.code }">
            <button type="button" class="pending-main" @click="choose(task)">
              <span>#{{ task.code }}</span>
              <span>{{ task.description }}</span>
            </button>
            <button
              v-for="move in statusMoves(task)"
              :key="move.to"
              type="button"
              class="choice"
              :class="move.tone"
              :disabled="movingCode === task.code"
              @click="applyMove(task, move.to)"
            >
              {{ movingCode === task.code ? '更新中' : move.label }}
            </button>
          </div>
        </section>
      </aside>
    </div>
  </main>
</template>

<style scoped>
.release-page {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
}

.head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
}

.head h1,
.card h2 {
  margin: 0;
  font-weight: 650;
  letter-spacing: -0.03em;
}

.head h1 {
  font-size: 28px;
  line-height: 1.2;
}

.month,
.actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.month strong {
  min-width: 7em;
  text-align: center;
}

.month button,
.open,
.go,
.remove {
  border: 0;
  border-radius: 999px;
  padding: 6px 12px;
  background: transparent;
  color: var(--muted);
  font: inherit;
  cursor: pointer;
}

.go,
.remove {
  background: var(--accent);
  color: white;
}

.remove {
  background: var(--danger-soft);
  color: var(--danger);
}

.go:disabled,
.remove:disabled {
  cursor: not-allowed;
  opacity: 0.45;
}

.note,
.notice {
  margin: 8px 0 0;
  color: var(--muted);
  font-size: 14px;
}

.notice {
  color: var(--warn);
}

.board {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 280px;
  gap: 16px;
  flex: 1;
  min-height: 0;
  margin-top: 18px;
}

.calendar,
.card {
  min-height: 0;
  border: 1px solid var(--line);
  border-radius: 16px;
  background: var(--surface);
}

.calendar {
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.weekdays,
.grid {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
}

.grid {
  flex: 1;
  min-height: 0;
  grid-template-rows: repeat(6, minmax(0, 1fr));
}

.weekdays span {
  padding: 10px 8px 6px;
  color: var(--muted);
  font-size: 12px;
  text-align: center;
}

.day {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-height: 0;
  padding: 6px;
  overflow: hidden;
  border-top: 1px solid var(--line);
  border-left: 1px solid var(--line);
}

.day:nth-child(7n + 1) {
  border-left: 0;
}

.day.outside {
  background: color-mix(in srgb, var(--paper) 65%, transparent);
}

.day.today .num,
.day.chosen .num {
  background: var(--accent);
  color: white;
}

.day.chosen {
  background: var(--accent-soft);
}

.num {
  width: fit-content;
  border: 0;
  border-radius: 999px;
  padding: 0 6px;
  background: transparent;
  color: var(--muted);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}

.previews {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 4px;
  min-height: 0;
  overflow: hidden;
}

.more {
  flex-shrink: 0;
  border: 0;
  border-radius: 8px;
  padding: 0 6px;
  background: transparent;
  color: var(--muted);
  font: inherit;
  font-size: 16px;
  line-height: 1;
  letter-spacing: 0.12em;
  text-align: left;
  cursor: pointer;
}

.day-task {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  gap: 8px;
  align-items: start;
  border: 0;
  border-radius: 8px;
  padding: 6px 8px;
  background: var(--accent-soft);
  color: var(--accent);
  font: inherit;
  font-size: 13px;
  line-height: 1.4;
  text-align: left;
  cursor: pointer;
}

.day-task span:first-child {
  font-weight: 650;
}

.day-task span:nth-child(2) {
  overflow-wrap: anywhere;
}

.day-task em {
  font-style: normal;
  font-size: 12px;
}

.day-task.on {
  outline: 2px solid var(--accent);
}

.side {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 0;
  overflow: auto;
}

.side > .card {
  flex: 0 0 auto;
  min-height: auto;
}

.day-list {
  max-height: min(420px, 52%);
  overflow: auto;
}

.card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 14px;
}

.card h2,
.code {
  font-size: 16px;
}

.code,
.state {
  margin: 0;
}

label {
  display: grid;
  gap: 4px;
  color: var(--muted);
  font-size: 12px;
}

input {
  width: 100%;
  padding: 8px;
  border: 1px solid var(--line);
  border-radius: 8px;
  background: white;
  color: var(--ink);
  font: inherit;
}

.chip,
.pending-main,
.choice {
  overflow: hidden;
  border: 0;
  border-radius: 8px;
  padding: 3px 6px;
  background: var(--accent-soft);
  color: var(--accent);
  font: inherit;
  font-size: 12px;
  line-height: 1.3;
  text-align: left;
  cursor: pointer;
}

.choice {
  border-radius: 999px;
  padding: 5px 10px;
  white-space: nowrap;
}

.choice:disabled {
  cursor: not-allowed;
  opacity: 0.45;
}

.choice.forward {
  background: var(--accent);
  color: white;
}

.choice.back {
  background: var(--warn-soft);
  color: var(--warn);
}

.choice.stop {
  background: var(--danger-soft);
  color: var(--danger);
}

.moves {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.chip {
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chip span,
.pending-main span:first-child {
  margin-right: 4px;
  font-weight: 650;
}

.pending {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--warn-soft);
  color: var(--warn);
}

.pending-main {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: 8px;
  width: 100%;
  padding: 0;
  background: transparent;
  color: inherit;
  white-space: normal;
}

.pending-main span:last-child {
  overflow-wrap: anywhere;
}

.chip.on,
.pending.on {
  outline: 2px solid var(--accent);
}

.chip.late,
.day-task.late {
  box-shadow: inset 3px 0 0 currentColor;
}

.chip.propose,
.day-task.propose,
.state.propose,
.legend .propose {
  background: #e7edff;
  color: #2f4db5;
}

.chip.reject,
.day-task.reject,
.state.reject,
.legend .reject {
  background: var(--danger-soft);
  color: var(--danger);
}

.chip.build,
.day-task.build,
.state.build,
.legend .build {
  background: #f1e9ff;
  color: #6436c5;
}

.chip.review,
.day-task.review,
.state.review,
.legend .review {
  background: #e5f5fb;
  color: #0b6e99;
}

.chip.ready,
.day-task.ready,
.state.ready,
.legend .ready {
  background: #ffedd8;
  color: #b45309;
}

.chip.pool,
.day-task.pool,
.state.pool,
.legend .pool {
  background: var(--warn-soft);
  color: var(--warn);
}

.chip.live,
.day-task.live,
.state.live,
.legend .live {
  background: #e7f6ee;
  color: #0b7a45;
}

.chip.closed,
.day-task.closed,
.state.closed,
.legend .closed {
  background: #eef1ef;
  color: #5c655f;
}

.state {
  width: fit-content;
  border-radius: 999px;
  padding: 2px 8px;
  background: var(--accent-soft);
  color: var(--accent);
  font-size: 12px;
}

.legend {
  display: flex;
  flex-basis: 100%;
  flex-wrap: wrap;
  gap: 8px 14px;
  margin: 0;
  padding: 0;
  list-style: none;
  color: var(--muted);
  font-size: 12px;
}

.legend li {
  display: flex;
  align-items: center;
  gap: 6px;
}

.legend i {
  width: 10px;
  height: 10px;
  border-radius: 3px;
}

.open {
  color: var(--accent);
}

@media (max-width: 1080px) {
  .board {
    grid-template-columns: minmax(0, 1fr) 240px;
  }
}

@media (max-width: 760px) {
  .head,
  .board {
    display: flex;
    flex-direction: column;
  }

  .calendar {
    min-height: 420px;
  }

  .month {
    flex-wrap: wrap;
  }
}
</style>
