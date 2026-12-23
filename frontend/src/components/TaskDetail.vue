<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { fetchIssueAgents, createIssueAgentSession, fetchAgentConversations, fetchAgentConversation, fetchWorkSessions, openWorkSession, sendAgentConversation, fetchConversationFile, fetchIssueBody, fetchIssueNotes, fetchGoal, startGoal, stopGoal, confirmHitl, releaseHitl, scheduleRelease, deleteTask, markTaskShipped, releaseTaskResources, uploadHomeFile, type HomeAgentFile, type IssueAgent, type ConversationMessage, type ConversationPart, type IssueNote, type GoalStatus } from '@/api/client'
import { useProjectStore } from '@/stores/projects'
import { clipboardFiles, namedPaste, picture } from '@/pasteFiles'
import TaskNext from '@/components/TaskNext.vue'
import VirtualThread from '@/components/VirtualThread.vue'
import OwnerEdit from '@/components/OwnerEdit.vue'
import TaskPeople from '@/components/TaskPeople.vue'
import { agentTags } from '@/data/agentTags'
import {
  debugEnvHref,
  issueLayers,
  issueUnlocked,
  statusTone,
  type IssueEdge,
  type Task,
  type TaskIssue,
} from '@/data/tasks'

const props = defineProps<{
  task: Task
  canEditRelease?: boolean
  canDelete?: boolean
  codeNotice?: string
}>()

const emit = defineEmits<{
  close: []
  refresh: []
  hitlDone: []
  release: [date: string]
  owners: [owners: string[]]
  deleted: [code: string]
  shipped: [status: string, stage: string]
}>()

const projects = useProjectStore()
const maintainer = computed(() => projects.access === 'maintainer')
const canShip = computed(() => maintainer.value && props.task.status !== '已上线')

const releaseSaving = ref(false)
const releaseError = ref('')
const confirmDelete = ref(false)
const deleting = ref(false)
const deleteError = ref('')
const confirmShip = ref(false)
const shipping = ref(false)
const shipError = ref('')
const confirmRelease = ref(false)
const moreOpen = ref(false)
const releasing = ref(false)
const releaseResourceError = ref('')
const releasedNote = ref('')

watch(
  () => props.task.code,
  () => {
    confirmDelete.value = false
    deleteError.value = ''
    confirmShip.value = false
    shipError.value = ''
    confirmRelease.value = false
    releaseResourceError.value = ''
    releasedNote.value = ''
  },
)

async function releaseResources() {
  if (!maintainer.value || releasing.value || shipping.value || deleting.value) return
  if (!confirmRelease.value) {
    confirmRelease.value = true
    releaseResourceError.value = ''
    releasedNote.value = ''
    return
  }
  releasing.value = true
  releaseResourceError.value = ''
  try {
    const released = await releaseTaskResources(props.task.code)
    confirmRelease.value = false
    releasedNote.value = released.length === 0 ? '这张任务现在没有工作区。' : `已释放 ${released.map((issue) => '#' + issue).join('、')}。`
  } catch (error) {
    releaseResourceError.value = error instanceof Error ? error.message : '任务资源没有释放。'
    confirmRelease.value = false
  } finally {
    releasing.value = false
  }
}

async function shipTask() {
  if (!canShip.value || shipping.value || deleting.value) return
  if (!confirmShip.value) {
    confirmShip.value = true
    shipError.value = ''
    return
  }
  shipping.value = true
  shipError.value = ''
  try {
    const result = await markTaskShipped(props.task.code)
    confirmShip.value = false
    emit('shipped', result.status, result.stage)
  } catch (error) {
    shipError.value = error instanceof Error ? error.message : '没有标成已上线。'
    confirmShip.value = false
  } finally {
    shipping.value = false
  }
}

async function removeTask() {
  if (!props.canDelete || deleting.value) return
  if (!confirmDelete.value) {
    confirmDelete.value = true
    deleteError.value = ''
    return
  }
  deleting.value = true
  deleteError.value = ''
  try {
    await deleteTask(props.task.code)
    emit('deleted', props.task.code)
  } catch (error) {
    deleteError.value = error instanceof Error ? error.message : '任务没有删掉。'
    confirmDelete.value = false
  } finally {
    deleting.value = false
  }
}
const debugEnvUrl = computed(() => debugEnvHref(props.task.debugEnv))

async function saveRelease(event: Event) {
  const input = event.target as HTMLInputElement
  const value = input.value
  if (!value || value === (props.task.releaseOn ?? '') || releaseSaving.value) {
    input.value = props.task.releaseOn ?? ''
    return
  }
  releaseSaving.value = true
  releaseError.value = ''
  try {
    emit('release', await scheduleRelease(props.task.code, value))
  } catch (error) {
    releaseError.value = error instanceof Error ? error.message : '预计上线时间没有保存。'
    input.value = props.task.releaseOn ?? ''
  } finally {
    releaseSaving.value = false
  }
}

type ShownMessage = ConversationMessage & { agentId: string; agentName: string; agentTag: string; sessionId: string }
type WorkSession = {
  id: string
  title: string
  openedAt: number
  state: 'running' | 'interrupted' | 'closed' | 'open'
  current: boolean
}
type Relay = { fromName: string; fromTag: string }

const pane = ref<'issue' | 'goal' | 'agent'>('issue')
const sessionFull = ref(false)
const goalDraft = ref('')
const goalText = ref('')
const goalPhase = ref<GoalStatus['phase']>('idle')
const goalNote = ref('')
const goalError = ref('')
const goalBusy = ref(false)
const hitlDraft = ref('')
const hitlFiles = ref<HomeAgentFile[]>([])
const hitlUploading = ref(false)
const hitlBusy = ref(false)
const hitlError = ref('')
const hitlReason = ref('')
const hitlCleared = ref(false)
const hitlCollapsed = ref(false)
const hitlFull = ref(false)
let goalTimer = 0
const showHitl = computed(() => props.task.hitl && !hitlCleared.value)
const seats = ref<IssueAgent[]>([])
const focusAgent = ref<'group' | string>('group')
const sessionState = ref<'idle' | 'loading' | 'ready' | 'error'>('idle')
const creating = ref(false)
const createError = ref('')
const messages = ref<ShownMessage[]>([])
const selectedSessionId = ref('')
const storedSessions = ref<{ id: string; openedAt: number; current: boolean }[]>([])
const openingSession = ref(false)
const relayMessages = ref<ShownMessage[]>([])
const hasMore = ref(false)
const loadingOlder = ref(false)
const threadState = ref<'idle' | 'loading' | 'ready' | 'error'>('idle')
const draft = ref('')
const replyFiles = ref<HomeAgentFile[]>([])
const replyUploading = ref(false)
const sending = ref(false)
const sendError = ref('')
const threadEl = ref<{ el: HTMLElement | null } | null>(null)
const fileView = ref<{ name: string; path: string; text: string; binary: boolean } | null>(null)
const fileError = ref('')
let sessionRequest = 0
let threadRequest = 0
const streams = new Map<string, EventSource>()
const streamTimers = new Map<string, number>()
const openParts = ref(new Set<string>())
const currentSeat = computed(() => seats.value.find((seat) => seat.name === focusAgent.value) ?? null)
const orderedSeats = computed(() =>
  [...seats.value].sort((left, right) => {
    const rank = stageRank(left.tag) - stageRank(right.tag)
    return rank !== 0 ? rank : left.name.localeCompare(right.name, 'zh')
  }),
)

function stageRank(tag: string): number {
  const index = agentTags.indexOf(tag as (typeof agentTags)[number])
  return index < 0 ? agentTags.length : index
}
const stickToBottom = ref(true)
const bodyEl = ref<HTMLElement | null>(null)
const selectedId = ref(defaultIssueId(props.task))
const selectedEdgeId = ref('')
const focus = ref<'issue' | 'edge'>('issue')

function defaultIssueId(task: Task): string {
  return task.code
}

watch(
  () => props.task.code,
  async () => {
    selectedId.value = defaultIssueId(props.task)
    selectedEdgeId.value = ''
    focus.value = 'issue'
    sessionFull.value = false
    await nextTick()
    bodyEl.value?.scrollTo({ top: 0 })
  },
)

watch(pane, async () => {
  await nextTick()
  bodyEl.value?.scrollTo({ top: 0 })
  if (pane.value === 'goal' && !goalText.value) void refreshOpenGoal()
})

const graphIssues = computed(() => props.task.issues ?? [])
const graphEdges = computed(() => props.task.edges ?? [])
const hasChildren = computed(() => graphIssues.value.length > 0)
const orderedIssues = computed(() => issueLayers(graphIssues.value, graphEdges.value).flat())
const showingContract = computed(() => hasChildren.value && focus.value === 'edge')

const mainIssue = computed((): TaskIssue => ({
  id: props.task.code,
  url: props.task.issue.url,
  title: props.task.description,
  status: props.task.status,
  stage: props.task.stage,
  owner: props.task.owner,
  kind: props.task.issue.kind,
  author: props.task.issue.author,
  allowedScope: props.task.issue.allowedScope,
  blastRadius: props.task.issue.blastRadius,
  review: props.task.issue.review,
  version: props.task.issue.version,
  conclusion: props.task.issue.conclusion,
  mergeRequests: props.task.issue.mergeRequests,
  environments: props.task.issue.environments,
}))

const issueView = computed((): TaskIssue => {
  return graphIssues.value.find((item) => item.id === selectedId.value) ?? mainIssue.value
})

watch(
  [pane, () => issueView.value.id],
  ([nextPane, number]) => {
    if (nextPane !== 'agent') {
      closeStream()
      return
    }
    void loadRoster(number)
  },
)

async function loadRoster(number: string) {
  const request = ++sessionRequest
  sessionState.value = 'loading'
  createError.value = ''
  focusAgent.value = 'group'
  relayMessages.value = []
  try {
    const next = await fetchIssueAgents(number)
    if (request !== sessionRequest) return
    seats.value = next
    sessionState.value = 'ready'
    void loadView(number)
  } catch {
    if (request !== sessionRequest) return
    seats.value = []
    sessionState.value = 'error'
  }
}

function selectAgent(id: 'group' | string) {
  if (focusAgent.value === id) return
  focusAgent.value = id
  replyFiles.value = []
  void loadView(issueView.value.id)
}

async function loadView(number: string) {
  if (focusAgent.value === 'group') {
    await loadGroup(number)
    return
  }
  const seat = currentSeat.value
  if (!seat?.assigned || !seat.alive) {
    closeStream()
    messages.value = []
    threadState.value = 'ready'
    return
  }
  await loadThread(number, seat.name, seat.name)
}

async function createSession() {
  if (creating.value || focusAgent.value === 'group') return
  const agentId = focusAgent.value
  const number = issueView.value.id
  creating.value = true
  createError.value = ''
  try {
    const next = await createIssueAgentSession(number, agentId)
    const index = seats.value.findIndex((seat) => seat.name === agentId)
    if (index >= 0) seats.value[index] = next
    if (next.assigned && next.alive) await loadThread(number, next.name, next.name)
  } catch (error) {
    createError.value = error instanceof Error && error.message ? error.message : '创建 Agent 会话失败。'
  } finally {
    creating.value = false
  }
}

const selectedEdge = computed(() => graphEdges.value.find((edge) => edge.id === selectedEdgeId.value) ?? null)

const mergeRequests = computed(() => issueView.value.mergeRequests ?? [])
const environments = computed(() => issueView.value.environments ?? [])

function localAgentPrompt(number: string): string {
  return [
    `继续 Helix issue #${number} 的本地开发。`,
    '',
    '在本机的 qingflow-workspace 仓库根目录操作。不要使用 Helix worker 的 issue 工作区。',
    '',
    '按 skills/worktree-setup/SKILL.md：',
    `1. 为这次任务新建独立 worktree，目录是 .worktrees/task-${number}/。目录已存在就沿用。不要建到别的路径，也不要检出仓库的默认分支。`,
    `2. 读父 issue #${number} 正文的「子仓协同」。对列出的每个仓库，查出关联 MR 的 source_branch，fetch 这条分支，并在 .worktrees/task-${number}/<仓目录> 检出。`,
    `3. 运行 scripts/worktree-setup.sh ${number}`,
    '4. 做完后列出每个仓的 worktree 路径和实际检出的分支。某个仓没有 MR 或还没 clone，停在那一项并说明，不要猜分支名。',
  ].join('\n')
}

const localAgentCopied = ref(false)
let localAgentTimer = 0

