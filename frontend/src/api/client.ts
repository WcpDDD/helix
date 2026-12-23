import type { TaskTransitionResult } from '@/data/taskTransition'
import type { Task, TaskStage, TaskStatus } from '@/data/tasks'

export interface Project {
  id: number
  name: string
  workspace: {
    host: string
    path: string
  }
}

export interface Health {
  status: string
  service: string
}

async function getJson<T>(path: string): Promise<T> {
  const response = await fetch(path)
  if (!response.ok) {
    throw new Error(`${path} returned ${response.status}`)
  }
  return response.json() as Promise<T>
}

export function fetchHealth(): Promise<Health> {
  return getJson<Health>('/api/health')
}

export function fetchProjects(): Promise<Project[]> {
  return getJson<Project[]>('/api/projects')
}

export function fetchCurrentProject(): Promise<Project> {
  return getJson<Project>('/api/projects/current')
}

export function fetchProjectAccess(): Promise<{ access: string }> {
  return getJson<{ access: string }>('/api/projects/current/access')
}

export interface HomeAgentFile {
  name: string
  url: string
}

export interface HomeAgentTool {
  id: string
  name: string
  arguments: string
  observation: string
  status: string
}

export interface HomeAgentMessage {
  id: string
  role: 'user' | 'assistant'
  status: string
  text: string
  reasoning: string
  tools: HomeAgentTool[]
  files: HomeAgentFile[]
  at: string
}

export interface HomeSessionItem {
  id: string
  title: string
  at: string
  current: boolean
}

export interface HomeAgent {
  workspace: string
  preparing: boolean
  sessionId: string
  userId: number
  username: string
  messages: HomeAgentMessage[]
  sessions: HomeSessionItem[]
}

export function fetchHomeAgent(sessionId?: string): Promise<HomeAgent> {
  const path = sessionId ? `/api/home/agent?session=${encodeURIComponent(sessionId)}` : '/api/home/agent'
  return getJson<HomeAgent>(path)
}

export async function resetHomeAgent(): Promise<HomeAgent> {
  const response = await fetch('/api/home/agent/session', { method: 'POST' })
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    const detail = body && typeof body.detail === 'string' ? body.detail : ''
    throw new Error(detail || '会话没有换。')
  }
  return response.json() as Promise<HomeAgent>
}

export async function sendHomeAgent(text: string, files: HomeAgentFile[]): Promise<HomeAgent> {
  const response = await fetch('/api/home/agent', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ text, files }),
  })
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    const detail = body && typeof body.detail === 'string' ? body.detail : ''
    throw new Error(detail || '没有发出去。')
  }
  return response.json() as Promise<HomeAgent>
}

export async function uploadHomeFile(file: File): Promise<HomeAgentFile> {
  const body = new FormData()
  body.append('file', file)
  const response = await fetch('/api/home/agent/files', { method: 'POST', body })
  if (!response.ok) {
    const payload = await response.json().catch(() => null)
    const detail = payload && typeof payload.detail === 'string' ? payload.detail : ''
    throw new Error(detail || '附件没有传上去。')
  }
  return response.json() as Promise<HomeAgentFile>
}

export interface WorkCommit {
  sha: string
  subject: string
  author: string
  at: string
}

export interface WorkSnapshot {
  branch: string
  directory: string
  push: string
  pushError: string
  commits: WorkCommit[]
  ahead: number
  behind: number
  dirty: boolean
}

export async function fetchProjectWork(): Promise<WorkSnapshot> {
  return workRequest('/api/projects/current/work', 'GET')
}

export function pullProjectWork(): Promise<WorkSnapshot> {
  return workRequest('/api/projects/current/work/pull', 'POST')
}

export function pushProjectWork(): Promise<WorkSnapshot> {
  return workRequest('/api/projects/current/work/push', 'POST')
}

async function workRequest(path: string, method: string): Promise<WorkSnapshot> {
  const response = await fetch(path, { method })
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    const detail = body && typeof body.detail === 'string' ? body.detail : ''
    throw new Error(detail || '工作目录没有准备好。')
  }
  return response.json() as Promise<WorkSnapshot>
}

