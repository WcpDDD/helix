import { createRouter, createWebHistory } from 'vue-router'
import HomeView from '../views/HomeView.vue'
import { useProjectStore } from '@/stores/projects'
import { useSessionStore } from '@/stores/session'

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: () => import('../views/LoginView.vue'),
    },
    {
      path: '/',
      name: 'home',
      component: () => import('../views/ProjectHome.vue'),
    },
    {
      path: '/tasks/:code?',
      name: 'tasks',
      component: HomeView,
    },
    {
      path: '/skills',
      name: 'skills',
      component: () => import('../views/SkillView.vue'),
    },
    {
      path: '/project',
      name: 'project',
      component: () => import('../views/ProjectView.vue'),
    },
    {
      path: '/account',
      name: 'account',
      component: () => import('../views/AccountView.vue'),
    },
    {
      path: '/members',
      name: 'members',
      component: () => import('../views/MembersView.vue'),
    },
    {
      path: '/agents',
      name: 'agents',
      component: () => import('../views/AgentView.vue'),
    },
    {
      path: '/observe',
      name: 'observe',
      component: () => import('../views/ObserveView.vue'),
    },
    {
      path: '/docs',
      name: 'docs',
      component: () => import('../views/DocsView.vue'),
    },
    {
      path: '/workers',
      name: 'workers',
      component: () => import('../views/WorkerView.vue'),
    },
    {
      path: '/tasks/:code/spec',
      name: 'task-spec',
      component: () => import('../views/SpecView.vue'),
    },
    {
      path: '/releases',
      name: 'releases',
      component: () => import('../views/ReleasePlanView.vue'),
    },
    {
      path: '/schedule',
      name: 'schedule',
      component: () => import('../views/ScheduleView.vue'),
    },
    {
      path: '/duties',
      name: 'duties',
      component: () => import('../views/DutyView.vue'),
    },
  ],
})

router.beforeEach(async (to) => {
  const session = useSessionStore()
  if (!session.ready) {
    await session.load()
  }
  if (to.name === 'login') {
    return session.user ? { path: '/' } : true
  }
  if (!session.user) {
    const authError = to.query.auth_error
    return {
      name: 'login',
      query: typeof authError === 'string' ? { auth_error: authError } : {},
    }
  }
  const projects = useProjectStore()
  if (!projects.ready) {
    await projects.load()
  }
  return true
})

export default router