async function copyLocalAgentPrompt() {
  const text = localAgentPrompt(props.task.code)
  try {
    await navigator.clipboard.writeText(text)
  } catch {
    const area = document.createElement('textarea')
    area.value = text
    area.setAttribute('readonly', '')
    area.style.position = 'fixed'
    area.style.left = '-9999px'
    document.body.appendChild(area)
    area.select()
    document.execCommand('copy')
    area.remove()
  }
  localAgentCopied.value = true
  window.clearTimeout(localAgentTimer)
  localAgentTimer = window.setTimeout(() => {
    localAgentCopied.value = false
  }, 2000)
}

const issueBody = ref('')
const issueBodyState = ref<'loading' | 'ready' | 'empty' | 'login' | 'error'>('loading')
const issueNotes = ref<Array<IssueNote & { time: string }>>([])
const latestNote = computed(() => issueNotes.value[issueNotes.value.length - 1] ?? null)
const hitlSource = computed(() => hitlReason.value || latestNote.value?.body || '')
const issueNotesState = ref<'loading' | 'ready' | 'empty' | 'login' | 'error'>('loading')
const notesExpanded = ref(false)
const hiddenNotes = computed(() => (issueNotes.value.length > 3 ? issueNotes.value.slice(1, -1) : []))
const leadingNotes = computed(() => (hiddenNotes.value.length > 0 ? issueNotes.value.slice(0, 1) : issueNotes.value))
const trailingNotes = computed(() => (hiddenNotes.value.length > 0 ? issueNotes.value.slice(-1) : []))

function applyGoal(status: GoalStatus) {
  goalPhase.value = status.phase
  goalNote.value = status.note
}

let hitlLoad = 0

async function loadHitlReason(code: string) {
  const request = ++hitlLoad
  hitlReason.value = ''
  try {
    const seats = await fetchIssueAgents(code)
    if (request !== hitlLoad || props.task.code !== code) return
    const manager = seats.find((seat) => seat.tag === 'manager' && seat.assigned)
    if (!manager) return
    const page = await fetchAgentConversations(code, manager.name)
    if (request !== hitlLoad || props.task.code !== code) return
    const latest = [...page.messages].reverse().find((item) => item.role === 'assistant' && item.preview)
    if (!latest) return
    const full = await fetchAgentConversation(code, manager.name, latest.seq)
    if (request !== hitlLoad || props.task.code !== code) return
    const text = full.parts.filter((part) => part.kind === 'text' && part.text).map((part) => part.text).join('\n')
    hitlReason.value = text.trim()
  } catch {
    if (request !== hitlLoad || props.task.code !== code) return
    hitlReason.value = ''
  }
}

async function submitHitl() {
  if (hitlUploading.value) {
    hitlError.value = '附件还在上传。'
    return
  }
  hitlBusy.value = true
  hitlError.value = ''
  try {
    const status = await confirmHitl(
      props.task.code,
      hitlDraft.value.trim(),
      hitlFiles.value.map((file) => ({ path: file.url, name: file.name })),
    )
    applyGoal(status)
    hitlCleared.value = true
    hitlDraft.value = ''
    hitlFiles.value = []
    emit('refresh')
    emit('hitlDone')
  } catch (error) {
    hitlError.value = error instanceof Error ? error.message : '确认没有送出去'
  } finally {
    hitlBusy.value = false
  }
}

async function dismissHitl() {
  hitlBusy.value = true
  hitlError.value = ''
  try {
    const status = await releaseHitl(props.task.code)
    applyGoal(status)
    hitlCleared.value = true
    emit('refresh')
    emit('hitlDone')
  } catch (error) {
    hitlError.value = error instanceof Error ? error.message : '确认没有结束'
  } finally {
    hitlBusy.value = false
  }
}

watch(
  [() => props.task.code, () => props.task.hitl],
  ([code, waiting]) => {
    hitlCleared.value = false
    hitlCollapsed.value = false
    hitlFull.value = false
    hitlDraft.value = ''
    hitlFiles.value = []
    hitlError.value = ''
    hitlReason.value = ''
    if (!waiting) return
    void loadHitlReason(code)
  },
  { immediate: true },
)

async function commitGoal() {
  const text = goalDraft.value.trim() || '做到测试通过'
  goalBusy.value = true
  goalError.value = ''
  try {
    const status = await startGoal(props.task.code, text)
    goalText.value = text
    applyGoal(status)
  }
  catch (error) {
    goalError.value = error instanceof Error ? error.message : '委托没有发出去'
  }
  finally {
    goalBusy.value = false
  }
}

async function clearGoal() {
  goalBusy.value = true
  goalError.value = ''
  try {
    await stopGoal(props.task.code)
    goalText.value = ''
    goalDraft.value = ''
    applyGoal({ phase: 'idle', note: '' })
  }
  catch (error) {
    goalError.value = error instanceof Error ? error.message : '委托没有停下来'
  }
  finally {
    goalBusy.value = false
  }
}

async function refreshGoal() {
  if (!goalText.value) return
  try {
    const status = await fetchGoal(props.task.code)
    // 托管标签没了（别人结束、manager 摘掉）→ 回到委托表单，别卡在假进度页
    if (status.phase === 'idle') {
      goalText.value = ''
      goalDraft.value = ''
      applyGoal(status)
      return
    }
    applyGoal(status)
  }
  catch {
    // 轮询失败时留着上一轮的阶段
  }
}

function stopGoalPoll() {
  window.clearInterval(goalTimer)
  goalTimer = 0
}

async function refreshOpenGoal() {
  try {
    const status = await fetchGoal(props.task.code)
    if (status.phase === 'idle') return
    if (!goalText.value) goalText.value = '做到测试通过'
    applyGoal(status)
  }
  catch {
    // 打不开进度时留在委托表单
  }
}

function startGoalPoll() {
  stopGoalPoll()
  if (!goalText.value) return
  goalTimer = window.setInterval(() => {
    void refreshGoal()
  }, 4000)
}

watch(goalText, () => {
  startGoalPoll()
})

async function resumeGoal(text: string) {
  goalBusy.value = true
  goalError.value = ''
  try {
    applyGoal(await startGoal(props.task.code, text))
    startGoalPoll()
  }
  catch (error) {
    goalError.value = error instanceof Error ? error.message : '委托没有发出去'
  }
  finally {
    goalBusy.value = false
  }
}

watch(
  () => issueView.value.id,
  (id) => {
    const requestId = id
    goalDraft.value = ''
    goalText.value = ''
    goalError.value = ''
    applyGoal({ phase: 'idle', note: '' })
    if (pane.value === 'goal') void refreshOpenGoal()
    issueBody.value = ''
    issueBodyState.value = 'loading'
    issueNotes.value = []
    issueNotesState.value = 'loading'
    notesExpanded.value = false
    fetchIssueBody(requestId)
      .then((text) => {
        if (issueView.value.id !== requestId) return
        issueBody.value = text
        issueBodyState.value = text ? 'ready' : 'empty'
      })
      .catch((error: unknown) => {
        if (issueView.value.id !== requestId) return
        issueBodyState.value = readFailure(error)
      })
    fetchIssueNotes(requestId)
      .then((notes) => {
        if (issueView.value.id !== requestId) return
        issueNotes.value = notes.map((note) => ({
          ...note,
          time: commentTime(note.createdAt),
        }))
        issueNotesState.value = notes.length > 0 ? 'ready' : 'empty'
      })
      .catch((error: unknown) => {
        if (issueView.value.id !== requestId) return
        issueNotesState.value = readFailure(error)
      })
  },
  { immediate: true },
)

function readFailure(error: unknown): 'login' | 'error' {
  return error instanceof Error && error.name === 'IssueReadAuthError' ? 'login' : 'error'
}

let issueTimer = 0
let rosterTimer = 0
let rosterPollRequest = 0

function notesSignature(list: Array<{ id: number; createdAt: string; body: string }>): string {
  return list.map((note) => `${note.id}:${note.createdAt}:${note.body.length}`).join('|')
}

async function pollIssue() {
  if (document.hidden || pane.value !== 'issue') return
  const id = issueView.value.id
  try {
    const [text, notes] = await Promise.all([fetchIssueBody(id), fetchIssueNotes(id)])
    if (id !== issueView.value.id) return
    if (text !== issueBody.value) {
      issueBody.value = text
      issueBodyState.value = text ? 'ready' : 'empty'
    }
    const mapped: Array<IssueNote & { time: string }> = notes.map((note) => ({
      ...note,
      time: commentTime(note.createdAt),
    }))
    if (notesSignature(mapped) !== notesSignature(issueNotes.value)) issueNotes.value = mapped
  }
  catch {
    // 静默，下一轮再试
  }
}

const detailRefreshing = ref(false)

async function refreshDetailData() {
  if (detailRefreshing.value) return
  detailRefreshing.value = true
  try {
    const id = issueView.value.id
    // 正文和评论
    const [text, notes] = await Promise.all([fetchIssueBody(id), fetchIssueNotes(id)])
    if (id === issueView.value.id) {
      issueBody.value = text
      issueBodyState.value = text ? 'ready' : 'empty'
      issueNotes.value = notes.map((note) => ({
        ...note,
        time: commentTime(note.createdAt),
      }))
      issueNotesState.value = notes.length > 0 ? 'ready' : 'empty'
    }
    // 席位
    const agents = await fetchIssueAgents(props.task.code)
    seats.value = agents
    // 目标
    void refreshOpenGoal()
    // 通知父组件刷新列表
    emit('refresh')
  }
  catch {
    // 刷新失败保持现有数据
  }
  finally {
    detailRefreshing.value = false
  }
}

async function pollRoster() {
  if (document.hidden || pane.value !== 'agent') return
  const id = issueView.value.id
  const request = ++rosterPollRequest
  try {
    const next = await fetchIssueAgents(id)
    if (request !== rosterPollRequest || id !== issueView.value.id) return
    const shape = (list: IssueAgent[]) =>
      list.map((seat) => [seat.name, seat.assigned, seat.alive, seat.workerId].join(':')).join('|')
    if (shape(next) !== shape(seats.value)) seats.value = next
    if (focusAgent.value === 'group' || threadState.value !== 'ready') return
    const seat = currentSeat.value
    if (!seat?.assigned || !seat.alive) return
    const page = await fetchAgentConversations(id, seat.name)
    if (request !== rosterPollRequest || id !== issueView.value.id) return
    const last = page.messages[page.messages.length - 1]
    if (!last || last.status !== 'running') return
    const loaded = messages.value.filter((message) => message.agentId === seat.name)
    const loadedSeq = loaded.length > 0 ? loaded[loaded.length - 1].seq : 0
    if (last.seq > loadedSeq) void loadView(id)
  }
  catch {
    // 静默，下一轮再试
  }
}

function commentTime(iso: string): string {
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return iso
  return new Intl.DateTimeFormat('zh-CN', {
    month: 'numeric',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  }).format(date)
}

function incoming(id: string): IssueEdge[] {
  return graphEdges.value.filter((edge) => edge.to === id)
}

function locked(issue: TaskIssue): boolean {
  return !issueUnlocked(issue, graphIssues.value, graphEdges.value)
}

function issueTitle(id: string): string {
  return graphIssues.value.find((issue) => issue.id === id)?.title ?? id
}

function selectIssue(id: string) {
  selectedId.value = id
  focus.value = 'issue'
}

function selectEdge(id: string) {
  const edge = graphEdges.value.find((item) => item.id === id)
  selectedEdgeId.value = id
  if (edge) selectedId.value = edge.to
  focus.value = 'edge'
  pane.value = 'issue'
}

function edgeSelected(edge: IssueEdge): boolean {
  return focus.value === 'edge' && selectedEdgeId.value === edge.id
}

function mrStateTone(state: string): string {
  if (state === '打开') return 'wait'
  if (state === '已合并') return 'done'
  return 'muted'
}

function foldHitl() {
  hitlCollapsed.value = true
  hitlFull.value = false
}

function onKeydown(event: KeyboardEvent) {
  if (event.key !== 'Escape') return
  if (document.querySelector('.palette-mask, .help-mask')) return
  if (moreOpen.value) {
    moreOpen.value = false
    return
  }
  if (fileView.value) {
    fileView.value = null
    return
  }
  if (hitlFull.value) {
    hitlFull.value = false
    return
  }
  if (sessionFull.value) {
    sessionFull.value = false
    return
  }
  emit('close')
}

const replying = computed(() =>
  focusAgent.value !== 'group' &&
  messages.value.some((message) => message.agentId === focusAgent.value && message.role === 'assistant' && message.status === 'running'),
)