export async function selectProject(id: number): Promise<Project> {
  const response = await fetch('/api/projects/current', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ id }),
  })
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    const detail = body && typeof body.detail === 'string' ? body.detail : ''
    throw new Error(detail || '项目没有切换。')
  }
  return response.json() as Promise<Project>
}

export async function createProject(name: string, path: string): Promise<Project> {
  const response = await fetch('/api/projects', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ name, path }),
  })
  if (response.status === 409) {
    throw new Error('这个工程已经挂在别的项目上。')
  }
  if (response.status === 404) {
    throw new Error('GitLab 上没有这个工程。')
  }
  if (response.status === 401) {
    throw new Error('需要重新登录。')
  }
  if (!response.ok) {
    throw new Error('项目没有建起来。')
  }
  return response.json() as Promise<Project>
}

export interface GitlabProject {
  path: string
  name: string
  webUrl: string
}

export async function fetchGitlabProjects(query: string): Promise<GitlabProject[]> {
  const search = query.trim()
  const path = search ? `/api/gitlab/projects?q=${encodeURIComponent(search)}` : '/api/gitlab/projects'
  const response = await fetch(path)
  if (response.status === 401) {
    throw new Error('需要重新登录。')
  }
  if (!response.ok) {
    throw new Error('GitLab 仓库没有读到。')
  }
  return response.json() as Promise<GitlabProject[]>
}

export async function saveProject(id: number, name: string, path: string): Promise<Project> {
  const response = await fetch(`/api/projects/${id}`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ name, path }),
  })
  if (response.status === 409) {
    throw new Error('这块看板已经有 issue，工程先留在现在这个。')
  }
  if (response.status === 404) {
    throw new Error('GitLab 上没有这个工程。')
  }
  if (response.status === 401) {
    throw new Error('需要重新登录。')
  }
  if (!response.ok) {
    throw new Error('工程没有保存。')
  }
  return response.json() as Promise<Project>
}

export async function uploadTaskFile(file: File): Promise<{ name: string; markdown: string }> {
  const body = new FormData()
  body.append('file', file)
  const response = await fetch('/api/tasks/uploads', { method: 'POST', body })
  if (response.status === 401) {
    throw new Error('需要重新登录。')
  }
  if (!response.ok) {
    const payload = await response.json().catch(() => null)
    const detail = payload && typeof payload.detail === 'string' ? payload.detail : ''
    throw new Error(detail || (response.status === 413 ? '附件太大。' : '附件没有传上去。'))
  }
  return response.json() as Promise<{ name: string; markdown: string }>
}

export async function createTask(body: {
  title: string
  kind: string
  fields: Record<string, string>
  attachments: string[]
  delegate: boolean
}): Promise<{ code: string; url: string }> {
  const response = await fetch('/api/tasks', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  })
  if (response.status === 401) {
    throw new Error('需要重新登录。')
  }
  if (!response.ok) {
    const payload = await response.json().catch(() => null)
    const detail = payload && typeof payload.detail === 'string' ? payload.detail : ''
    throw new Error(detail || '任务没有建起来。')
  }
  return response.json() as Promise<{ code: string; url: string }>
}

export async function fetchTasks(): Promise<Task[]> {
  const response = await fetch('/api/tasks')
  if (response.status === 401) {
    throw new Error('需要重新登录。')
  }
  if (!response.ok) {
    throw new Error(`/api/tasks returned ${response.status}`)
  }
  return response.json() as Promise<Task[]>
}

export interface SkillEntry {
  name: string
  path: string
  files: string[]
}

export interface SkillFile {
  path: string
  markdown: string
}

export function fetchSkills(): Promise<SkillEntry[]> {
  return fetchIssueJson<SkillEntry[]>('/api/skills')
}

export function fetchSkillFile(path: string): Promise<SkillFile> {
  return fetchIssueJson<SkillFile>(`/api/skills/file?path=${encodeURIComponent(path)}`)
}

export interface AgentRecord {
  name: string
  body: string
  skills: string[]
  tag: string | null
  scope: 'global' | 'task'
  access: string[]
}

export interface AgentDraft {
  name: string
  body: string
  skills: string[]
  tag: string | null
  scope: 'global' | 'task'
  access: string[]
}

export function fetchAgents(): Promise<AgentRecord[]> {
  return fetchIssueJson<AgentRecord[]>('/api/agents')
}

