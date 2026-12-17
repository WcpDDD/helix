<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import {
  deleteDuty,
  fetchAgents,
  fetchArchiveBuckets,
  fetchDuties,
  fetchDutyRuns,
  fetchOutputChannels,
  runDuty,
  saveDuty,
  type AgentRecord,
  type ArchiveBucket,
  type DutyRecord,
  type DutyRun,
  type OutputChannel,
} from '@/api/client'
import { useProjectStore } from '@/stores/projects'

const projects = useProjectStore()
const duties = ref<DutyRecord[]>([])
const agents = ref<AgentRecord[]>([])
const channels = ref<OutputChannel[]>([])
const buckets = ref<ArchiveBucket[]>([])
const runs = ref<DutyRun[]>([])
const selectedId = ref<number | 'new' | null>(null)
const phase = ref<'loading' | 'ready' | 'error'>('loading')
const notice = ref('')
const saving = ref(false)
const saveError = ref('')
const confirmDelete = ref(false)

const name = ref('')
const enabled = ref(true)
const kind = ref<'interval' | 'daily' | 'weekly'>('daily')
const everyMinutes = ref(60)
const clock = ref('09:00')
const weekday = ref(1)
const gateAgent = ref('')
const gatePrompt = ref('')
const mode = ref<'prompt' | 'goal'>('prompt')
const executorAgent = ref('')
const prompt = ref('')
const goal = ref('')
const managerPersona = ref('')
const outputChannel = ref('')
const outputTargets = ref<string[]>([])
const archiveScope = ref<'off' | 'buckets' | 'all'>('off')
const archiveBuckets = ref<string[]>([])
const archiveCursor = ref('')

const weekdays = [
  { value: 1, label: '周一' },
  { value: 2, label: '周二' },
  { value: 3, label: '周三' },
  { value: 4, label: '周四' },
  { value: 5, label: '周五' },
  { value: 6, label: '周六' },
  { value: 7, label: '周日' },
]

const running = computed(() => runs.value.some((item) => item.status === 'gating' || item.status === 'running'))
let timer = 0

watch(
  () => projects.currentId,
  () => {
    void load()
  },
  { immediate: true },
)

watch(running, (active) => {
  window.clearInterval(timer)
  if (active && typeof selectedId.value === 'number') {
    const id = selectedId.value
    timer = window.setInterval(() => void refreshRuns(id), 3000)
  }
})

onUnmounted(() => window.clearInterval(timer))

async function load() {
  phase.value = 'loading'
  notice.value = ''
  selectedId.value = null
  runs.value = []
  try {
    const [listed, roster, outlets, timeline] = await Promise.all([
      fetchDuties(),
      fetchAgents().catch(() => [] as AgentRecord[]),
      fetchOutputChannels().catch(() => [] as OutputChannel[]),
      fetchArchiveBuckets().catch(() => [] as ArchiveBucket[]),
    ])
    duties.value = listed
    agents.value = roster
    channels.value = outlets
    buckets.value = timeline
    phase.value = 'ready'
    if (listed[0]) select(listed[0])
  } catch (error: unknown) {
    phase.value = 'error'
    notice.value = error instanceof Error ? error.message : '定时任务没有读到。'
  }
}

function select(duty: DutyRecord | 'new') {
  confirmDelete.value = false
  saveError.value = ''
  if (duty === 'new') {
    selectedId.value = 'new'
    name.value = ''
    enabled.value = true
    kind.value = 'daily'
    everyMinutes.value = 60
    clock.value = '09:00'
    weekday.value = 1
    gateAgent.value = agents.value[0]?.name ?? ''
    gatePrompt.value = ''
    mode.value = 'prompt'
    executorAgent.value = agents.value[0]?.name ?? ''
    prompt.value = ''
    goal.value = ''
    managerPersona.value = ''
    outputChannel.value = ''
    outputTargets.value = []
    archiveScope.value = 'off'
    archiveBuckets.value = []
    archiveCursor.value = ''
    runs.value = []
    return
  }
  selectedId.value = duty.id
  name.value = duty.name
  enabled.value = duty.enabled
  kind.value = duty.kind
  everyMinutes.value = duty.everyMinutes || 60
  clock.value = duty.clock || '09:00'
  weekday.value = duty.weekday || 1
  gateAgent.value = duty.gateAgent
  gatePrompt.value = duty.gatePrompt
  mode.value = duty.mode
  executorAgent.value = duty.executorAgent
  prompt.value = duty.prompt
  goal.value = duty.goal
  managerPersona.value = duty.managerPersona
  outputChannel.value = duty.outputChannel || ''
  outputTargets.value = [...(duty.outputTargets || [])]
  archiveScope.value = duty.archiveScope || 'off'
  archiveBuckets.value = [...(duty.archiveBuckets || [])]
  archiveCursor.value = duty.archiveCursor || ''
  void refreshRuns(duty.id)
}