async function loadGroup(number: string) {
  const request = ++threadRequest
  closeStream()
  threadState.value = 'loading'
  sendError.value = ''
  fileView.value = null
  const seated = seats.value.filter((seat) => seat.assigned && seat.alive)
  try {
    const pages = await Promise.all(seated.map((seat) => readPage(number, seat, undefined)))
    if (request !== threadRequest) return
    const flat = pages.flat().sort(byTime)
    relayMessages.value = flat
    messages.value = flat
    hasMore.value = false
    keepSession()
    threadState.value = 'ready'
    stickToBottom.value = true
    await nextTick()
    scrollThreadToEnd()
    for (const message of messages.value) {
      if (message.role === 'assistant' && message.status === 'running') watchStream(number, message.agentId, message.seq)
    }
  } catch {
    if (request !== threadRequest) return
    messages.value = []
    threadState.value = 'error'
  }
}

async function loadThread(number: string, agentId: string, agentName: string) {
  const request = ++threadRequest
  closeStream()
  threadState.value = 'loading'
  sendError.value = ''
  fileView.value = null
  try {
    const page = await fetchAgentConversations(number, agentId)
    if (request !== threadRequest) return
    storedSessions.value = []
    const full = await Promise.all(page.messages.map((item) => stamp(number, agentId, agentName, currentSeat.value?.tag ?? '', item)))
    if (request !== threadRequest) return
    messages.value = full
    hasMore.value = page.hasMore
    await loadWorkSessions(number, agentId)
    keepSession()
    threadState.value = 'ready'
    stickToBottom.value = true
    await nextTick()
    scrollThreadToEnd()
    const last = full[full.length - 1]
    if (last?.role === 'assistant' && last.status === 'running') watchStream(number, agentId, last.seq)
    void warmRelays(number, request)
  } catch {
    if (request !== threadRequest) return
    messages.value = []
    threadState.value = 'error'
  }
}

async function readPage(number: string, seat: IssueAgent, before?: number): Promise<ShownMessage[]> {
  const page = await fetchAgentConversations(number, seat.name, before)
  return Promise.all(page.messages.map((item) => stamp(number, seat.name, seat.name, seat.tag, item)))
}

async function stamp(number: string, agentId: string, agentName: string, agentTag: string, item: { seq: number; sessionId?: string }): Promise<ShownMessage> {
  const message = await fetchAgentConversation(number, agentId, item.seq)
  const sessionId = (message.sessionId || item.sessionId || '').trim() || 'current'
  return { ...message, parts: packParts(message.parts), agentId, agentName, agentTag, sessionId }
}

function packParts(parts: ConversationPart[] | undefined): ConversationPart[] {
  const packed: ConversationPart[] = []
  for (const part of parts ?? []) {
    if ((part.kind === 'text' || part.kind === 'thinking') && mergeText(packed, part.kind, part.text || '')) continue
    packed.push({ ...part })
  }
  return packed
}

function mergeText(parts: ConversationPart[], kind: 'text' | 'thinking', text: string): boolean {
  for (let index = parts.length - 1; index >= 0; index--) {
    const prev = parts[index]
    if (!prev || prev.kind === 'tool' || prev.kind === 'file') return false
    if (prev.kind === kind) {
      parts[index] = { ...prev, text: `${prev.text || ''}${text}` }
      return true
    }
  }
  return false
}

async function warmRelays(number: string, request: number) {
  if (relayMessages.value.length > 0) return
  const seated = seats.value.filter((seat) => seat.assigned && seat.alive)
  try {
    const pages = await Promise.all(seated.map((seat) => readPage(number, seat)))
    if (request !== threadRequest) return
    relayMessages.value = pages.flat()
  } catch {
    relayMessages.value = []
  }
}

const relays = computed(() => indexRelays(focusAgent.value === 'group' ? messages.value : relayMessages.value))

function indexRelays(list: ShownMessage[]): Map<string, Relay> {
  const found = new Map<string, Relay>()
  for (const message of list) {
    if (message.role !== 'assistant') continue
    for (const part of message.parts) {
      if (part.kind !== 'tool') continue
      const raw = `${part.arguments ?? ''}\n${part.observation ?? ''}`
      for (const sent of sentTasks(raw)) {
        const target = seatByKey(sent.target)
        if (!target || target.name === message.agentId || !sent.text) continue
        found.set(`${target.name}\u0000${sent.text}`, { fromName: message.agentName, fromTag: message.agentTag })
      }
    }
  }
  return found
}

function seatByKey(key: string): IssueAgent | undefined {
  if (/^\d+$/.test(key)) return seats.value.find((seat) => String(seat.name) === key)
  return seats.value.find((seat) => seat.tag === key || seat.name === key)
}

function sentTasks(raw: string): { target: string; text: string }[] {
  const found: { target: string; text: string }[] = []
  const marks = raw.matchAll(/\/agents\/([^/\\\s"'?]+)\/tasks/g)
  for (const mark of marks) {
    const start = Math.max(0, mark.index - 800)
    const window = raw.slice(start, mark.index + 4000)
    const text = readTaskText(window)
    if (text) found.push({ target: mark[1], text })
  }
  return found
}

function readTaskText(source: string): string {
  const plain = source.match(/"text"\s*:\s*"((?:\\.|[^"\\])*)"/)
  if (plain) return decodeTaskText(plain[1])
  const escaped = source.match(/\\"text\\"\s*:\s*\\"((?:\\.|[^"\\])*)\\"/)
  return escaped ? decodeTaskText(escaped[1]) : ''
}

function decodeTaskText(value: string): string {
  try {
    return JSON.parse(`"${value}"`).trim()
  } catch {
    return value.trim()
  }
}

function messageText(message: ShownMessage): string {
  return message.parts.filter((part) => part.kind === 'text' && part.text).map((part) => part.text ?? '').join('\n').trim()
}

function relayOf(message: ShownMessage): Relay | undefined {
  if (message.role !== 'user') return undefined
  const text = messageText(message)
  return text ? relays.value.get(`${message.agentId}\u0000${text}`) : undefined
}

function place(message: ShownMessage): 'user' | 'relay' | 'assistant' {
  if (relayOf(message)) return 'relay'
  return message.role === 'user' ? 'user' : 'assistant'
}

function showIdentity(message: ShownMessage): boolean {
  return focusAgent.value === 'group' || place(message) === 'relay'
}

function messageClock(ms: number): string {
  const date = new Date(ms)
  if (Number.isNaN(date.getTime())) return ''
  const now = new Date()
  const clock = new Intl.DateTimeFormat('zh-CN', { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }).format(date)
  const sameDay = date.getFullYear() === now.getFullYear() && date.getMonth() === now.getMonth() && date.getDate() === now.getDate()
  if (sameDay) return clock
  const day = new Intl.DateTimeFormat('zh-CN', { month: 'numeric', day: 'numeric' }).format(date)
  return `${day} ${clock}`
}

function messageStamp(ms: number): string {
  const date = new Date(ms)
  return Number.isNaN(date.getTime()) ? '' : date.toISOString()
}

function showTimeNode(index: number): boolean {
  const message = visibleMessages.value[index]
  if (!message) return false
  if (index === 0) return true
  return messageClock(message.createdAt) !== messageClock(visibleMessages.value[index - 1].createdAt)
}

function identity(message: ShownMessage): { mark: string; name: string; tag: string; toward: string } {
  const relay = relayOf(message)
  if (relay) {
    return {
      mark: relay.fromName.slice(0, 1) || '·',
      name: relay.fromName,
      tag: relay.fromTag === relay.fromName ? '' : relay.fromTag,
      toward: message.agentTag || message.agentName,
    }
  }
  if (message.role === 'user') {
    return { mark: '你', name: '你', tag: '', toward: message.agentTag || message.agentName }
  }
  return {
    mark: message.agentName.slice(0, 1) || '·',
    name: message.agentName,
    tag: message.agentTag === message.agentName ? '' : message.agentTag,
    toward: '',
  }
}

function byTime(left: ShownMessage, right: ShownMessage): number {
  return left.createdAt - right.createdAt || left.agentId.localeCompare(right.agentId, 'zh') || left.seq - right.seq
}

function threadNode(): HTMLElement | null {
  const value = threadEl.value as { el?: HTMLElement | null } | null
  return value?.el ?? null
}

function messageKey(message: ShownMessage) {
  return `${message.agentId}-${message.sessionId}-${message.seq}`
}

function clip(text: string, limit: number): string {
  const flat = text.replace(/\s+/g, ' ').trim()
  if (!flat) return '当前会话'
  return flat.length > limit ? `${flat.slice(0, limit)}…` : flat
}

const workSessions = computed((): WorkSession[] => {
  if (focusAgent.value === 'group') return []
  const groups = new Map<string, ShownMessage[]>()
  for (const message of messages.value) {
    if (message.agentId !== focusAgent.value) continue
    const id = message.sessionId || 'current'
    const list = groups.get(id) ?? []
    list.push(message)
    groups.set(id, list)
  }
  const known = storedSessions.value.length
    ? storedSessions.value.map((item) => ({ id: item.id, openedAt: item.openedAt, current: item.current }))
    : [...groups.keys()].map((id) => ({
        id,
        openedAt: groups.get(id)?.[0]?.createdAt ?? 0,
        current: false,
      }))
  const sessions = known.map((item) => {
    const ordered = [...(groups.get(item.id) ?? [])].sort(byTime)
    const firstUser = ordered.find((message) => message.role === 'user')
    const last = ordered[ordered.length - 1]
    const state: WorkSession['state'] = !ordered.length
      ? 'open'
      : ordered.some((message) => message.role === 'assistant' && message.status === 'running')
        ? 'running'
        : last?.status === 'failed'
          ? 'interrupted'
          : 'closed'
    return {
      id: item.id,
      title: firstUser ? clip(messageText(firstUser), 18) : '新会话',
      openedAt: item.openedAt || ordered[0]?.createdAt || 0,
      state,
      current: item.current,
    }
  })
  sessions.sort((left, right) => left.openedAt - right.openedAt)
  if (!storedSessions.value.length && sessions.length) sessions[sessions.length - 1].current = true
  return sessions
})

const canOpenWork = computed(() => {
  const seat = currentSeat.value
  if (!seat || focusAgent.value === 'group') return false
  return seat.tag !== 'manager' && seat.name !== 'manager'
})

const visibleMessages = computed(() => {
  if (focusAgent.value === 'group') return messages.value
  const id = selectedSessionId.value
  if (!id) return messages.value
  return messages.value.filter((message) => (message.sessionId || 'current') === id)
})

const readingHistory = computed(() => {
  if (focusAgent.value === 'group') return false
  const current = workSessions.value.find((item) => item.current)
  return !!current && selectedSessionId.value !== current.id
})

function keepSession() {
  const list = workSessions.value
  if (!list.length) {
    selectedSessionId.value = ''
    return
  }
  if (!list.some((item) => item.id === selectedSessionId.value)) {
    selectedSessionId.value = (list.find((item) => item.current) ?? list[list.length - 1]).id
  }
}

function openCurrentSession() {
  const current = workSessions.value.find((item) => item.current)
  if (current) selectedSessionId.value = current.id
}

async function loadWorkSessions(number: string, agentId: string) {
  try {
    storedSessions.value = await fetchWorkSessions(number, agentId)
  } catch {
    storedSessions.value = []
  }
}

async function startWorkSession() {
  const number = issueView.value.id
  const agent = currentSeat.value
  if (!number || !agent || !canOpenWork.value || openingSession.value) return
  openingSession.value = true
  sendError.value = ''
  try {
    await openWorkSession(number, agent.name)
    await loadThread(number, agent.name, agent.name)
    const opened = storedSessions.value.find((item) => item.current)
    if (opened) selectedSessionId.value = opened.id
  } catch (error) {
    sendError.value = error instanceof Error ? error.message : '新会话没有打开。'
  } finally {
    openingSession.value = false
  }
}

function sessionStateLabel(state: WorkSession['state']): string {
  if (state === 'running') return '进行中'
  if (state === 'interrupted') return '已中断'
  if (state === 'open') return '未开始'
  return '已结束'
}

function sessionTitle(message: ShownMessage): string {
  const id = message.sessionId || 'current'
  const ordered = messages.value
    .filter((item) => item.agentId === message.agentId && (item.sessionId || 'current') === id)
    .sort(byTime)
  const firstUser = ordered.find((item) => item.role === 'user')
  return clip(firstUser ? messageText(firstUser) : '', 18)
}

function showSessionTag(message: ShownMessage): boolean {
  if (focusAgent.value !== 'group') return false
  const ids = new Set(messages.value.filter((item) => item.agentId === message.agentId).map((item) => item.sessionId || 'current'))
  return ids.size > 1
}

function sessionShift(index: number): boolean {
  if (focusAgent.value !== 'group') return false
  const message = visibleMessages.value[index]
  if (!message) return false
  for (let cursor = index - 1; cursor >= 0; cursor -= 1) {
    const previous = visibleMessages.value[cursor]
    if (previous.agentId !== message.agentId) continue
    return (previous.sessionId || 'current') !== (message.sessionId || 'current')
  }
  return false
}