export interface WorkerWorkspace {
  issue: number
  name: string
}

export interface WorkerRecord {
  id: string
  name: string
  alive: boolean
  lastHeartbeat: string
  workspaces?: WorkerWorkspace[]
}

export function fetchWorkers(): Promise<WorkerRecord[]> {
  return getJson<WorkerRecord[]>('/api/workers')
}

export interface ObserveRun {
  place: 'worker' | 'server'
  workerId: string
  workerName: string
  issue: number
  agent: string
  sessionId: string
  username: string
  title: string
  activity: string
  at: string
}

export interface ObserveTool {
  name: string
  status: string
  arguments: string
  observation: string
}

export interface ObserveTurn {
  role: string
  status: string
  text: string
  reasoning: string
  at: string
  tools: ObserveTool[]
}

export interface ObserveDetail {
  place: 'worker' | 'server'
  workerName: string
  issue: number
  agent: string
  username: string
  title: string
  activity: string
  note: string
  turns: ObserveTurn[]
}

async function observeError(response: Response, fallback: string): Promise<never> {
  const body = await response.json().catch(() => null)
  const message = body && typeof body.detail === 'string' && body.detail ? body.detail : fallback
  throw new Error(message)
}

export async function fetchObserveRuns(): Promise<ObserveRun[]> {
  const response = await fetch('/api/observe/runs')
  if (!response.ok) await observeError(response, '运行情况没有读到。')
  return response.json() as Promise<ObserveRun[]>
}

export interface DocsMcp {
  path: string
  token: string
  configured: boolean
  protocol: string
  tool: string
  instructions: string
  featureFields: string[]
  bugFields: string[]
  example: string
}

export interface ApiDocs {
  mcp: DocsMcp
  openapi: unknown
}

export async function fetchDocs(): Promise<ApiDocs> {
  const response = await fetch('/api/docs')
  if (!response.ok) await observeError(response, '接口文档没有读到。')
  return response.json() as Promise<ApiDocs>
}

export async function downloadSkill(): Promise<void> {
  const response = await fetch('/api/docs/skill.zip')
  if (!response.ok) await observeError(response, 'Skill 没有下载到。')
  const blob = await response.blob()
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = 'helix-openapi.zip'
  document.body.append(link)
  link.click()
  link.remove()
  URL.revokeObjectURL(url)
}

export async function stopObserveRun(run: ObserveRun): Promise<void> {
  const query = new URLSearchParams({
    place: run.place,
    worker: run.workerId,
    issue: String(run.issue),
    agent: run.agent,
    sessionId: run.sessionId,
  })
  const response = await fetch(`/api/observe/runs/stop?${query}`, { method: 'POST' })
  if (!response.ok) await observeError(response, '会话没有终止。')
}

export async function fetchObserveDetail(run: ObserveRun): Promise<ObserveDetail> {
  const query = new URLSearchParams({
    place: run.place,
    worker: run.workerId,
    issue: String(run.issue),
    agent: run.agent,
    sessionId: run.sessionId,
  })
  const response = await fetch(`/api/observe/runs/open?${query}`)
  if (!response.ok) await observeError(response, '这轮运行没有读到。')
  return response.json() as Promise<ObserveDetail>
}

export interface AgentSession {
  assigned: boolean
  alive: boolean
  workerId: string
  workerName: string
  message: string
  phase: string
  text: string
  failure: string
}

export function fetchAgentSession(number: string): Promise<AgentSession> {
  return getJson<AgentSession>(`/api/issues/${encodeURIComponent(number)}/agent-session`)
}

export interface IssueAgent {
  name: string
  tag: string
  assigned: boolean
  alive: boolean
  workerId: string
  workerName: string
}

export function fetchIssueAgents(number: string): Promise<IssueAgent[]> {
  return getJson<IssueAgent[]>(`/api/issues/${encodeURIComponent(number)}/agent-sessions`)
}

export async function createIssueAgentSession(number: string, name: string): Promise<IssueAgent> {
  const response = await fetch(`/api/issues/${encodeURIComponent(number)}/agents/${encodeURIComponent(name)}/session`, { method: 'POST' })
  if (!response.ok) {
    throw new Error(await failureDetail(response, '创建 Agent 会话失败。'))
  }
  return response.json() as Promise<IssueAgent>
}

