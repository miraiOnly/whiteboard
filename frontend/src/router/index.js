import { createRouter, createWebHistory } from 'vue-router'
import { getToken } from '../api/http'
import HomeView from '../views/HomeView.vue'
import LoginView from '../views/LoginView.vue'
import RegisterView from '../views/RegisterView.vue'
import EditorView from '../views/EditorView.vue'
import ShareView from '../views/ShareView.vue'

const routes = [
  {
    path: '/',
    name: 'Home',
    component: HomeView,
    meta: { requiresAuth: true },
  },
  {
    path: '/login',
    name: 'Login',
    component: LoginView,
    meta: { guest: true },
  },
  {
    path: '/register',
    name: 'Register',
    component: RegisterView,
    meta: { guest: true },
  },
  {
    path: '/board/:boardId',
    name: 'Editor',
    component: EditorView,
    meta: { requiresAuth: true },
  },
  {
    path: '/share/:shareId',
    name: 'Share',
    component: ShareView,
  },
  {
    path: '/:pathMatch(.*)*',
    redirect: '/',
  },
]

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes,
})

router.beforeEach((to) => {
  const loggedIn = !!getToken()
  if (to.meta.requiresAuth && !loggedIn) {
    return { name: 'Login', query: { redirect: to.fullPath } }
  }
  if (to.meta.guest && loggedIn) {
    return { name: 'Home' }
  }
  return true
})

export default router