async function loadOlder() {
  if (focusAgent.value === 'group') return
  const el = threadNode()
  const oldest = messages.value[0]
  const seat = currentSeat.value
  if (!el || !oldest || !seat || !hasMore.value || loadingOlder.value) return
  const number = issueView.value.id
  const request = threadRequest
  loadingOlder.value = true
  const beforeHeight = el.scrollHeight
  try {
    const page = await fetchAgentConversations(number, seat.name, oldest.seq)
    if (request !== threadRequest) return
    const full = await Promise.all(page.messages.map((item) => stamp(number, seat.name, seat.name, seat.tag, item)))
    if (request !== threadRequest) return
    messages.value = [...full, ...messages.value]
    hasMore.value = page.hasMore
    await nextTick()
    el.scrollTop = el.scrollHeight - beforeHeight
  } catch {
    sendError.value = '更早的消息没有读到。'
  } finally {
    loadingOlder.value = false
  }
}

function onThreadScroll(event: Event) {
  const el = event.target as HTMLElement
  stickToBottom.value = el.scrollHeight - el.scrollTop - el.clientHeight < 48
  if (!stickToBottom.value && el.scrollTop < 24) void loadOlder()
}

async function send() {
  const text = draft.value.trim()
  const seat = currentSeat.value
  const files = replyFiles.value.map((file) => ({ path: file.url, name: file.name }))
  if (replyUploading.value || sending.value || replying.value || !seat || (!text && !files.length)) return
  const number = issueView.value.id
  sending.value = true
  sendError.value = ''
  try {
    const sent = await sendAgentConversation(number, seat.name, text, files)
    draft.value = ''
    replyFiles.value = []
    const sessionId = workSessions.value.find((item) => item.current)?.id || selectedSessionId.value || 'current'
    const user = { ...sent.user, agentId: seat.name, agentName: seat.name, agentTag: seat.tag, sessionId: sent.user.sessionId || sessionId }
    const assistant = { ...sent.assistant, agentId: seat.name, agentName: seat.name, agentTag: seat.tag, sessionId: sent.assistant.sessionId || sessionId }
    messages.value = messages.value.filter((message) => message.agentId !== seat.name || (message.seq !== user.seq && message.seq !== assistant.seq))
    messages.value.push(user, assistant)
    stickToBottom.value = true
    await nextTick()
    scrollThreadToEnd()
    if (assistant.status === 'running') watchStream(number, seat.name, assistant.seq)
  } catch (error) {
    sendError.value = error instanceof Error && error.message ? error.message : '消息没有送出去。'
  } finally {
    sending.value = false
  }
}

let draftComposing = false

function onDraftCompositionStart() {
  draftComposing = true
}

function onDraftCompositionEnd() {
  window.setTimeout(() => {
    draftComposing = false
  }, 0)
}

function onDraftKeydown(event: KeyboardEvent) {
  if (event.key !== 'Enter' || event.shiftKey) return
  if (event.isComposing || event.keyCode === 229 || draftComposing) return
  event.preventDefault()
  void send()
}

function watchStream(number: string, agentId: string, seq: number) {
  const key = `${agentId}:${seq}`
  streams.get(key)?.close()
  const previous = streamTimers.get(key)
  if (previous) window.clearTimeout(previous)
  streamTimers.delete(key)
  const source = new EventSource(`/api/issues/${encodeURIComponent(number)}/agents/${encodeURIComponent(agentId)}/conversations/${seq}/stream`)
  streams.set(key, source)
  let draft: ShownMessage | undefined
  let timer = 0
  const current = () => {
    const index = messages.value.findIndex((message) => message.agentId === agentId && message.seq === seq)
    const message = index < 0 ? undefined : messages.value[index]
    return { index, message }
  }
  const flush = () => {
    if (timer) window.clearTimeout(timer)
    timer = 0
    streamTimers.delete(key)
    if (!draft) return
    const next = draft
    draft = undefined
    const { index } = current()
    if (index >= 0) messages.value[index] = next
    if (stickToBottom.value) void nextTick(scrollThreadToEnd)
  }
  const hold = (next: ShownMessage) => {
    draft = next
    if (timer) return
    timer = window.setTimeout(flush, 150)
    streamTimers.set(key, timer)
  }
  const apply = (kind: string) => (event: MessageEvent) => {
    const data = JSON.parse(event.data) as ConversationMessage & ConversationPart & { status?: ConversationMessage['status'] }
    const { index, message } = current()
    const base = draft ?? message
    if (index < 0 || !base) return
    if (kind === 'snapshot') {
      draft = undefined
      flush()
      messages.value[index] = {
        ...(data as ConversationMessage),
        parts: packParts((data as ConversationMessage).parts),
        agentId,
        agentName: base.agentName,
        agentTag: base.agentTag,
        sessionId: (data as ConversationMessage).sessionId || base.sessionId || 'current',
      }
      if (stickToBottom.value) void nextTick(scrollThreadToEnd)
      return
    }
    if (kind === 'done') {
      draft = { ...base, status: data.status === 'failed' ? 'failed' : 'done' }
      flush()
      source.close()
      if (streams.get(key) === source) streams.delete(key)
      return
    }
    const parts = base.parts.slice()
    if (kind === 'text' || kind === 'thinking') {
      if (!mergeText(parts, kind, data.text || '')) parts.push({ kind, text: data.text || '' })
    } else if (kind === 'tool') {
      const found = parts.findIndex((part) => part.kind === 'tool' && part.id === data.id)
      if (found >= 0) parts[found] = { ...data, kind: 'tool' }
      else parts.push({ ...data, kind: 'tool' })
    } else if (kind === 'file') {
      if (!parts.some((part) => part.kind === 'file' && part.path === data.path)) {
        parts.push({ kind: 'file', name: data.name, path: data.path })
      }
    }
    hold({ ...base, parts })
  }
  source.addEventListener('snapshot', apply('snapshot'))
  source.addEventListener('text', apply('text'))
  source.addEventListener('thinking', apply('thinking'))
  source.addEventListener('tool', apply('tool'))
  source.addEventListener('file', apply('file'))
  source.addEventListener('done', apply('done'))
  source.onerror = () => {
    const { message } = current()
    const base = draft ?? message
    if (!base || base.status !== 'running') {
      flush()
      source.close()
      if (streams.get(key) === source) streams.delete(key)
      return
    }
    void fetchAgentConversation(number, agentId, seq).then((fresh) => {
      if (streams.get(key) !== source) return
      const { index } = current()
      if (index >= 0) {
        draft = undefined
        if (timer) window.clearTimeout(timer)
        timer = 0
        streamTimers.delete(key)
        messages.value[index] = { ...fresh, parts: packParts(fresh.parts), agentId, agentName: base.agentName, agentTag: base.agentTag, sessionId: fresh.sessionId || base.sessionId || 'current' }
      }
      if (fresh.status !== 'running') {
        source.close()
        if (streams.get(key) === source) streams.delete(key)
      }
    }).catch(() => {})
  }
}

function partKey(message: ShownMessage, index: number): string {
  return `${message.agentId}:${message.seq}:${index}`
}

function partOpen(message: ShownMessage, index: number): boolean {
  return openParts.value.has(partKey(message, index))
}

function onPartToggle(message: ShownMessage, index: number, event: Event) {
  const key = partKey(message, index)
  const open = (event.target as HTMLDetailsElement).open
  if (open === openParts.value.has(key)) return
  const next = new Set(openParts.value)
  if (open) next.add(key)
  else next.delete(key)
  openParts.value = next
}

function closeStream() {
  for (const timer of streamTimers.values()) window.clearTimeout(timer)
  streamTimers.clear()
  for (const source of streams.values()) source.close()
  streams.clear()
}

function scrollThreadToEnd() {
  const el = threadNode()
  if (!el) return
  el.scrollTop = el.scrollHeight
}

function remotePath(path: string | undefined) {
  return !!path && /^https?:\/\//i.test(path)
}

async function uploadChosen(chosen: File[], target: 'hitl' | 'reply') {
  const batch = chosen.filter((file) => file.size > 0).map(namedPaste)
  if (!batch.length) return
  const busy = target === 'hitl' ? hitlUploading : replyUploading
  const list = target === 'hitl' ? hitlFiles : replyFiles
  const error = target === 'hitl' ? hitlError : sendError
  busy.value = true
  error.value = ''
  try {
    for (const file of batch) {
      list.value = [...list.value, await uploadHomeFile(file)]
    }
  } catch (caught) {
    error.value = caught instanceof Error ? caught.message : '附件没有传上去。'
  } finally {
    busy.value = false
  }
}

function onHitlPaste(event: ClipboardEvent) {
  const chosen = clipboardFiles(event.clipboardData)
  if (!chosen.length) return
  event.preventDefault()
  void uploadChosen(chosen, 'hitl')
}

function onHitlDrop(event: DragEvent) {
  void uploadChosen(Array.from(event.dataTransfer?.files ?? []), 'hitl')
}

function onReplyPaste(event: ClipboardEvent) {
  const chosen = clipboardFiles(event.clipboardData)
  if (!chosen.length) return
  event.preventDefault()
  void uploadChosen(chosen, 'reply')
}

function onReplyDrop(event: DragEvent) {
  void uploadChosen(Array.from(event.dataTransfer?.files ?? []), 'reply')
}

async function pickFiles(event: Event, target: 'hitl' | 'reply') {
  const input = event.target as HTMLInputElement
  const chosen = Array.from(input.files ?? [])
  input.value = ''
  await uploadChosen(chosen, target)
}

function removeHitlFile(url: string) {
  hitlFiles.value = hitlFiles.value.filter((file) => file.url !== url)
}

function removeReplyFile(url: string) {
  replyFiles.value = replyFiles.value.filter((file) => file.url !== url)
}

async function openAttachment(path: string | undefined, agentId: string) {
  if (!path) return
  const number = issueView.value.id
  fileError.value = ''
  fileView.value = { name: path.split('/').pop() || path, path, text: '', binary: false }
  try {
    const file = await fetchConversationFile(number, path, agentId)
    if (fileView.value?.path !== path) return
    fileView.value = file
  } catch (error) {
    fileError.value = error instanceof Error && error.message ? error.message : '附件没有打开。'
  }
}

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  issueTimer = window.setInterval(() => void pollIssue(), 12000)
  rosterTimer = window.setInterval(() => void pollRoster(), 6000)
  if (goalText.value) {
    void resumeGoal(goalText.value)
    return
  }
  if (pane.value === 'goal') void refreshOpenGoal()
})
onUnmounted(() => {
  closeStream()
  stopGoalPoll()
  window.clearInterval(issueTimer)
  window.clearInterval(rosterTimer)
  window.clearTimeout(localAgentTimer)
  window.removeEventListener('keydown', onKeydown)
})
</script>