export async function createAgentSession(number: string): Promise<AgentSession> {
  const response = await fetch(`/api/issues/${encodeURIComponent(number)}/agent-session`, { method: 'POST' })
  if (!response.ok) {
    throw new Error(await failureDetail(response, '创建 Agent 会话失败。'))
  }
  return response.json() as Promise<AgentSession>
}

export interface ConversationItem {
  seq: number
  role: 'user' | 'assistant'
  status: 'done' | 'running' | 'failed'
  createdAt: number
  preview: string
  sessionId?: string
}

export interface ConversationPart {
  kind: 'text' | 'thinking' | 'tool' | 'file'
  text?: string
  id?: string
  name?: string
  arguments?: string
  observation?: string
  status?: string
  path?: string
}

export interface ConversationMessage {
  seq: number
  role: 'user' | 'assistant'
  status: 'done' | 'running' | 'failed'
  createdAt: number
  parts: ConversationPart[]
  sessionId?: string
}

export interface ConversationPage {
  messages: ConversationItem[]
  hasMore: boolean
}

export interface ConversationFile {
  path: string
  name: string
  text: string
  binary: boolean
}

export function fetchConversations(number: string, before?: number): Promise<ConversationPage> {
  return fetchAgentConversations(number, '', before)
}

export interface WorkSessionRecord {
  id: string
  openedAt: number
  current: boolean
}

export function fetchWorkSessions(number: string, name: string): Promise<WorkSessionRecord[]> {
  return getJson<{ sessions: WorkSessionRecord[] }>(
    `/api/issues/${encodeURIComponent(number)}/agents/${encodeURIComponent(name)}/work-sessions`,
  ).then((body) => body.sessions ?? [])
}

export async function openWorkSession(number: string, name: string): Promise<WorkSessionRecord[]> {
  const response = await fetch(`/api/issues/${encodeURIComponent(number)}/agents/${encodeURIComponent(name)}/work-sessions`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: '{}',
  })
  if (!response.ok) {
    throw new Error(await failureDetail(response, '新会话没有打开。'))
  }
  const body = (await response.json()) as { sessions?: WorkSessionRecord[] }
  return body.sessions ?? []
}

export function fetchAgentConversations(number: string, name: string, before?: number): Promise<ConversationPage> {
  const query = before == null ? '' : `?before=${encodeURIComponent(String(before))}`
  const path = name ? `/api/issues/${encodeURIComponent(number)}/agents/${encodeURIComponent(name)}/conversations` : `/api/issues/${encodeURIComponent(number)}/conversations`
  return getJson<ConversationPage>(`${path}${query}`)
}

export function fetchConversation(number: string, seq: number): Promise<ConversationMessage> {
  return fetchAgentConversation(number, '', seq)
}

export function fetchAgentConversation(number: string, name: string, seq: number): Promise<ConversationMessage> {
  const path = name
    ? `/api/issues/${encodeURIComponent(number)}/agents/${encodeURIComponent(name)}/conversations/${seq}`
    : `/api/issues/${encodeURIComponent(number)}/conversations/${seq}`
  return getJson<ConversationMessage>(path)
}

export async function sendConversation(
  number: string,
  text: string,
  files: Array<string | { path: string; name: string }> = [],
): Promise<{
  user: ConversationMessage
  assistant: ConversationMessage
}> {
  return sendAgentConversation(number, '', text, files)
}

export async function sendAgentConversation(
  number: string,
  name: string,
  text: string,
  files: Array<string | { path: string; name: string }> = [],
): Promise<{
  user: ConversationMessage
  assistant: ConversationMessage
}> {
  const path = name
    ? `/api/issues/${encodeURIComponent(number)}/agents/${encodeURIComponent(name)}/messages`
    : `/api/issues/${encodeURIComponent(number)}/messages`
  const response = await fetch(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ text, files }),
  })
  if (!response.ok) {
    throw new Error(await failureDetail(response, '消息没有送出去。'))
  }
  return response.json()
}