function toggleBucket(key: string) {
  archiveBuckets.value = archiveBuckets.value.includes(key)
    ? archiveBuckets.value.filter((item) => item !== key)
    : [...archiveBuckets.value, key]
}

function toggleTarget(channelId: string, targetId: string) {
  const selected = outputTargets.value.includes(targetId)
  outputTargets.value = selected
    ? outputTargets.value.filter((id) => id !== targetId)
    : [...outputTargets.value, targetId]
  outputChannel.value = outputTargets.value.length === 0 ? '' : channelId
}

const knownTargets = computed(() => new Set(channels.value.flatMap((channel) => channel.targets.map((target) => target.id))))
const orphanTargets = computed(() => outputTargets.value.filter((id) => !knownTargets.value.has(id)))

async function refreshRuns(id: number) {
  try {
    runs.value = await fetchDutyRuns(id)
  } catch (error: unknown) {
    saveError.value = error instanceof Error ? error.message : '运行记录没有读到。'
  }
}

function draft() {
  return {
    name: name.value,
    enabled: enabled.value,
    kind: kind.value,
    everyMinutes: Number(everyMinutes.value) || 0,
    clock: clock.value,
    weekday: kind.value === 'weekly' ? weekday.value : null,
    gateAgent: gateAgent.value,
    gatePrompt: gatePrompt.value,
    mode: mode.value,
    executorAgent: executorAgent.value,
    prompt: prompt.value,
    goal: goal.value,
    managerPersona: managerPersona.value,
    outputChannel: outputTargets.value.length === 0 ? '' : outputChannel.value,
    outputTargets: outputTargets.value,
    archiveScope: archiveScope.value,
    archiveBuckets: archiveScope.value === 'buckets' ? archiveBuckets.value : [],
  }
}

async function save() {
  saving.value = true
  saveError.value = ''
  try {
    const saved = await saveDuty(draft(), selectedId.value === 'new' ? undefined : selectedId.value ?? undefined)
    duties.value = await fetchDuties()
    const current = duties.value.find((item) => item.id === saved.id)
    if (current) select(current)
  } catch (error: unknown) {
    saveError.value = error instanceof Error ? error.message : '定时任务没有保存。'
  } finally {
    saving.value = false
  }
}

async function remove() {
  if (typeof selectedId.value !== 'number') return
  saving.value = true
  saveError.value = ''
  try {
    await deleteDuty(selectedId.value)
    confirmDelete.value = false
    await load()
  } catch (error: unknown) {
    saveError.value = error instanceof Error ? error.message : '定时任务没有删除。'
  } finally {
    saving.value = false
  }
}

async function start() {
  if (typeof selectedId.value !== 'number') return
  saveError.value = ''
  try {
    await runDuty(selectedId.value)
    await refreshRuns(selectedId.value)
  } catch (error: unknown) {
    saveError.value = error instanceof Error ? error.message : '这一轮没有启动。'
  }
}

function statusLabel(status: string): string {
  if (status === 'gating') return '正在判断'
  if (status === 'skipped') return '条件不满足'
  if (status === 'running') return '正在执行'
  if (status === 'done') return '已完成'
  if (status === 'failed') return '失败'
  return status
}

function when(value: string): string {
  if (!value) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  return new Intl.DateTimeFormat('zh-CN', {
    month: 'numeric',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
  }).format(date)
}

function scheduleLabel(duty: DutyRecord): string {
  if (duty.kind === 'interval') return `每 ${duty.everyMinutes} 分钟`
  if (duty.kind === 'weekly') return `${weekdays.find((day) => day.value === duty.weekday)?.label ?? ''} ${duty.clock}`
  return `每天 ${duty.clock}`
}
</script>