<template>
  <section class="detail" aria-labelledby="task-detail-title">
    <header class="detail-head">
      <div class="detail-title">
        <button class="back" type="button" @click="emit('close')">返回</button>
        <span class="code">#{{ task.code }}</span>
        <button type="button" class="local-agent" @click="copyLocalAgentPrompt">
          {{ localAgentCopied ? '已复制' : '本地Agent继续' }}
        </button>
        <button type="button" class="refresh-detail" :disabled="detailRefreshing" @click="refreshDetailData">
          {{ detailRefreshing ? '刷新中…' : '刷新' }}
        </button>
        <div class="more">
          <button type="button" class="more-toggle" :aria-expanded="moreOpen" @click="moreOpen = !moreOpen">更多</button>
          <div v-if="moreOpen" class="more-menu">
            <button v-if="canShip" type="button" class="ship-task" :disabled="shipping || deleting" @click="shipTask">
              {{ shipping ? '标记中' : confirmShip ? '确认已上线' : '已上线' }}
            </button>
            <button v-if="maintainer" type="button" class="release-resources" :disabled="releasing || shipping || deleting" @click="releaseResources">
              {{ releasing ? '释放中' : confirmRelease ? '确认释放资源' : '释放资源' }}
            </button>
            <button v-if="canDelete" type="button" class="delete-task" :disabled="deleting || shipping" @click="removeTask">
              {{ deleting ? '删除中' : confirmDelete ? '确认删除' : '删除任务' }}
            </button>
          </div>
        </div>
      </div>
      <p v-if="shipError" class="release-error">{{ shipError }}</p>
      <p v-if="confirmRelease" class="delete-note">会删掉这张任务和子 issue 在 worker 上的工作区、编辑器和会话。</p>
      <p v-if="releaseResourceError" class="release-error">{{ releaseResourceError }}</p>
      <p v-if="releasedNote" class="delete-note">{{ releasedNote }}</p>
      <p v-if="confirmDelete" class="delete-note">会从 GitLab 删掉这张任务{{ hasChildren ? '和它的子 issue' : '' }}，删掉后找不回来。</p>
      <p v-if="deleteError" class="release-error">{{ deleteError }}</p>
      <h2 id="task-detail-title">{{ task.description }}</h2>
      <span class="state" :class="statusTone(task.status)">{{ task.status }}</span>
      <label v-if="canEditRelease" class="release-edit">
        预计上线时间
        <input type="date" :value="task.releaseOn ?? ''" :disabled="releaseSaving" @change="saveRelease" />
      </label>
      <span v-else-if="task.releaseOn" class="release-on">{{ task.releaseOn }} 发布</span>
      <p v-if="releaseError" class="release-error">{{ releaseError }}</p>
      <TaskPeople part="creator" labeled :creator="task.issue.author" />
      <OwnerEdit labeled :code="task.code" :owners="task.owners ?? []" @saved="emit('owners', $event)" />
      <p class="debug-env">
        <span>调试环境</span>
        <a v-if="debugEnvUrl" :href="debugEnvUrl" target="_blank" rel="noreferrer">{{ debugEnvUrl }}</a>
        <span v-else class="empty">还没有调试环境。</span>
      </p>
      <nav v-if="hasChildren" class="lane" aria-label="主 issue 和实现顺序">
        <button
          type="button"
          class="chip main"
          :class="{ on: focus === 'issue' && selectedId === task.code }"
          @click="selectIssue(task.code)"
        >
          <span class="chip-role">主</span>
          <span class="code">#{{ task.code }}</span>
        </button>
        <span class="lane-k">顺序</span>
        <template v-for="issue in orderedIssues" :key="issue.id">
          <button
            v-for="edge in incoming(issue.id)"
            :key="edge.id"
            type="button"
            class="knot"
            :class="[edge.needsContract ? '要契约' : '顺序', { on: edgeSelected(edge) }]"
            :title="edge.contractRef ? `${issueTitle(edge.from)} → ${issue.title} · ${edge.contractRef}` : `${issueTitle(edge.from)} → ${issue.title}`"
            @click="selectEdge(edge.id)"
          >
            {{ edge.needsContract ? '要契约' : '顺序' }}
          </button>
          <button
            type="button"
            class="chip"
            :class="{ on: focus === 'issue' && issue.id === selectedId, locked: locked(issue) }"
            @click="selectIssue(issue.id)"
          >
            <span class="code">#{{ issue.id }}</span>
            <span class="chip-title">{{ issue.title }}</span>
            <span v-if="locked(issue)" class="chip-meta warn">未解锁</span>
          </button>
        </template>
      </nav>
      <div class="panes" role="tablist" aria-label="详情内容">
        <button type="button" role="tab" :aria-selected="pane === 'issue'" :class="{ on: pane === 'issue' }" @click="pane = 'issue'">
          Issue 信息
        </button>
        <button type="button" role="tab" :aria-selected="pane === 'goal'" :class="{ on: pane === 'goal' }" @click="pane = 'goal'">
          目标
        </button>
        <button type="button" role="tab" :aria-selected="pane === 'agent'" :class="{ on: pane === 'agent' }" @click="pane = 'agent'">
          Agent 会话
        </button>
      </div>
    </header>

    <section v-if="showHitl" class="hitl-panel" :class="{ folded: hitlCollapsed, full: hitlFull }" aria-label="待确认">
      <template v-if="hitlCollapsed">
        <p class="hitl-kicker">待确认</p>
        <p class="hitl-bar">manager 停在这里，需要你的决定。</p>
        <button type="button" class="hitl-toggle" @click="hitlCollapsed = false">展开</button>
      </template>
      <template v-else>
        <div class="hitl-head">
          <div>
            <p class="hitl-kicker">待确认</p>
            <h3>交给你确认</h3>
          </div>
          <div class="hitl-tools">
            <button type="button" class="hitl-toggle" :aria-pressed="hitlFull" @click="hitlFull = !hitlFull">
              {{ hitlFull ? '退出全屏' : '全屏' }}
            </button>
            <button type="button" class="hitl-toggle" @click="foldHitl">收起</button>
          </div>
        </div>
        <p class="hitl-lead">写下你的决定；确认并继续会摘掉 ai/hitl，交回 manager。</p>
        <div v-if="hitlSource" class="hitl-reason issue-body" v-md="hitlSource" />
        <p v-else class="hitl-empty">这张 issue 上还没有评论。决定写在下面。</p>
        <label class="hitl-field" @dragover.prevent @drop.prevent="onHitlDrop">
          <span>你的决定</span>
          <ul v-if="hitlFiles.length" class="pending">
            <li v-for="file in hitlFiles" :key="file.url">
              <img v-if="picture(file.name)" :src="file.url" :alt="file.name" />
              <span>{{ file.name }}</span>
              <button type="button" @click="removeHitlFile(file.url)">移除</button>
            </li>
          </ul>
          <textarea v-model="hitlDraft" rows="2" placeholder="按提案继续，图片和文件可以直接粘贴" @paste="onHitlPaste" />
        </label>
        <p v-if="hitlError" class="goal-error">{{ hitlError }}</p>
        <div class="hitl-actions">
          <label class="attach">
            {{ hitlUploading ? '正在上传' : '附件' }}
            <input type="file" multiple :disabled="hitlBusy || hitlUploading" @change="pickFiles($event, 'hitl')" />
          </label>
          <button type="button" class="hitl-go" :disabled="hitlBusy || hitlUploading" @click="submitHitl">确认并继续</button>
          <button type="button" class="hitl-stop" :disabled="hitlBusy" @click="dismissHitl">结束确认</button>
        </div>
      </template>
    </section>

    <div v-if="pane === 'issue'" ref="bodyEl" class="detail-body">
      <div class="issue-actions">
        <p v-if="codeNotice" class="code-note">{{ codeNotice }}</p>
        <RouterLink class="spec-entry" :to="{ name: 'task-spec', params: { code: task.code } }">规格</RouterLink>
        <a class="code-entry" :href="`/api/tasks/${task.code}/code`" target="_blank" rel="noopener noreferrer">看代码</a>
        <a
          v-if="!showingContract"
          class="gitlab"
          :href="issueView.url"
          target="_blank"
          rel="noopener noreferrer"
        >在 GitLab 打开 #{{ issueView.id }}</a>
      </div>
      <section v-if="showingContract && selectedEdge" class="contract">
        <h3>
          依赖
          <span>{{ selectedEdge.needsContract ? '要契约' : '顺序' }}</span>
        </h3>
        <p class="contract-ends">{{ issueTitle(selectedEdge.from) }} → {{ issueTitle(selectedEdge.to) }}</p>
        <p v-if="selectedEdge.contractRef" class="body">{{ selectedEdge.contractRef }}</p>
        <p v-else class="graph-note">这条边只表示实现顺序。</p>
        <p v-if="selectedEdge.needsContract" class="graph-note">承诺和有没有锚定在这份规格里，不在库里。</p>
      </section>

      <template v-else>
      <section class="next-panel">
        <h3>下一步</h3>
        <TaskNext :task="task" variant="panel" />
      </section>
      <h3 v-if="hasChildren && issueView.id !== task.code" class="issue-heading">
        <span class="code">#{{ issueView.id }}</span>
        {{ issueView.title }}
      </h3>
      <p v-if="hasChildren && issueView.id !== task.code" class="issue-creator">创建人 {{ issueView.author }}</p>
      <dl class="facts">
        <div>
          <dt>性质</dt>
          <dd>{{ issueView.kind }}</dd>
        </div>
        <div>
          <dt>阶段</dt>
          <dd>{{ issueView.stage }}</dd>
        </div>
        <div>
          <dt>状态</dt>
          <dd><span class="state" :class="statusTone(issueView.status)">{{ issueView.status }}</span></dd>
        </div>
        <div>
          <dt>版本</dt>
          <dd>{{ issueView.version || '未排期' }}</dd>
        </div>
      </dl>

      <section class="bounds">
        <div>
          <h3>允许变更范围</h3>
          <p>{{ issueView.allowedScope }}</p>
        </div>
        <div>
          <h3>爆炸半径</h3>
          <p>{{ issueView.blastRadius }}</p>
        </div>
      </section>

      <section class="links">
        <h3>合并请求</h3>
        <p v-if="mergeRequests.length === 0" class="empty">还没有关联合并请求。</p>
        <ul v-else class="mr-list">
          <li v-for="mr in mergeRequests" :key="mr.iid">
            <a class="iid" :href="mr.url" target="_blank" rel="noreferrer">!{{ mr.iid }}</a>
            <span class="mr-title">{{ mr.title }}</span>
            <a class="state mr-state" :class="mrStateTone(mr.state)" :href="mr.url" target="_blank" rel="noreferrer">{{ mr.state }}</a>
          </li>
        </ul>
      </section>

      <section class="links">
        <h3>调试环境</h3>
        <p v-if="!debugEnvUrl" class="empty">还没有调试环境。</p>
        <ul v-else class="env-list">
          <li>
            <a :href="debugEnvUrl" target="_blank" rel="noreferrer">{{ debugEnvUrl }}</a>
          </li>
        </ul>
      </section>

      <section class="links">
        <h3>测试环境</h3>
        <p v-if="environments.length === 0" class="empty">还没有测试环境。</p>
        <ul v-else class="env-list">
          <li v-for="env in environments" :key="env.url">
            <span>{{ env.name }}</span>
            <a :href="env.url" target="_blank" rel="noreferrer">{{ env.url }}</a>
          </li>
        </ul>
      </section>

      <section>
        <h3>结论</h3>
        <p class="body">{{ issueView.conclusion }}</p>
      </section>

      <section>
        <h3>审阅</h3>
        <p class="body">{{ issueView.review }}</p>
      </section>

      <section>
        <h3>正文</h3>
        <p v-if="issueBodyState === 'loading'" class="empty">正在读取 GitLab 上的正文。</p>
        <p v-else-if="issueBodyState === 'login'" class="empty">登录后才能读取 GitLab 上的正文。</p>
        <p v-else-if="issueBodyState === 'error'" class="empty">GitLab 上的正文没有读到。</p>
        <p v-else-if="issueBodyState === 'empty'" class="empty">这张 issue 在 GitLab 上没有正文。</p>
        <div v-else class="issue-body" v-md="issueBody" />
      </section>

      <section class="comments">
        <h3>评论</h3>
        <p v-if="issueNotesState === 'loading'" class="empty">正在读取 GitLab 上的评论。</p>
        <p v-else-if="issueNotesState === 'login'" class="empty">登录后才能读取 GitLab 上的评论。</p>
        <p v-else-if="issueNotesState === 'error'" class="empty">GitLab 上的评论没有读到。</p>
        <p v-else-if="issueNotesState === 'empty'" class="empty">这张 issue 在 GitLab 上没有评论。</p>
        <ol v-else>
          <li v-for="note in leadingNotes" :key="note.id" class="comment">
            <div class="who">
              <span class="avatar">{{ note.author.slice(0, 1) || '·' }}</span>
              <strong>{{ note.author }}</strong>
              <time :datetime="note.createdAt">{{ note.time }}</time>
            </div>
            <div class="issue-body" v-md="note.body" />
          </li>
          <li v-if="hiddenNotes.length > 0" class="fold-row">
            <button type="button" class="fold" @click="notesExpanded = !notesExpanded">
              {{ notesExpanded ? `收起中间 ${hiddenNotes.length} 条` : `展开中间 ${hiddenNotes.length} 条` }}
            </button>
          </li>
          <template v-if="notesExpanded">
            <li v-for="note in hiddenNotes" :key="note.id" class="comment">
              <div class="who">
                <span class="avatar">{{ note.author.slice(0, 1) || '·' }}</span>
                <strong>{{ note.author }}</strong>
                <time :datetime="note.createdAt">{{ note.time }}</time>
              </div>
              <div class="issue-body" v-md="note.body" />
            </li>
          </template>
          <li v-for="note in trailingNotes" :key="note.id" class="comment">
            <div class="who">
              <span class="avatar">{{ note.author.slice(0, 1) || '·' }}</span>
              <strong>{{ note.author }}</strong>
              <time :datetime="note.createdAt">{{ note.time }}</time>
            </div>
            <div class="issue-body" v-md="note.body" />
          </li>
        </ol>
      </section>
      </template>
    </div>

    <div v-else-if="pane === 'goal'" class="goal-pane">
      <p class="goal-kicker">目标模式</p>
      <h3 class="goal-title">委托 Agent 开发</h3>
      <p class="goal-lead">写下这张 issue 要做到的结果。留空，就做到测试通过。manager 按 issue 和 MR 的实际状态调度已配置的 Agent，做完后交给你确认。</p>
      <template v-if="!goalText">
        <label class="goal-field">
          <span>目标</span>
          <textarea v-model="goalDraft" rows="5" placeholder="做到测试通过" />
        </label>
        <p v-if="goalError" class="goal-error">{{ goalError }}</p>
        <button type="button" class="goal-start" :disabled="goalBusy" @click="commitGoal">委托开发</button>
      </template>
      <template v-else>
        <div class="goal-card">
          <h3>目标</h3>
          <p>{{ goalText }}</p>
        </div>
        <ol class="goal-phases" aria-label="目标进度">
          <li :class="{ done: goalPhase === 'turn' || goalPhase === 'confirm' }"><span>1</span>初始化</li>
          <li :class="{ on: goalPhase === 'turn', done: goalPhase === 'confirm' }"><span>2</span>轮转</li>
          <li :class="{ on: goalPhase === 'confirm' }"><span>3</span>待确认</li>
        </ol>
        <p class="goal-status">{{ goalNote }}</p>
        <p v-if="goalError" class="goal-error">{{ goalError }}</p>
        <button type="button" class="goal-stop" @click="clearGoal">结束委托</button>
      </template>
    </div>

    <div v-else class="session-pane" :class="{ full: sessionFull }">
      <div class="session-bar">
      <p v-if="sessionState === 'loading'" class="empty">正在读取会话。</p>
      <p v-else-if="sessionState === 'error'" class="empty">会话没有读到。</p>
      <nav v-else class="agent-switch" aria-label="Agent">
        <button type="button" :class="{ on: focusAgent === 'group' }" @click="selectAgent('group')">群聊</button>
        <button
          v-for="seat in orderedSeats"
          :key="seat.name"
          type="button"
          :class="{ on: focusAgent === seat.name }"
          @click="selectAgent(seat.name)"
        >
          <span>{{ seat.name }}</span>
          <em v-if="seat.tag">{{ seat.tag }}</em>
        </button>
      </nav>
      <button type="button" class="session-full" @click="sessionFull = !sessionFull">
        {{ sessionFull ? '退出全屏' : '全屏' }}
      </button>
      </div>
      <template v-if="sessionState === 'ready'">
      <p v-if="seats.length === 0" class="empty">这个项目还没有 Agent。</p>
      <div v-else-if="focusAgent !== 'group' && !currentSeat?.assigned" class="session-mask">
        <p>{{ currentSeat?.name }} 还没有自己的会话。</p>
        <p v-if="createError" class="create-error">{{ createError }}</p>
        <button type="button" :disabled="creating" @click="createSession">
          {{ creating ? '正在创建' : '创建会话' }}
        </button>
      </div>
      <div v-else-if="focusAgent !== 'group' && currentSeat && !currentSeat.alive" class="session-alert">
        <div class="session-copy">
          <p>绑定的 Worker 不存活，会话已中断。</p>
          <p class="hint">请联系管理员处理。</p>
        </div>
      </div>
      <div v-else class="session-live" :class="{ split: focusAgent !== 'group' }">
        <aside v-if="focusAgent !== 'group'" class="session-list" aria-label="会话">
          <div class="session-list-head">
          <p class="session-list-k">会话</p>
          <button v-if="canOpenWork" type="button" class="session-new" :disabled="openingSession" @click="startWorkSession">
            {{ openingSession ? '正在新开' : '新会话' }}
          </button>
        </div>
          <p v-if="workSessions.length === 0" class="empty">还没有会话。</p>
          <button
            v-for="session in workSessions"
            :key="session.id"
            type="button"
            :class="{ on: session.id === selectedSessionId }"
            @click="selectedSessionId = session.id"
          >
            <span class="session-title">{{ session.title }}</span>
            <span class="session-meta">
              <em :class="session.state">{{ sessionStateLabel(session.state) }}</em>
              <time :datetime="messageStamp(session.openedAt)">{{ messageClock(session.openedAt) }}</time>
            </span>
          </button>
          <p v-if="canOpenWork" class="session-policy">发送仍写进当前这条。上一轮没做完就继续。点「新会话」才另开一条空线程。</p>
        </aside>
        <div class="session-main">
        <p v-if="threadState === 'loading'" class="empty">正在读取对话。</p>
        <p v-else-if="threadState === 'error'" class="empty">对话没有读到。</p>
        <VirtualThread
          v-else
          ref="threadEl"
          class="thread"
          :items="visibleMessages"
          :item-key="messageKey"
          :pinned="stickToBottom"
          @scroll="onThreadScroll"
        >
          <template #before>
          <li v-if="hasMore" class="older">
            <button type="button" class="fold" :disabled="loadingOlder" @click="loadOlder">
              {{ loadingOlder ? '正在读取更早的消息' : '更早的消息' }}
            </button>
          </li>
          </template>
          <template #default="{ item: message, index }">
          <li v-if="sessionShift(index)" class="session-break">
            <span>{{ message.agentName }} 换到 {{ sessionTitle(message) }}</span>
          </li>
          <li v-if="showTimeNode(index)" class="time-node">
            <time :datetime="messageStamp(message.createdAt)">{{ messageClock(message.createdAt) }}</time>
          </li>
          <li :class="place(message)">
            <div class="bubble">
              <div class="speaker" :class="{ bare: !showIdentity(message) && !showSessionTag(message) }">
                <template v-if="showIdentity(message)">
                  <span class="avatar">{{ identity(message).mark }}</span>
                  <strong>{{ identity(message).name }}</strong>
                  <em v-if="identity(message).tag">{{ identity(message).tag }}</em>
                  <span v-if="identity(message).toward" class="toward">发给 {{ identity(message).toward }}</span>
                </template>
                <span v-if="showSessionTag(message)" class="session-tag">{{ sessionTitle(message) }}</span>
                <time class="when" :datetime="messageStamp(message.createdAt)">{{ messageClock(message.createdAt) }}</time>
              </div>
              <template v-for="(part, partIndex) in message.parts" :key="`${message.agentId}-${message.seq}-${partIndex}`">
                <details v-if="part.kind === 'thinking'" class="thinking" @toggle="onPartToggle(message, partIndex, $event)">
                  <summary>思考</summary>
                  <p v-if="partOpen(message, partIndex)">{{ part.text }}</p>
                </details>
                <details v-else-if="part.kind === 'tool'" class="tool" @toggle="onPartToggle(message, partIndex, $event)">
                  <summary>
                    <span>{{ part.name || '工具' }}</span>
                    <em>{{ part.status === 'done' ? '完成' : '进行中' }}</em>
                  </summary>
                  <pre v-if="partOpen(message, partIndex) && part.arguments">{{ part.arguments }}</pre>
                  <pre v-if="partOpen(message, partIndex) && part.observation">{{ part.observation }}</pre>
                </details>
                <a
                  v-else-if="part.kind === 'file' && remotePath(part.path)"
                  class="file-shot"
                  :href="part.path"
                  target="_blank"
                  rel="noopener noreferrer"
                >
                  <img v-if="picture(part.name || part.path || '')" :src="part.path" :alt="part.name || '图片'" />
                  <span>{{ part.name || '附件' }}</span>
                </a>
                <button v-else-if="part.kind === 'file'" type="button" class="file-ref" @click="openAttachment(part.path, message.agentId)">
                  {{ part.name || part.path }}
                </button>
                <div v-else-if="part.text" class="issue-body" v-md="part.text" />
              </template>
              <p v-if="message.role === 'assistant' && message.status === 'running'" class="hint">正在回复</p>
              <p v-else-if="message.status === 'failed'" class="create-error">这轮没有完成。</p>
            </div>
          </li>
          </template>
          <template #after>
          <li v-if="visibleMessages.length === 0" class="thread-empty">
            <p class="empty">还没有消息。</p>
          </li>
          </template>
        </VirtualThread>
        <p v-if="focusAgent === 'group'" class="group-note">群聊按时间铺开。一个 Agent 有多条会话时，消息上会标出会话，换会话处单独隔开。发送要先选中 Agent，写进它当前这条。</p>
        <p v-else-if="readingHistory" class="history-note">
          这是较早的会话，只供回看。
          <button type="button" @click="openCurrentSession">回到当前会话</button>
        </p>
        <form v-else class="reply" @submit.prevent="send" @dragover.prevent @drop.prevent="onReplyDrop">
          <ul v-if="replyFiles.length" class="pending">
            <li v-for="file in replyFiles" :key="file.url">
              <img v-if="picture(file.name)" :src="file.url" :alt="file.name" />
              <span>{{ file.name }}</span>
              <button type="button" @click="removeReplyFile(file.url)">移除</button>
            </li>
          </ul>
          <textarea
            v-model="draft"
            rows="3"
            placeholder="发给这个 Agent，图片和文件可以直接粘贴"
            :disabled="sending || replying"
            @compositionstart="onDraftCompositionStart"
            @compositionend="onDraftCompositionEnd"
            @keydown="onDraftKeydown"
            @paste="onReplyPaste"
          />
          <p v-if="sendError" class="create-error">{{ sendError }}</p>
          <div class="reply-actions">
            <label class="attach">
              {{ replyUploading ? '正在上传' : '附件' }}
              <input type="file" multiple :disabled="sending || replying || replyUploading" @change="pickFiles($event, 'reply')" />
            </label>
            <button type="submit" class="send" :disabled="sending || replying || replyUploading || (!draft.trim() && !replyFiles.length)">
              {{ sending ? '正在发送' : '发送' }}
            </button>
          </div>
        </form>
        <section v-if="fileView" class="file-view" role="dialog" aria-label="附件">
          <header>
            <strong>{{ fileView.name }}</strong>
            <button type="button" @click="fileView = null">关闭</button>
          </header>
          <p v-if="fileError" class="create-error">{{ fileError }}</p>
          <p v-else-if="fileView.binary" class="empty">这个附件不能按文本打开。</p>
          <pre v-else>{{ fileView.text }}</pre>
        </section>
        </div>
      </div>
      </template>
    </div>
  </section>