export async function fetchConversationFile(number: string, path: string, name = ''): Promise<ConversationFile> {
  const base = name
    ? `/api/issues/${encodeURIComponent(number)}/agents/${encodeURIComponent(name)}/files`
    : `/api/issues/${encodeURIComponent(number)}/files`
  const response = await fetch(`${base}?path=${encodeURIComponent(path)}`)
  if (!response.ok) {
    throw new Error(await failureDetail(response, '附件没有打开。'))
  }
  return response.json() as Promise<ConversationFile>
}

async function failureDetail(response: Response, fallback: string): Promise<string> {
  const body = await response.json().catch(() => null)
  const detail = body && typeof body.detail === 'string' ? body.detail : ''
  return detail || fallback
}

export async function createAgent(draft: AgentDraft): Promise<AgentRecord> {
  return writeAgent('/api/agents', 'POST', draft)
}

export async function updateAgent(name: string, draft: AgentDraft): Promise<AgentRecord> {
  return writeAgent(`/api/agents/${encodeURIComponent(name)}`, 'PUT', draft)
}

export async function deleteAgent(name: string): Promise<void> {
  const response = await fetch(`/api/agents/${encodeURIComponent(name)}`, { method: 'DELETE' })
  if (response.status === 401) {
    const error = new Error('login')
    error.name = 'IssueReadAuthError'
    throw error
  }
  if (!response.ok) {
    throw new Error(`/api/agents/${name} returned ${response.status}`)
  }
}

async function writeAgent(path: string, method: string, draft: AgentDraft): Promise<AgentRecord> {
  const response = await fetch(path, {
    method,
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(draft),
  })
  if (response.status === 401) {
    const error = new Error('login')
    error.name = 'IssueReadAuthError'
    throw error
  }
  if (response.status === 409) {
    const body = await response.json().catch(() => null)
    const message = body && typeof body.message === 'string' ? body.message : ''
    throw new Error(message || '已经有同名 agent。')
  }
  if (response.status === 400) {
    throw new Error('名称、角色或 skill 引用没有通过。')
  }
  if (!response.ok) {
    throw new Error(`${path} returned ${response.status}`)
  }
  return response.json() as Promise<AgentRecord>
}

export interface TaskSpecFile {
  path: string
  markdown: string
}

export interface TaskSpecCheckout {
  branch: string
  commit: string
  files: TaskSpecFile[]
}

export async function fetchTaskSpec(code: string): Promise<TaskSpecCheckout> {
  return fetchIssueJson<TaskSpecCheckout>(`/api/tasks/${encodeURIComponent(code)}/spec`)
}

export interface MemberRoleAssignment {
  login: string
  roles: string[]
}

export interface MemberRolePage {
  labels: string[]
  members: MemberRoleAssignment[]
}

export interface MemberBoard {
  teams: { id: string; name: string }[]
  members: { login: string; name: string; teamIds: string[]; roles: string[]; access: string }[]
  labels: string[]
}

export function fetchMembers(): Promise<MemberBoard> {
  return getJson<MemberBoard>('/api/members')
}

export async function syncMembers(): Promise<MemberBoard> {
  const response = await fetch('/api/members/sync', { method: 'POST' })
  if (!response.ok) {
    throw new Error(`${response.status}`)
  }
  return response.json() as Promise<MemberBoard>
}

export function fetchMemberRoles(): Promise<MemberRolePage> {
  return getJson<MemberRolePage>('/api/members/roles')
}

export async function saveMemberRoles(login: string, name: string, roles: string[]): Promise<MemberRoleAssignment> {
  const response = await fetch(`/api/members/${encodeURIComponent(login)}/roles`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ name, roles }),
  })
  if (!response.ok) {
    throw new Error(`${response.status}`)
  }
  return response.json() as Promise<MemberRoleAssignment>
}

export async function createMemberLabel(name: string): Promise<string[]> {
  const response = await fetch('/api/members/labels', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ name }),
  })
  if (!response.ok) {
    throw new Error(`${response.status}`)
  }
  return response.json() as Promise<string[]>
}

