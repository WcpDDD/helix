<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { RouterLink, RouterView, useRoute, useRouter } from 'vue-router'
import CommandPalette from '@/components/CommandPalette.vue'
import ShortcutHelp from '@/components/ShortcutHelp.vue'
import { useLdapAccountStore } from '@/stores/ldapAccount'
import { useProjectStore } from '@/stores/projects'
import { useSessionStore } from '@/stores/session'

const session = useSessionStore()
const ldap = useLdapAccountStore()
const projects = useProjectStore()
const route = useRoute()
const router = useRouter()
const maintainer = computed(() => projects.access === 'maintainer')
const menuOpen = ref(false)
const navOpen = ref(false)
const paletteOpen = ref(false)
const helpOpen = ref(false)
const switchEl = ref<HTMLElement | null>(null)
let workTimer = 0
let pendingGo = 0

const primaryNav = [
  { to: '/', label: '首页' },
  { to: '/tasks', label: '任务' },
  { to: '/releases', label: '发布计划' },
]
const collabNav = [
  { to: '/members', label: '成员' },
  { to: '/agents', label: 'Agent' },
  { to: '/skills', label: 'Skill' },
]
const runtimeNav = [
  { to: '/workers', label: 'Worker' },
  { to: '/schedule', label: '调度' },
  { to: '/duties', label: '定时' },
]

function workLabel(push: string, ahead: number, behind: number, error: string): string {
  if (push === 'preparing') return '正在准备'
  if (push === 'failed') return error || '准备失败'
  if (push === 'pulling') return '拉取中'
  if (push === 'pushing') return '推送中'
  return `落后 ${behind} · 提前 ${ahead}`
}

function navOn(to: string): boolean {
  if (to === '/') return route.path === '/'
  return route.path === to || route.path.startsWith(`${to}/`)
}

function typingTarget(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false
  const tag = target.tagName
  return tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || target.isContentEditable
}

watch(
  () => session.user,
  (user) => {
    window.clearInterval(workTimer)
    if (!user) {
      projects.work = null
      ldap.reset()
      return
    }
    void ldap.load().catch(() => {
      ldap.reset()
    })
    void projects.refreshWork()
    workTimer = window.setInterval(() => void projects.refreshWork(), 5000)
  },
  { immediate: true },
)

watch(
  () => route.fullPath,
  () => {
    navOpen.value = false
  },
)

async function signOut() {
  menuOpen.value = false
  await session.logout()
  projects.ready = false
  await router.replace({ name: 'login' })
}

function toggleMenu() {
  menuOpen.value = !menuOpen.value
}

async function pickProject(id: number) {
  menuOpen.value = false
  if (id === projects.currentId) return
  await projects.use(id)
}

function onPointerDown(event: PointerEvent) {
  if (!switchEl.value?.contains(event.target as Node)) menuOpen.value = false
}

function openCreate() {
  paletteOpen.value = false
  helpOpen.value = false
  if (route.name !== 'tasks') {
    void router.push({ path: '/tasks', query: { create: '1' } })
    return
  }
  window.dispatchEvent(new CustomEvent('helix:create-task'))
}

function onKeyDown(event: KeyboardEvent) {
  if (event.key === 'Escape') {
    if (paletteOpen.value) {
      event.stopImmediatePropagation()
      paletteOpen.value = false
      return
    }
    if (helpOpen.value) {
      event.stopImmediatePropagation()
      helpOpen.value = false
      return
    }
    menuOpen.value = false
    navOpen.value = false
    return
  }

  if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'k') {
    event.preventDefault()
    helpOpen.value = false
    paletteOpen.value = !paletteOpen.value
    return
  }

  if (!session.user || route.name === 'login' || paletteOpen.value || helpOpen.value) return
  if (typingTarget(event.target) || event.metaKey || event.ctrlKey || event.altKey) return

  if (event.key === '?') {
    event.preventDefault()
    helpOpen.value = true
    return
  }

  if (pendingGo) {
    window.clearTimeout(pendingGo)
    pendingGo = 0
    const key = event.key.toLowerCase()
    const dest = key === 'h' ? '/' : key === 't' ? '/tasks' : key === 'i' ? '/tasks?queue=hitl' : key === 'r' ? '/releases' : key === 'm' ? '/members' : ''
    if (dest) {
      event.preventDefault()
      void router.push(dest)
    }
    return
  }

  if (event.key.toLowerCase() === 'g') {
    pendingGo = window.setTimeout(() => {
      pendingGo = 0
    }, 800)
    return
  }

  if (event.key.toLowerCase() === 'c') {
    event.preventDefault()
    openCreate()
  }
}

onMounted(() => {
  document.addEventListener('pointerdown', onPointerDown)
  document.addEventListener('keydown', onKeyDown)
})