</template>

<style scoped>
.detail {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-width: 0;
  min-height: 0;
  flex: 1;
  overflow: hidden;
  border: 1px solid var(--line);
  border-radius: 16px;
  background: var(--surface);
}

.detail-head,
.detail-body {
  padding-right: 22px;
  padding-left: 22px;
}

.detail-head {
  flex-shrink: 0;
  padding-top: 16px;
  border-bottom: 1px solid var(--line);
}

.detail-title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.detail-title button,
.detail-title .code {
  white-space: nowrap;
}

.detail-title .local-agent {
  margin-left: auto;
}

.more {
  position: relative;
}

.more-toggle,
.more-menu button {
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: 4px 10px;
  background: var(--surface);
  color: var(--ink);
  cursor: pointer;
}

.more-menu {
  position: absolute;
  top: calc(100% + 6px);
  right: 0;
  z-index: 8;
  display: grid;
  gap: 6px;
  min-width: 148px;
  padding: 8px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: var(--surface);
}

@media (max-width: 800px) {
  .more-menu {
    right: auto;
    left: 0;
  }
}

.back,
.fold,
.merged button,
.reply button {
  border: 0;
  background: transparent;
  cursor: pointer;
}

.back {
  padding: 0;
  color: var(--accent);
}

.code {
  color: var(--muted);
  font-variant-numeric: tabular-nums;
}

h2 {
  margin: 8px 0 10px;
  font-size: 22px;
  line-height: 1.35;
  font-weight: 650;
}

.panes {
  display: flex;
  gap: 18px;
  overflow-x: auto;
  scrollbar-width: none;
}

.panes::-webkit-scrollbar {
  display: none;
}

.panes button {
  flex: none;
  border: 0;
  border-bottom: 2px solid transparent;
  padding: 10px 0;
  background: transparent;
  color: var(--muted);
  cursor: pointer;
}

.panes button.on {
  color: var(--accent);
  border-bottom-color: var(--accent);
}

.detail-body {
  flex: 1;
  min-height: 0;
  overflow: auto;
  overflow-anchor: none;
  overscroll-behavior: contain;
  padding-top: 18px;
  padding-bottom: 28px;
  scrollbar-width: none;
}

.detail-body::-webkit-scrollbar {
  display: none;
}

.facts {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px 16px;
  margin: 0 0 20px;
}

.bounds {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px 20px;
}

.bounds p {
  margin: 0;
}