export async function transitionTask(
  code: string,
  status: TaskStatus,
  stage: TaskStage,
  releaseOn?: string | null,
  owners?: string[],
): Promise<TaskTransitionResult> {
  const response = await fetch(`/api/tasks/${encodeURIComponent(code)}/status`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      status,
      stage,
      releaseOn: releaseOn || null,
      ...(owners && owners.length > 0 ? { owners } : {}),
    }),
  })
  const body = (await response.json().catch(() => null)) as {
    status?: TaskStatus | number
    stage?: TaskStage
    releaseOn?: string | null
    message?: string
  } | null
  if (response.status === 409 && body && typeof body.status === 'string' && typeof body.stage === 'string') {
    return { status: body.status, stage: body.stage, synced: false, releaseOn: body.releaseOn ?? null }
  }
  if (response.status !== 200 || !body || typeof body.status !== 'string' || typeof body.stage !== 'string') {
    throw new Error(body && typeof body.message === 'string' && body.message ? body.message : '主 issue 没有改成。')
  }
  return { status: body.status, stage: body.stage, synced: true, releaseOn: body.releaseOn ?? null }
}

export async function saveOwners(code: string, owners: string[]): Promise<string[]> {
  const response = await fetch(`/api/tasks/${encodeURIComponent(code)}/owners`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ owners }),
  })
  if (!response.ok) {
    throw new Error('负责人没有保存。')
  }
  const body = (await response.json()) as { owners?: string[] }
  return body.owners ?? []
}

export async function markTaskShipped(code: string): Promise<{ status: string; stage: string }> {
  const response = await fetch(`/api/tasks/${encodeURIComponent(code)}/ship`, { method: 'POST' })
  const body = (await response.json().catch(() => null)) as {
    status?: string
    stage?: string
    detail?: string
    message?: string
  } | null
  if (!response.ok || !body?.status || !body.stage) {
    const message = body?.detail || body?.message
    if (response.status === 403) throw new Error(message || '只有维护者可以标为已上线。')
    throw new Error(message || '没有标成已上线。')
  }
  return { status: body.status, stage: body.stage }
}

export async function releaseTaskResources(code: string): Promise<number[]> {
  const response = await fetch(`/api/tasks/${encodeURIComponent(code)}/resources/release`, { method: 'POST' })
  const body = (await response.json().catch(() => null)) as {
    released?: number[]
    detail?: string
    message?: string
  } | null
  if (!response.ok) {
    const message = body?.detail || body?.message
    if (response.status === 403) throw new Error(message || '只有维护者可以释放任务资源。')
    throw new Error(message || '任务资源没有释放。')
  }
  return body?.released ?? []
}

export async function deleteTask(code: string): Promise<void> {
  const response = await fetch(`/api/tasks/${encodeURIComponent(code)}`, { method: 'DELETE' })
  if (response.status === 204 || response.ok) return
  const body = (await response.json().catch(() => null)) as { detail?: string; message?: string } | null
  const message = body?.detail || body?.message
  if (response.status === 403) throw new Error(message || '只有这个项目的维护者可以删除任务。')
  throw new Error(message || '任务没有删掉。')
}

export async function scheduleRelease(code: string, releaseOn: string): Promise<string> {
  const response = await fetch(`/api/tasks/${encodeURIComponent(code)}/release`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ releaseOn }),
  })
  if (!response.ok) {
    if (response.status === 403) throw new Error('只有维护者可以改预计上线时间。')
    throw new Error('预计上线时间没有保存。')
  }
  const body = (await response.json()) as { releaseOn: string }
  return body.releaseOn
}

export async function fetchIssueBody(number: string): Promise<string> {
  const payload = await fetchIssueJson<{ body: string }>(`/api/issues/${encodeURIComponent(number)}/body`)
  return payload.body ?? ''
}

export interface IssueNote {
  id: number
  author: string
  createdAt: string
  body: string
}

export interface GoalStatus {
  phase: 'idle' | 'turn' | 'confirm'
  note: string
}

export function fetchGoal(number: string): Promise<GoalStatus> {
  return fetchIssueJson<GoalStatus>(`/api/issues/${encodeURIComponent(number)}/goal`)
}

export async function startGoal(number: string, text: string): Promise<GoalStatus> {
  const response = await fetch(`/api/issues/${encodeURIComponent(number)}/goal`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ text }),
  })
  return readGoal(response)
}

export async function stopGoal(number: string): Promise<void> {
  const response = await fetch(`/api/issues/${encodeURIComponent(number)}/goal`, { method: 'DELETE' })
  if (response.status === 204 || response.ok) return
  await readGoal(response)
}