<template>
  <main class="duty-page">
    <header class="head">
      <h1>定时</h1>
      <p>到点先判断条件。可以让判断 agent 按坐标从时序桶里逐批拉新消息，执行 agent 也能自己查整库。执行完可以推到勾选的群。</p>
    </header>
    <p v-if="phase === 'loading'" class="note">正在读取。</p>
    <p v-else-if="phase === 'error'" class="note">{{ notice }}</p>
    <div v-else class="board">
      <div class="list">
        <button type="button" class="add" @click="select('new')">新建定时任务</button>
        <button
          v-for="duty in duties"
          :key="duty.id"
          type="button"
          :class="{ on: duty.id === selectedId }"
          @click="select(duty)"
        >
          <span>{{ duty.name }}</span>
          <span class="meta">{{ duty.enabled ? scheduleLabel(duty) : '停用' }}</span>
        </button>
        <p v-if="duties.length === 0" class="note">还没有定时任务。</p>
      </div>
      <form v-if="selectedId !== null" class="editor" @submit.prevent="save">
        <label>
          名称
          <input v-model="name" type="text" maxlength="80" />
        </label>
        <label class="check">
          <input v-model="enabled" type="checkbox" />
          启用
        </label>
        <fieldset>
          <legend>什么时候启动</legend>
          <div class="modes">
            <button type="button" :class="{ on: kind === 'interval' }" @click="kind = 'interval'">间隔</button>
            <button type="button" :class="{ on: kind === 'daily' }" @click="kind = 'daily'">每天</button>
            <button type="button" :class="{ on: kind === 'weekly' }" @click="kind = 'weekly'">每周</button>
          </div>
          <label v-if="kind === 'interval'">
            每隔多少分钟
            <input v-model.number="everyMinutes" type="number" min="1" max="10080" />
          </label>
          <label v-else>
            时间
            <input v-model="clock" type="time" />
          </label>
          <label v-if="kind === 'weekly'">
            星期
            <select v-model.number="weekday">
              <option v-for="day in weekdays" :key="day.value" :value="day.value">{{ day.label }}</option>
            </select>
          </label>
        </fieldset>
        <fieldset>
          <legend>先判断条件</legend>
          <label>
            判断的 agent
            <select v-model="gateAgent">
              <option value="">选择</option>
              <option v-for="agent in agents" :key="agent.name" :value="agent.name">{{ agent.name }}</option>
            </select>
          </label>
          <label>
            判断条件
            <textarea v-model="gatePrompt" rows="4" placeholder="什么情况下才执行。判断结果会带上原因和相关内容。" />
          </label>
        </fieldset>
        <fieldset>
          <legend>满足后再执行</legend>
          <label>
            执行的 agent
            <select v-model="executorAgent">
              <option value="">选择</option>
              <option v-for="agent in agents" :key="`run-${agent.name}`" :value="agent.name">{{ agent.name }}</option>
            </select>
          </label>
          <div class="modes">
            <button type="button" :class="{ on: mode === 'prompt' }" @click="mode = 'prompt'">提示词</button>
            <button type="button" :class="{ on: mode === 'goal' }" @click="mode = 'goal'">目标</button>
          </div>
          <label v-if="mode === 'prompt'">
            提示词
            <textarea v-model="prompt" rows="5" />
          </label>
          <template v-else>
            <label>
              目标
              <textarea v-model="goal" rows="4" />
            </label>
            <label>
              manager 人设
              <textarea v-model="managerPersona" rows="6" placeholder="这一轮 manager 怎么判断、怎么把目标做完。" />
            </label>
          </template>
        </fieldset>
        <fieldset>
          <legend>监听时序</legend>
          <p class="note">从开始监听时的最新坐标往后拉。每次是下一批。更早的内容，执行 agent 可以自己查。</p>
          <div class="modes">
            <button type="button" :class="{ on: archiveScope === 'off' }" @click="archiveScope = 'off'">不监听</button>
            <button type="button" :class="{ on: archiveScope === 'buckets' }" @click="archiveScope = 'buckets'">指定桶</button>
            <button type="button" :class="{ on: archiveScope === 'all' }" @click="archiveScope = 'all'">全部桶</button>
          </div>
          <p v-if="archiveCursor && archiveScope !== 'off'" class="note">已读坐标 {{ archiveCursor }}</p>
          <div v-if="archiveScope === 'buckets'" class="channel buckets">
            <p v-if="buckets.length === 0" class="note">还没有时序桶。</p>
            <label v-for="bucket in buckets" :key="bucket.key" class="check">
              <input
                type="checkbox"
                :checked="archiveBuckets.includes(bucket.key)"
                @change="toggleBucket(bucket.key)"
              />
              <span>
                {{ bucket.name }}
                <small>{{ bucket.kind === 'room' ? '群' : '私聊' }} · {{ bucket.messages }} 条<span v-if="bucket.latestAt"> · {{ bucket.latestAt }}</span></small>
              </span>
            </label>
          </div>
        </fieldset>
        <fieldset>
          <legend>执行完推送到</legend>
          <p class="note">不勾选就不推送。</p>
          <div v-for="channel in channels" :key="channel.id" class="channel">
            <strong>{{ channel.label }}</strong>
            <p v-if="channel.targets.length === 0" class="note">{{ channel.note }}</p>
            <label v-for="target in channel.targets" :key="target.id" class="check">
              <input
                type="checkbox"
                :checked="outputTargets.includes(target.id)"
                @change="toggleTarget(channel.id, target.id)"
              />
              {{ target.name }}
            </label>
          </div>
          <label v-for="id in orphanTargets" :key="id" class="check">
            <input type="checkbox" checked @change="toggleTarget(outputChannel || 'wecom', id)" />
            {{ id }}（当前不在群列表里）
          </label>
        </fieldset>
        <div class="actions">
          <button type="submit" :disabled="saving">{{ saving ? '正在保存' : '保存' }}</button>
          <button v-if="typeof selectedId === 'number'" type="button" :disabled="running" @click="start">立即运行</button>
          <button v-if="typeof selectedId === 'number'" type="button" class="quiet" @click="confirmDelete = true">删除</button>
        </div>
        <p v-if="saveError" class="warn">{{ saveError }}</p>
        <p v-if="confirmDelete" class="warn">
          删除后运行记录也一起去掉。
          <button type="button" @click="remove">确认删除</button>
          <button type="button" class="quiet" @click="confirmDelete = false">取消</button>
        </p>
        <section v-if="typeof selectedId === 'number'" class="runs">
          <h2>运行</h2>
          <p v-if="runs.length === 0" class="note">还没有跑过。</p>
          <article v-for="item in runs" :key="item.id">
            <header>
              <strong>{{ statusLabel(item.status) }}</strong>
              <time>{{ when(item.startedAt) }}</time>
            </header>
            <p v-if="item.gateReason"><span>原因</span>{{ item.gateReason }}</p>
            <p v-if="item.gateNotes"><span>相关内容</span>{{ item.gateNotes }}</p>
            <p v-if="item.output"><span>执行结果</span>{{ item.output }}</p>
            <p v-if="item.delivery"><span>推送</span>{{ item.delivery }}</p>
            <p v-if="item.error" class="warn">{{ item.error }}</p>
          </article>
        </section>
      </form>
      <p v-else class="note">选一个定时任务，或新建一个。</p>
    </div>
  </main>