.mr-list,
.env-list {
  display: grid;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.mr-list li,
.env-list li {
  display: flex;
  align-items: baseline;
  gap: 10px;
  min-width: 0;
  padding: 10px 12px;
  border: 1px solid var(--line);
  border-radius: 12px;
}

.mr-list a.iid,
.env-list a {
  color: var(--accent);
}

a.mr-state {
  margin-bottom: 0;
  cursor: pointer;
}

.mr-title {
  flex: 1;
  min-width: 0;
}

.env-list a {
  min-width: 0;
  overflow-wrap: anywhere;
}

.empty {
  margin: 0;
  color: var(--muted);
}

.graph-note,
.contract-ends {
  margin: 0 0 12px;
  color: var(--muted);
  font-size: 13px;
}

.lane {
  display: flex;
  align-items: center;
  gap: 4px;
  min-width: 0;
  margin: 2px 0 4px;
  overflow-x: auto;
  scrollbar-width: none;
}

.lane::-webkit-scrollbar {
  display: none;
}

.lane-k {
  flex: none;
  color: var(--muted);
  font-size: 12px;
}

.chip,
.knot {
  border-radius: 999px;
  cursor: pointer;
  font-size: 12px;
  line-height: 1.3;
}

.chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex: none;
  padding: 3px 7px;
  border: 1px solid var(--line);
  background: transparent;
  color: inherit;
}

.chip-title {
  white-space: nowrap;
}

.chip-meta {
  flex: none;
  color: var(--muted);
}

.chip-meta.warn {
  color: var(--warn);
}

.chip.on {
  border-color: var(--accent);
  background: #f3faf7;
}

.chip.main {
  flex: none;
  background: var(--accent-soft);
  border-color: transparent;
}

.chip.main.on {
  border-color: var(--accent);
}

.chip-role {
  color: var(--accent);
  font-weight: 650;
}

.chip.locked {
  border-style: dashed;
}

.knot {
  flex: none;
  padding: 2px 6px;
  border: 0;
  background: #eeeae3;
  color: var(--muted);
}

.knot.要契约 {
  background: var(--accent-soft);
  color: var(--accent);
}

.knot.on {
  outline: 1px solid currentColor;
}

.issue-heading {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin: 0 0 8px;
  font-size: 16px;
}

.issue-creator {
  margin: 0 0 12px;
  color: var(--muted);
  font-size: 13px;
}

.contract-body {
  display: grid;
  gap: 12px;
  margin: 0;
}

.contract-body dd {
  margin: 2px 0 0;
}

dt,
.who time,
.comments h3 span,
.run-line {
  color: var(--muted);
}

dt,
.who time,
.comments h3 span {
  font-size: 12px;
}

dd,
.body,
.issue-body,
.comment p,
.merged p,
.bubble p {
  margin: 2px 0 0;
}

.issue-body {
  line-height: 1.6;
  overflow-wrap: anywhere;
}

.issue-body :deep(h1),
.issue-body :deep(h2),
.issue-body :deep(h3),
.issue-body :deep(h4) {
  margin: 16px 0 8px;
  line-height: 1.35;
  font-weight: 650;
}

.issue-body :deep(h1) {
  font-size: 20px;
}

.issue-body :deep(h2) {
  font-size: 17px;
}

.issue-body :deep(h3) {
  font-size: 15px;
}

.issue-body :deep(h4),
.issue-body :deep(h5),
.issue-body :deep(h6) {
  font-size: 14px;
}

.issue-body :deep(p),
.issue-body :deep(ul),
.issue-body :deep(ol),
.issue-body :deep(pre),
.issue-body :deep(blockquote),
.issue-body :deep(table) {
  margin: 8px 0;
}

.issue-body :deep(ul),
.issue-body :deep(ol) {
  padding-left: 1.3em;
}

.issue-body :deep(li + li) {
  margin-top: 4px;
}

.issue-body :deep(a) {
  color: var(--accent);
  text-decoration: underline;
  text-underline-offset: 2px;
}

.issue-body :deep(code) {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 0.92em;
  padding: 0 4px;
  border-radius: 4px;
  background: #f6f3ec;
}

.issue-body :deep(pre) {
  max-width: 100%;
  min-width: 0;
  overflow: auto;
  padding: 12px 14px;
  border-radius: 12px;
  background: #f6f3ec;
}

.issue-body :deep(pre code) {
  padding: 0;
  background: none;
}

.issue-body :deep(blockquote) {
  margin-left: 0;
  padding-left: 12px;
  border-left: 3px solid var(--line);
  color: var(--muted);
}

.issue-body :deep(table) {
  width: 100%;
  max-width: 100%;
  border-collapse: collapse;
  table-layout: fixed;
  font-size: 13px;
}

.issue-body :deep(th),
.issue-body :deep(td) {
  padding: 6px 8px;
  border: 1px solid var(--line);
  text-align: left;
  vertical-align: top;
  overflow-wrap: anywhere;
}

.issue-body :deep(img) {
  max-width: 100%;
  height: auto;
}

.issue-body :deep(hr) {
  margin: 16px 0;
  border: 0;
  border-top: 1px solid var(--line);
}

.issue-body :deep(input[type='checkbox']) {
  margin-right: 6px;
}

section + section {
  margin-top: 20px;
}

h3 {
  margin: 0 0 8px;
  font-size: 13px;
  font-weight: 650;
}

.artifacts {
  margin: 0;
  padding-left: 18px;
}

.comments ol,
.thread {
  display: grid;
  gap: 12px;
  min-width: 0;
  max-width: 100%;
  margin: 0;
  padding: 0;
  list-style: none;
}

.thread > li {
  min-width: 0;
  max-width: 100%;
}

.comment,
.merged {
  content-visibility: auto;
  contain-intrinsic-size: auto 96px;
  min-width: 0;
  max-width: 100%;
  padding: 12px 14px;
  border-radius: 14px;
  background: #f6f3ec;
}

.comment .issue-body {
  margin-top: 8px;
}

.who {
  display: flex;
  align-items: center;
  gap: 8px;
}

.avatar {
  display: grid;
  place-items: center;
  width: 22px;
  height: 22px;
  border-radius: 50%;
  background: var(--accent-soft);
  color: var(--accent);
  font-size: 12px;
}

.merged {
  border: 1px dashed var(--line);
  background: #fbf9f4;
}

.merged p {
  margin: 0;
  font-weight: 650;
}

.merged ul {
  display: grid;
  gap: 6px;
  margin: 8px 0 0;
  padding: 0;
  list-style: none;
}

.merged li {
  color: var(--muted);
  font-size: 13px;
  line-height: 1.45;
}

.merged li span {
  margin-right: 6px;
  color: var(--ink);
  font-weight: 650;
}

.merged button,
.fold {
  margin-top: 8px;
  padding: 0;
  color: var(--accent);
}

.fold-row {
  display: flex;
  justify-content: center;
}

.fold-row .fold {
  margin: 0;
  font-size: 13px;
}

.session-bar {
  display: flex;
  flex: none;
  align-items: center;
  gap: 8px;
  min-width: 0;
  margin: 0 0 16px;
}

.session-bar > .empty {
  flex: 1;
  margin: 0;
}

.agent-switch {
  display: flex;
  flex: 1;
  align-items: center;
  gap: 6px;
  min-width: 0;
  margin: 0;
  overflow-x: auto;
  scrollbar-width: none;
}

.agent-switch::-webkit-scrollbar {
  display: none;
}

.agent-switch button {
  display: inline-flex;
  flex: none;
  align-items: center;
  gap: 6px;
  height: 32px;
  padding: 0 10px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--paper);
  color: var(--ink);
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}

.agent-switch button.on {
  border-color: var(--accent);
  background: var(--accent-soft);
  color: var(--accent);
}

.agent-switch em {
  color: var(--muted);
  font-style: normal;
  font-size: 12px;
}

.agent-switch button.on em {
  color: var(--accent);
}

.session-full {
  flex: none;
  height: 32px;
  padding: 0 12px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--paper);
  color: var(--ink);
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}

.session-pane.full {
  position: fixed;
  inset: 12px;
  z-index: 40;
  overflow: visible;
  border: 1px solid var(--line);
  border-radius: 16px;
  background: var(--surface);
  box-shadow: 0 18px 50px rgba(40, 32, 20, 0.18);
}

.session-pane.full::before {
  content: '';
  position: fixed;
  inset: -12px;
  z-index: -1;
  background: rgba(28, 25, 20, 0.32);
}

.speaker {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0 0 8px;
  color: var(--ink);
  font-size: 13px;
}

.speaker strong {
  font-weight: 650;
}

.speaker em,
.speaker .toward {
  font-style: normal;
  font-size: 12px;
}

.speaker em {
  border-radius: 999px;
  padding: 1px 7px;
  background: white;
  color: var(--accent);
  font-weight: 650;
}

.speaker .toward,
.speaker .when {
  color: var(--muted);
}

.speaker .when {
  margin-left: auto;
  font-variant-numeric: tabular-nums;
  font-weight: 500;
}

.speaker.bare {
  margin-bottom: 4px;
}

.time-node {
  display: flex;
  justify-content: center;
}