export async function confirmHitl(
  number: string,
  text: string,
  files: { path: string; name: string }[] = [],
): Promise<GoalStatus> {
  const response = await fetch(`/api/issues/${encodeURIComponent(number)}/hitl`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ text, files }),
  })
  return readGoal(response)
}

export async function releaseHitl(number: string): Promise<GoalStatus> {
  const response = await fetch(`/api/issues/${encodeURIComponent(number)}/hitl`, { method: 'DELETE' })
  return readGoal(response)
}

async function readGoal(response: Response): Promise<GoalStatus> {
  if (response.status === 401) {
    const error = new Error('login')
    error.name = 'IssueReadAuthError'
    throw error
  }
  const body = await response.json().catch(() => null) as { phase?: GoalStatus['phase']; note?: string; detail?: string; message?: string } | null
  if (!response.ok) {
    const detail = body?.detail || body?.message || `${response.status}`
    throw new Error(detail)
  }
  return { phase: body?.phase ?? 'idle', note: body?.note ?? '' }
}

export async function fetchIssueNotes(number: string): Promise<IssueNote[]> {
  const payload = await fetchIssueJson<{ notes: IssueNote[] }>(
    `/api/issues/${encodeURIComponent(number)}/notes`,
  )
  return payload.notes ?? []
}

async function fetchIssueJson<T>(path: string): Promise<T> {
  const response = await fetch(path)
  if (response.status === 401) {
    const error = new Error('login')
    error.name = 'IssueReadAuthError'
    throw error
  }
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    const detail = body && typeof body.detail === 'string' && body.detail
      ? body.detail
      : body && typeof body.message === 'string'
        ? body.message
        : ''
    const error = new Error(detail || `${path} returned ${response.status}`)
    if (detail.includes('还在准备')) error.name = 'WorkspacePreparing'
    throw error
  }
  return response.json() as Promise<T>
}

export interface ScheduleFile {
  name: string
  bytes: number
  current: boolean
}

export interface ScheduleRecord {
  at?: string
  event?: string
  project?: string
  issue?: number
  opened?: number
  managed?: number
  status?: number
  phase?: string
  action?: string
  tag?: string
  note?: string
  skills?: string
  reason?: string
  text?: string
}

export async function fetchScheduleFiles(): Promise<ScheduleFile[]> {
  const response = await fetch('/api/schedule/logs')
  if (response.status === 401) {
    throw new Error('需要重新登录。')
  }
  if (!response.ok) {
    throw new Error('调度日志没有读到。')
  }
  return response.json() as Promise<ScheduleFile[]>
}

export async function fetchScheduleLog(name: string): Promise<{ name: string; bytes: number; records: ScheduleRecord[] }> {
  const response = await fetch(`/api/schedule/logs/${encodeURIComponent(name)}`)
  if (response.status === 401) {
    throw new Error('需要重新登录。')
  }
  if (!response.ok) {
    throw new Error('调度日志没有读到。')
  }
  return response.json() as Promise<{ name: string; bytes: number; records: ScheduleRecord[] }>
}

export interface DutyRecord {
  id: number
  name: string
  enabled: boolean
  kind: 'interval' | 'daily' | 'weekly'
  everyMinutes: number
  clock: string
  weekday: number | null
  nextRun: string
  gateAgent: string
  gatePrompt: string
  mode: 'prompt' | 'goal'
  executorAgent: string
  prompt: string
  goal: string
  managerPersona: string
  outputChannel: string
  outputTargets: string[]
  archiveScope: 'off' | 'buckets' | 'all'
  archiveBuckets: string[]
  archiveCursor: string
}

export interface DutyDraft {
  name: string
  enabled: boolean
  kind: 'interval' | 'daily' | 'weekly'
  everyMinutes: number
  clock: string
  weekday: number | null
  gateAgent: string
  gatePrompt: string
  mode: 'prompt' | 'goal'
  executorAgent: string
  prompt: string
  goal: string
  managerPersona: string
  outputChannel: string
  outputTargets: string[]
  archiveScope: 'off' | 'buckets' | 'all'
  archiveBuckets: string[]
}

export interface DutyRun {
  id: number
  status: string
  startedAt: string
  finishedAt: string
  gateMet: boolean
  gateReason: string
  gateNotes: string
  output: string
  error: string
  delivery: string
}