onUnmounted(() => {
  document.removeEventListener('pointerdown', onPointerDown)
  document.removeEventListener('keydown', onKeyDown)
  window.clearInterval(workTimer)
  window.clearTimeout(pendingGo)
})
</script>

<template>
  <RouterView v-if="route.name === 'login'" />
  <div v-else class="shell" :class="{ 'nav-open': navOpen }">
    <button type="button" class="nav-toggle" :aria-expanded="navOpen" @click="navOpen = !navOpen">{{ navOpen ? '关闭' : '菜单' }}</button>
    <button v-if="navOpen" type="button" class="nav-mask" aria-label="关闭菜单" @click="navOpen = false"></button>
    <aside class="sidebar">
      <div class="side-top">
        <RouterLink class="brand" to="/">
          <svg width="22" height="22" viewBox="0 0 22 22" aria-hidden="true">
            <path
              d="M4 3c4 3 4 5 0 8s-4 5 0 8"
              fill="none"
              stroke="#0f6e56"
              stroke-width="1.6"
              stroke-linecap="round"
            />
            <path
              d="M18 3c-4 3-4 5 0 8s4 5 0 8"
              fill="none"
              stroke="#1a1f1c"
              stroke-width="1.6"
              stroke-linecap="round"
            />
          </svg>
          Helix
        </RouterLink>
        <div ref="switchEl" class="project-switch">
          <RouterLink v-if="!projects.current" class="project-create" :to="{ path: '/project', query: { new: '1' } }">新建项目</RouterLink>
          <button
            v-else
            type="button"
            class="project-current"
            aria-haspopup="listbox"
            :aria-expanded="menuOpen"
            @click="toggleMenu"
          >
            {{ projects.current.name }}
          </button>
          <span v-if="projects.current && projects.workLoading" class="work-state">正在读取</span>
          <span v-else-if="projects.current && projects.workError" class="work-state">工作目录没准备好</span>
          <span v-else-if="projects.current && projects.work" class="work-state">{{ workLabel(projects.work.push, projects.work.ahead, projects.work.behind, projects.work.pushError) }}</span>
          <ul v-if="projects.current && menuOpen" class="project-menu" role="listbox">
            <li v-for="item in projects.projects" :key="item.id">
              <button
                type="button"
                role="option"
                :aria-selected="item.id === projects.currentId"
                :class="{ on: item.id === projects.currentId }"
                @click="pickProject(item.id)"
              >
                {{ item.name }}
              </button>
            </li>
            <li class="project-manage">
              <RouterLink :to="{ path: '/project', query: { new: '1' } }" @click="menuOpen = false">新建项目</RouterLink>
              <RouterLink to="/project" @click="menuOpen = false">管理项目</RouterLink>
            </li>
          </ul>
        </div>
        <button type="button" class="search-launch" @click="paletteOpen = true">
          <span>搜索或跳转</span>
          <kbd>⌘K</kbd>
        </button>
      </div>

      <nav class="nav" aria-label="主导航">
        <p class="nav-label">工作</p>
        <RouterLink v-for="item in primaryNav" :key="item.to" :to="item.to" :class="{ on: navOn(item.to) }">{{ item.label }}</RouterLink>
        <p class="nav-label">协作</p>
        <RouterLink v-for="item in collabNav" :key="item.to" :to="item.to" :class="{ on: navOn(item.to) }">{{ item.label }}</RouterLink>
        <p class="nav-label">运行</p>
        <RouterLink v-for="item in runtimeNav" :key="item.to" :to="item.to" :class="{ on: navOn(item.to) }">{{ item.label }}</RouterLink>
        <template v-if="maintainer">
          <p class="nav-label">管理</p>
          <RouterLink to="/observe" :class="{ on: navOn('/observe') }">观测</RouterLink>
          <RouterLink to="/docs" :class="{ on: navOn('/docs') }">接口</RouterLink>
        </template>
      </nav>

      <div v-if="session.user" class="side-account">
        <img v-if="session.user.avatarUrl" class="avatar" :src="session.user.avatarUrl" alt="" />
        <div class="account-copy">
          <span class="who">{{ session.user.name }}</span>
          <div class="account-links">
            <RouterLink class="account-link" :class="{ set: ldap.uid.length > 0 }" to="/account">账号</RouterLink>
            <button type="button" class="text-button" @click="signOut">退出</button>
          </div>
        </div>
      </div>
    </aside>
    <div class="workspace">
      <RouterView />
    </div>
    <CommandPalette
      :open="paletteOpen"
      :maintainer="maintainer"
      @close="paletteOpen = false"
      @create="openCreate"
      @help="helpOpen = true"
    />
    <ShortcutHelp :open="helpOpen" @close="helpOpen = false" />
  </div>
</template>