</template>

<style scoped>
.duty-page {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
}

.head h1 {
  margin: 0;
  font-size: 28px;
  line-height: 1.2;
  font-weight: 650;
  letter-spacing: -0.03em;
}

.head p,
.note,
.meta {
  margin: 6px 0 0;
  color: var(--muted);
  font-size: 14px;
}

.board {
  display: grid;
  grid-template-columns: 240px minmax(0, 1fr);
  gap: 16px;
  flex: 1;
  min-height: 0;
  margin-top: 18px;
}

.list,
.editor {
  min-height: 0;
  overflow: auto;
}

.list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.list button,
.modes button,
.actions button {
  border: 1px solid var(--line);
  border-radius: 12px;
  background: var(--surface);
  color: var(--ink);
  cursor: pointer;
}

.list button {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  padding: 10px 12px;
  text-align: left;
}

.list button.on,
.modes button.on {
  border-color: var(--accent);
  background: var(--accent-soft);
  color: var(--accent);
}

.editor {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 16px 18px;
  border: 1px solid var(--line);
  border-radius: 16px;
  background: var(--surface);
}

label,
fieldset {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin: 0;
  border: 0;
  padding: 0;
  font-size: 13px;
  color: var(--muted);
}

input,
select,
textarea {
  border: 1px solid var(--line);
  border-radius: 10px;
  padding: 8px 10px;
  background: var(--paper);
  color: var(--ink);
  font: inherit;
}

.modes,
.actions,
.check {
  display: flex;
  flex-direction: row;
  align-items: center;
  gap: 8px;
}

.modes button,
.actions button {
  padding: 8px 12px;
}

.check {
  color: var(--ink);
}

.channel {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.channel strong {
  color: var(--ink);
}

.buckets {
  max-height: 280px;
  overflow: auto;
}

.buckets small {
  display: block;
  color: var(--muted);
}

.quiet {
  background: transparent;
}

.warn {
  margin: 0;
  color: var(--ink);
}

.runs {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.runs h2 {
  margin: 0;
  font-size: 16px;
}

article {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 12px;
  border: 1px solid var(--line);
  border-radius: 12px;
}

article header {
  display: flex;
  justify-content: space-between;
  gap: 8px;
}

article p {
  margin: 0;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

article span {
  display: block;
  color: var(--muted);
  font-size: 12px;
}

time {
  color: var(--muted);
  font-size: 12px;
}

@media (max-width: 720px) {
  .board {
    grid-template-columns: 1fr;
  }
}
</style>