export interface ArchiveBucket {
  key: string
  kind: string
  name: string
  messages: number
  latestAt: string
}

export interface OutputTarget {
  id: string
  name: string
}

export interface OutputChannel {
  id: string
  label: string
  note: string
  targets: OutputTarget[]
}

async function dutyError(response: Response, fallback: string): Promise<never> {
  const body = await response.json().catch(() => null) as { message?: string } | null
  throw new Error(body?.message || fallback)
}

export function fetchArchiveBuckets(): Promise<ArchiveBucket[]> {
  return fetch('/api/archive/buckets').then(async (response) => {
    if (!response.ok) return dutyError(response, '时序桶没有读到。')
    return response.json() as Promise<ArchiveBucket[]>
  })
}

export function fetchOutputChannels(): Promise<OutputChannel[]> {
  return fetch('/api/output-channels').then(async (response) => {
    if (!response.ok) return dutyError(response, '输出渠道没有读到。')
    return response.json() as Promise<OutputChannel[]>
  })
}

export function fetchDuties(): Promise<DutyRecord[]> {
  return fetch('/api/duties').then(async (response) => {
    if (!response.ok) return dutyError(response, '定时任务没有读到。')
    return response.json() as Promise<DutyRecord[]>
  })
}

export function saveDuty(draft: DutyDraft, id?: number): Promise<DutyRecord> {
  return fetch(id == null ? '/api/duties' : `/api/duties/${id}`, {
    method: id == null ? 'POST' : 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(draft),
  }).then(async (response) => {
    if (!response.ok) return dutyError(response, '定时任务没有保存。')
    return response.json() as Promise<DutyRecord>
  })
}

export function deleteDuty(id: number): Promise<void> {
  return fetch(`/api/duties/${id}`, { method: 'DELETE' }).then(async (response) => {
    if (!response.ok) return dutyError(response, '定时任务没有删除。')
  })
}

export function fetchDutyRuns(id: number): Promise<DutyRun[]> {
  return fetch(`/api/duties/${id}/runs`).then(async (response) => {
    if (!response.ok) return dutyError(response, '运行记录没有读到。')
    return response.json() as Promise<DutyRun[]>
  })
}

export function runDuty(id: number): Promise<void> {
  return fetch(`/api/duties/${id}/run`, { method: 'POST' }).then(async (response) => {
    if (!response.ok) return dutyError(response, '这一轮没有启动。')
  })
}

export interface GitlabUser {
  id: number
  username: string
  name: string
  avatarUrl: string | null
}

export interface LdapAccount {
  uid: string
}

async function ldapError(response: Response, fallback: string): Promise<never> {
  const body = await response.json().catch(() => null)
  const detail = body && typeof body.detail === 'string' ? body.detail : ''
  throw new Error(detail || fallback)
}

export async function fetchLdapAccount(): Promise<LdapAccount> {
  const response = await fetch('/api/account/ldap')
  if (!response.ok) {
    return ldapError(response, 'LDAP 账号没有读到。')
  }
  return response.json() as Promise<LdapAccount>
}

export async function saveLdapAccount(uid: string, password: string): Promise<LdapAccount> {
  const response = await fetch('/api/account/ldap', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ uid, password }),
  })
  if (!response.ok) {
    return ldapError(response, 'LDAP 账号没有记下。')
  }
  return response.json() as Promise<LdapAccount>
}

export async function clearLdapAccount(): Promise<LdapAccount> {
  const response = await fetch('/api/account/ldap', { method: 'DELETE' })
  if (!response.ok) {
    return ldapError(response, 'LDAP 账号没有清除。')
  }
  return response.json() as Promise<LdapAccount>
}

export async function fetchSession(): Promise<GitlabUser | null> {
  const response = await fetch('/api/auth/me')
  if (response.status === 401) {
    return null
  }
  if (!response.ok) {
    throw new Error(`/api/auth/me returned ${response.status}`)
  }
  return response.json() as Promise<GitlabUser>
}

export async function logoutSession(): Promise<void> {
  const response = await fetch('/api/auth/logout', { method: 'POST' })
  if (!response.ok && response.status !== 204) {
    throw new Error(`/api/auth/logout returned ${response.status}`)
  }
}