.time-node time {
  border-radius: 999px;
  padding: 2px 10px;
  background: #f3efe6;
  color: var(--muted);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.thread li.user .speaker {
  justify-content: flex-end;
}

.thread li.user .speaker .when {
  margin-left: 8px;
}

.group-note {
  margin: 0 0 6px;
  color: var(--muted);
  font-size: 12px;
}

.group-note {
  margin: 0 0 16px;
}

.session-pane > .empty {
  margin: 0;
  padding: 4px 0 0;
}

.thread-empty {
  display: block;
  margin: 0;
  padding: 0;
  text-align: left;
}

.session-pane {
  position: relative;
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  padding: 16px 22px 0;
}

.session-mask,
.session-alert {
  display: grid;
  flex: 1;
  place-items: center;
  align-content: center;
  gap: 16px;
  padding: 32px 0;
  text-align: center;
}

.session-mask {
  background: color-mix(in srgb, var(--surface) 88%, #1a1f1c);
}

.session-copy {
  display: grid;
  gap: 6px;
  justify-items: center;
}

.session-mask > p,
.session-copy p,
.create-error {
  margin: 0;
  max-width: 28em;
  line-height: 1.5;
}

.session-alert .session-copy > p:first-child {
  color: var(--danger, #9a3412);
  font-weight: 650;
}

.hint {
  color: var(--muted);
}

.create-error {
  color: var(--danger, #9a3412);
  font-weight: 650;
}

.session-mask button:disabled {
  opacity: 0.6;
  cursor: default;
}

.session-mask button {
  border: 0;
  border-radius: 999px;
  padding: 8px 16px;
  background: var(--accent);
  color: white;
  font: inherit;
  font-weight: 650;
  cursor: pointer;
}

.session-live {
  position: relative;
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

.session-live.split {
  flex-direction: row;
  gap: 14px;
}

.session-list {
  display: flex;
  flex: none;
  flex-direction: column;
  gap: 8px;
  width: 188px;
  min-height: 0;
  overflow: auto;
  padding-bottom: 12px;
}

.session-list-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.session-list-k {
  margin: 0;
  color: var(--muted);
  font-size: 12px;
  font-weight: 650;
}

.session-new {
  padding: 2px 8px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--paper);
  color: var(--ink);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}

.session-new:disabled {
  cursor: default;
  opacity: 0.6;
}

.session-list > button {
  display: grid;
  gap: 4px;
  width: 100%;
  padding: 8px 10px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: var(--paper);
  color: var(--ink);
  font: inherit;
  text-align: left;
  cursor: pointer;
}

.session-list > button.on {
  border-color: var(--accent);
  background: var(--accent-soft);
}

.session-title {
  overflow: hidden;
  font-size: 13px;
  font-weight: 650;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.session-meta {
  display: flex;
  align-items: center;
  gap: 6px;
  color: var(--muted);
  font-size: 12px;
}

.session-meta em {
  font-style: normal;
  font-weight: 650;
}

.session-meta em.running {
  color: var(--accent);
}

.session-meta em.interrupted {
  color: var(--danger, #9a3412);
}

.session-meta time {
  font-variant-numeric: tabular-nums;
}

.session-policy,
.history-note {
  margin: 4px 0 0;
  color: var(--muted);
  font-size: 12px;
  line-height: 1.45;
}

.history-note {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0 0 12px;
}

.history-note button {
  flex: none;
  border: 1px solid var(--line);
  border-radius: 999px;
  padding: 4px 10px;
  background: var(--paper);
  color: var(--ink);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}

.session-main {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
}

.session-break {
  display: flex;
  justify-content: center;
}

.session-break span {
  border-radius: 999px;
  padding: 2px 10px;
  background: var(--accent-soft);
  color: var(--accent);
  font-size: 12px;
}

.speaker .session-tag {
  color: var(--muted);
  font-size: 12px;
}

.session-main > .thread {
  display: block;
  flex: 1;
  min-height: 0;
  overflow: auto;
  align-content: start;
  padding: 0 0 12px;
}

.thread li.user {
  display: flex;
  justify-content: flex-end;
}

.thread li.user .bubble {
  background: var(--accent-soft);
}

.older {
  display: flex;
  justify-content: center;
}

.thinking,
.tool {
  margin-top: 8px;
  min-width: 0;
}

.thinking summary,
.tool summary {
  cursor: pointer;
  color: var(--muted);
  font-size: 12px;
  font-weight: 650;
}

.tool summary {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.tool summary::-webkit-details-marker {
  display: none;
}

.tool summary::before {
  content: '';
  flex: none;
  align-self: center;
  width: 0;
  height: 0;
  border-top: 4px solid transparent;
  border-bottom: 4px solid transparent;
  border-left: 5px solid var(--muted);
}

.tool[open] summary::before {
  border-top: 5px solid var(--muted);
  border-right: 4px solid transparent;
  border-bottom: 0;
  border-left: 4px solid transparent;
}

.tool summary span {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tool summary em {
  flex: none;
  font-style: normal;
  font-weight: 500;
}

.thinking p,
.tool pre {
  max-width: 100%;
  max-height: 180px;
  overflow: auto;
  margin: 6px 0 0;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  color: var(--muted);
  font-size: 12px;
  line-height: 1.45;
}

.file-ref {
  display: inline-flex;
  margin-top: 8px;
  border: 1px solid var(--line);
  border-radius: 999px;
  padding: 4px 10px;
  background: white;
  color: var(--accent);
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}

.file-shot {
  display: grid;
  gap: 6px;
  width: fit-content;
  max-width: 240px;
  margin-top: 8px;
  color: var(--accent);
  font-size: 13px;
  text-decoration: none;
}

.file-shot img {
  width: 160px;
  max-height: 160px;
  object-fit: cover;
  border: 1px solid var(--line);
  border-radius: 10px;
}

.file-view {
  position: absolute;
  inset: 0;
  z-index: 2;
  display: flex;
  flex-direction: column;
  background: var(--surface);
}

.file-view header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 22px;
  border-bottom: 1px solid var(--line);
}

.file-view header button,
.file-view header strong {
  font: inherit;
}

.file-view header button {
  border: 0;
  background: transparent;
  color: var(--accent);
  cursor: pointer;
}

.file-view pre {
  flex: 1;
  min-height: 0;
  overflow: auto;
  margin: 0;
  padding: 16px 22px 28px;
  white-space: pre-wrap;
  line-height: 1.5;
}

.file-view .create-error,
.file-view .empty {
  padding: 16px 22px;
}

.run-line {
  margin: 0 0 14px;
  font-size: 13px;
}

.thread li.human {
  display: flex;
  justify-content: flex-end;
}

.bubble {
  box-sizing: border-box;
  width: fit-content;
  min-width: 0;
  max-width: min(720px, 100%);
  padding: 10px 12px;
  border-radius: 14px;
  background: #f6f3ec;
}

.thread li.assistant .bubble {
  width: min(720px, 100%);
}

.human .bubble {
  background: var(--accent-soft);
}

.bubble p {
  margin: 4px 0 0;
}

.reply {
  display: grid;
  flex-shrink: 0;
  gap: 8px;
  margin: 0 -22px;
  padding: 12px 22px 16px;
  border-top: 1px solid var(--line);
}

.reply label {
  color: var(--muted);
  font-size: 12px;
}

textarea {
  width: 100%;
  resize: vertical;
  padding: 10px 12px;
  border: 1px solid var(--line);
  border-radius: 12px;
  background: #fff;
  color: var(--ink);
}

.reply-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

.reply button.send {
  border-radius: 999px;
  padding: 8px 14px;
  background: var(--accent);
  color: white;
}

.reply button.send:disabled {
  opacity: 0.45;
  cursor: default;
}

.hitl-panel {
  flex-shrink: 0;
  margin: 0;
  padding: 12px 22px 12px;
  border-bottom: 1px solid var(--line);
  background: color-mix(in srgb, var(--accent) 8%, var(--surface));
  max-height: 42vh;
  overflow-y: auto;
}

.hitl-panel.folded {
  display: flex;
  align-items: center;
  gap: 10px;
  max-height: none;
  overflow: visible;
  padding: 10px 22px;
}

.hitl-panel.folded .hitl-kicker {
  margin: 0;
}

.hitl-bar {
  margin: 0;
  flex: 1;
  font-size: 13px;
}

.hitl-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}

.hitl-head .hitl-kicker {
  margin: 0 0 4px;
}

.hitl-head h3 {
  margin: 0;
}

.hitl-tools {
  display: flex;
  flex-shrink: 0;
  gap: 8px;
}

.hitl-toggle {
  flex-shrink: 0;
  border: 1px solid var(--line);
  border-radius: 999px;
  padding: 4px 12px;
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}

.hitl-kicker {
  margin: 0 0 4px;
  color: var(--accent);
  font-size: 12px;
  font-weight: 650;
}

.hitl-panel h3 {
  margin: 0 0 4px;
  font-size: 15px;
}

.hitl-lead,
.hitl-empty {
  margin: 0 0 6px;
  color: var(--muted, #5c6570);
  font-size: 12.5px;
}

.hitl-reason {
  max-height: 132px;
  overflow: auto;
  margin: 0 0 10px;
  padding: 8px 10px;
  border-radius: 10px;
  background: var(--surface);
  font-size: 13px;
}

.hitl-panel.full {
  position: fixed;
  inset: 12px;
  z-index: 40;
  display: flex;
  flex-direction: column;
  max-height: none;
  overflow: hidden;
  border: 1px solid var(--line);
  border-radius: 16px;
  box-shadow: 0 18px 50px rgba(40, 32, 20, 0.18);
}

.hitl-panel.full::before {
  content: '';
  position: fixed;
  inset: -12px;
  z-index: -1;
  background: rgba(28, 25, 20, 0.32);
}

.hitl-panel.full .hitl-head,
.hitl-panel.full .hitl-lead,
.hitl-panel.full .hitl-field,
.hitl-panel.full .hitl-actions,
.hitl-panel.full .hitl-empty {
  flex-shrink: 0;
}

.hitl-panel.full .hitl-reason {
  flex: 1;
  max-height: none;
  min-height: 0;
}

.hitl-field {
  display: grid;
  gap: 6px;
  margin-bottom: 10px;
}

.hitl-field span {
  font-size: 13px;
  font-weight: 650;
}

.hitl-field textarea {
  width: 100%;
  box-sizing: border-box;
  border: 1px solid var(--line);
  border-radius: 10px;
  padding: 8px 10px;
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  resize: vertical;
}

.hitl-actions {
  display: flex;
  gap: 8px;
}

.pending {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.pending li {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 10px;
  border-radius: 999px;
  background: var(--surface);
  font-size: 13px;
}

.pending img {
  width: 36px;
  height: 36px;
  object-fit: cover;
  border-radius: 8px;
}

.pending button {
  border: 0;
  padding: 0;
  background: transparent;
  color: var(--muted);
  cursor: pointer;
}

.attach {
  display: inline-flex;
  align-items: center;
  border: 1px solid var(--line);
  border-radius: 999px;
  padding: 8px 14px;
  background: transparent;
  color: var(--ink);
  font-size: 13px;
  cursor: pointer;
}

.attach input {
  display: none;
}

.hitl-go,
.hitl-stop {
  border-radius: 999px;
  padding: 8px 14px;
}

.hitl-go {
  background: var(--accent);
  color: white;
}

.hitl-stop {
  background: transparent;
  color: var(--ink);
  border: 1px solid var(--line);
}

.hitl-go:disabled,
.hitl-stop:disabled {
  opacity: 0.45;
  cursor: default;
}

.goal-pane {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 18px 22px 28px;
}

.goal-kicker {
  margin: 0 0 6px;
  color: var(--accent);
  font-size: 12px;
  font-weight: 650;
}

.goal-title {
  margin: 0 0 8px;
  font-size: 20px;
  line-height: 1.35;
}

.goal-lead {
  max-width: 40em;
  margin: 0 0 18px;
  color: var(--muted);
}

.goal-field {
  display: grid;
  gap: 8px;
  max-width: 40em;
}

.goal-field span {
  font-size: 13px;
  font-weight: 650;
}

.goal-field textarea {
  width: 100%;
  min-height: 120px;
  resize: vertical;
  padding: 10px 12px;
  border: 1px solid var(--line);
  border-radius: 12px;
  background: #fff;
  color: var(--ink);
  font: inherit;
}

.goal-start,
.goal-stop {
  margin-top: 14px;
  border-radius: 999px;
  padding: 8px 16px;
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}

.goal-start {
  border: 0;
  background: var(--accent);
  color: #fff;
  font-weight: 650;
}

.goal-card {
  max-width: 40em;
  padding: 14px 16px;
  border: 1px solid var(--line);
  border-radius: 12px;
  background: #fff;
}

.goal-card p {
  margin: 0;
  white-space: pre-wrap;
}

.goal-phases {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 16px 0 0;
  padding: 0;
  list-style: none;
}

.goal-phases li {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  height: 32px;
  padding: 0 12px 0 6px;
  border: 1px solid var(--line);
  border-radius: 999px;
  background: var(--paper);
  color: var(--muted);
  font-size: 13px;
}

.goal-phases li span {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  border-radius: 999px;
  background: #fff;
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.goal-phases li.done {
  color: var(--ink);
  background: #fff;
}

.goal-phases li.on {
  border-color: var(--accent);
  background: var(--accent-soft);
  color: var(--accent);
}

.goal-error {
  margin: 12px 0 0;
  color: #b42318;
}

.goal-status {
  margin: 12px 0 0;
  color: var(--muted);
  font-size: 13px;
}

.goal-stop {
  border: 1px solid var(--line);
  background: transparent;
  color: var(--ink);
}

.issue-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 16px;
}

.code-note {
  margin: 0;
  padding: 6px 14px;
  border: 1px solid #f3c2ba;
  border-radius: 999px;
  background: #fdece9;
  color: #8d3a32;
  font-size: 13px;
}

.spec-entry,
.code-entry,
.gitlab,
.local-agent {
  display: inline-flex;
  align-items: center;
  padding: 6px 14px;
  border-radius: 999px;
  font-size: 13px;
  font-weight: 650;
  text-decoration: none;
}

.spec-entry {
  background: var(--accent);
  color: #fff;
}

.code-entry {
  border: 1px solid var(--line);
  color: var(--accent);
}

.gitlab,
.local-agent {
  border: 1px solid var(--line);
  color: var(--accent);
  font: inherit;
  font-size: 13px;
  font-weight: 500;
  background: transparent;
  cursor: pointer;
}

.refresh-detail {
  border: 1px solid var(--line);
  color: var(--accent);
  font: inherit;
  font-size: 13px;
  font-weight: 500;
  background: transparent;
  cursor: pointer;
  padding: 6px 14px;
  border-radius: 999px;
}

.refresh-detail:disabled {
  opacity: 0.45;
  cursor: default;
}

.ship-task,
.release-resources,
.delete-task {
  border: 1px solid var(--danger-soft);
  color: var(--danger);
  font: inherit;
  font-size: 13px;
  font-weight: 500;
  background: var(--danger-soft);
  cursor: pointer;
  padding: 6px 14px;
  border-radius: 999px;
}

.ship-task {
  border-color: #b7e4c7;
  background: #e7f6ee;
  color: #0b7a45;
}

.ship-task:disabled,
.release-resources:disabled,
.delete-task:disabled {
  opacity: 0.45;
  cursor: default;
}

.delete-note {
  margin: 8px 0 0;
  color: var(--danger);
  font-size: 13px;
}

.next-panel {
  margin-bottom: 20px;
}

.release-on {
  margin-left: 8px;
  color: var(--muted);
  font-size: 13px;
}

.debug-env {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 8px;
  margin: 10px 0 0;
  font-size: 13px;
}

.debug-env a {
  color: var(--accent);
  overflow-wrap: anywhere;
}

.release-edit {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin-left: 8px;
  color: var(--muted);
  font-size: 13px;
}

.release-edit input {
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: 4px 6px;
  background: white;
  color: var(--ink);
  font: inherit;
}

.release-error {
  margin: 8px 0 0;
  color: var(--danger);
  font-size: 13px;
}

.state {
  display: inline-flex;
  margin-bottom: 8px;
  padding: 3px 8px;
  border-radius: 999px;
  font-size: 12px;
  background: var(--accent-soft);
  color: var(--accent);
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

@media (max-width: 800px) {
  .facts {
    grid-template-columns: 1fr 1fr;
  }

  .bounds {
    grid-template-columns: 1fr;
  }

  .mr-list li,
  .env-list li {
    flex-wrap: wrap;
  }
}
</style>
